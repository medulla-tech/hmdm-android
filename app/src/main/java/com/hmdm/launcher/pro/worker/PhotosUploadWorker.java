/*
 * SPDX-FileCopyrightText: 2024-2026 Medulla / Natsu, http://www.medulla-tech.io
 * SPDX-License-Identifier: GPL-3.0-or-later
*/

package com.hmdm.launcher.pro.worker;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationManager;
import android.media.ExifInterface;
import android.os.Environment;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import com.hmdm.launcher.Const;
import com.hmdm.launcher.db.DatabaseHelper;
import com.hmdm.launcher.db.PhotosTable;
import com.hmdm.launcher.helper.SettingsHelper;
import com.hmdm.launcher.json.PhotosConfig;
import com.hmdm.launcher.json.PhotosConfigResponse;
import com.hmdm.launcher.server.ServerService;
import com.hmdm.launcher.server.ServerServiceKeeper;
import com.hmdm.launcher.util.RemoteLogger;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.RequestBody;
import retrofit2.Response;

public class PhotosUploadWorker extends Worker {

    private static final String WORK_TAG_PERIODIC  = "com.hmdm.launcher.WORK_TAG_PHOTOS_PERIODIC";
    private static final String WORK_TAG_IMMEDIATE = "com.hmdm.launcher.WORK_TAG_PHOTOS_NOW";
    private static final int DEFAULT_INTERVAL_MINS = 15;
    private static final long PRUNE_AGE_MS = 60L * 24 * 60 * 60 * 1000; // 60 days

    private static final Set<String> IMAGE_EXTENSIONS = new HashSet<>(Arrays.asList(
            "jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "bmp"
    ));

    private final Context context;
    private final SettingsHelper settingsHelper;

    public PhotosUploadWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
        this.context = context;
        this.settingsHelper = SettingsHelper.getInstance(context);
    }

    public static void schedule(Context context) {
        Constraints constraints = new Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build();
        PeriodicWorkRequest request = new PeriodicWorkRequest.Builder(
                PhotosUploadWorker.class, DEFAULT_INTERVAL_MINS, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .addTag(Const.WORK_TAG_COMMON)
                .build();
        WorkManager.getInstance(context.getApplicationContext())
                .enqueueUniquePeriodicWork(WORK_TAG_PERIODIC,
                        ExistingPeriodicWorkPolicy.KEEP, request);
        Log.i(Const.LOG_TAG, "PhotosUploadWorker: periodic job scheduled (" + DEFAULT_INTERVAL_MINS + " min)");
    }

    public static void syncNow(Context context) {
        Constraints constraints = new Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build();
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(PhotosUploadWorker.class)
                .setConstraints(constraints)
                .addTag(Const.WORK_TAG_COMMON)
                .build();
        WorkManager.getInstance(context.getApplicationContext())
                .enqueueUniqueWork(WORK_TAG_IMMEDIATE, ExistingWorkPolicy.REPLACE, request);
        Log.i(Const.LOG_TAG, "PhotosUploadWorker: immediate upload triggered");
    }

    @NonNull
    @Override
    public Result doWork() {
        if (settingsHelper == null || settingsHelper.getConfig() == null) {
            return Result.failure();
        }

        PhotosConfig config = fetchConfig();
        if (config == null) {
            RemoteLogger.log(context, Const.LOG_WARN, "PhotosUploadWorker: could not fetch config");
            return Result.failure();
        }
        if (!config.isTransferPhotos()) {
            Log.i(Const.LOG_TAG, "PhotosUploadWorker: transferPhotos=false, skipping");
            return Result.success();
        }

        DatabaseHelper dbHelper = DatabaseHelper.instance(context);
        // Prune old tracking records
        PhotosTable.pruneOld(dbHelper.getWritableDatabase(), PRUNE_AGE_MS);

        List<File> files = collectFiles(config);
        if (files.isEmpty()) {
            Log.i(Const.LOG_TAG, "PhotosUploadWorker: no new photos to upload");
            return Result.success();
        }

        Location lastLocation = config.isImageLocation() ? getLastKnownLocation() : null;

        String project  = settingsHelper.getServerProject();
        String deviceId = settingsHelper.getDeviceId();

        int uploaded = 0;
        int failed   = 0;
        for (File file : files) {
            // Re-check in case of race (file modified after scan)
            if (PhotosTable.isUploaded(dbHelper.getReadableDatabase(),
                    file.getAbsolutePath(), file.length(), file.lastModified())) {
                continue;
            }

            Double lat = null, lon = null;
            String address = null;
            if (config.isImageLocation()) {
                // 1. Try EXIF GPS embedded in the photo
                double[] exifLatLon = getExifLatLon(file);
                if (exifLatLon != null) {
                    lat = exifLatLon[0];
                    lon = exifLatLon[1];
                    Log.d(Const.LOG_TAG, "PhotosUploadWorker: EXIF GPS for " + file.getName()
                            + ": lat=" + lat + ", lon=" + lon);
                }
                // 2. Fall back to device's last known location
                if (lat == null && lastLocation != null) {
                    lat = lastLocation.getLatitude();
                    lon = lastLocation.getLongitude();
                    Log.d(Const.LOG_TAG, "PhotosUploadWorker: fallback to device location for " + file.getName());
                }
                if (lat != null && lon != null) {
                    address = reverseGeocode(lat, lon);
                }
            }

            if (uploadFile(file, project, deviceId, lat, lon, address)) {
                PhotosTable.insert(dbHelper.getWritableDatabase(),
                        file.getAbsolutePath(), file.length(), file.lastModified());
                if (config.shouldDeleteAfterUpload()) {
                    //noinspection ResultOfMethodCallIgnored
                    file.delete();
                }
                uploaded++;
            } else {
                failed++;
                RemoteLogger.log(context, Const.LOG_WARN,
                        "PhotosUploadWorker: failed to upload " + file.getName() + ", will retry next cycle");
            }
        }

        Log.i(Const.LOG_TAG, "PhotosUploadWorker: uploaded=" + uploaded + ", failed=" + failed);
        return failed > 0 ? Result.failure() : Result.success();
    }

    // -------------------------------------------------------------------------------
    // Config fetch
    // -------------------------------------------------------------------------------

    private PhotosConfig fetchConfig() {
        ServerService primary   = ServerServiceKeeper.getServerServiceInstance(context);
        ServerService secondary = ServerServiceKeeper.getSecondaryServerServiceInstance(context);
        String project  = settingsHelper.getServerProject();
        String deviceId = settingsHelper.getDeviceId();

        try {
            Response<PhotosConfigResponse> r =
                    primary.getPhotosConfig(project, deviceId).execute();
            if (r.isSuccessful() && r.body() != null && r.body().getData() != null) {
                return r.body().getData();
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        try {
            Response<PhotosConfigResponse> r =
                    secondary.getPhotosConfig(project, deviceId).execute();
            if (r.isSuccessful() && r.body() != null && r.body().getData() != null) {
                return r.body().getData();
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return null;
    }

    // -------------------------------------------------------------------------------
    // File collection
    // -------------------------------------------------------------------------------

    private List<File> collectFiles(PhotosConfig config) {
        List<String> dirs = new ArrayList<>();

        if (config.isIncludeStandardPaths()) {
            dirs.add(Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DCIM).getAbsolutePath() + "/Camera");
            dirs.add(Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_PICTURES).getAbsolutePath());
            dirs.add(Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DCIM).getAbsolutePath());
        }
        if (config.getImagePaths() != null && !config.getImagePaths().trim().isEmpty()) {
            for (String p : config.getImagePaths().split(";")) {
                String trimmed = p.trim();
                if (!trimmed.isEmpty()) {
                    dirs.add(trimmed);
                }
            }
        }

        // Build exclude set
        Set<String> excludeSet = new HashSet<>();
        if (config.getExcludePaths() != null && !config.getExcludePaths().trim().isEmpty()) {
            for (String p : config.getExcludePaths().split(";")) {
                String trimmed = p.trim();
                if (!trimmed.isEmpty()) {
                    excludeSet.add(trimmed);
                }
            }
        }

        // Extra extensions beyond standard images
        Set<String> extraExtensions = new HashSet<>();
        if (config.getNonImageExtensions() != null && !config.getNonImageExtensions().trim().isEmpty()) {
            for (String ext : config.getNonImageExtensions().split("[,;]")) {
                String trimmed = ext.trim().toLowerCase(Locale.US);
                if (!trimmed.isEmpty()) {
                    extraExtensions.add(trimmed.startsWith(".") ? trimmed.substring(1) : trimmed);
                }
            }
        }

        DatabaseHelper dbHelper = DatabaseHelper.instance(context);
        List<File> result = new ArrayList<>();

        for (String dir : dirs) {
            scanDirectory(new File(dir), excludeSet, extraExtensions, dbHelper, result);
        }

        return result;
    }

    private void scanDirectory(File dir, Set<String> excludeSet, Set<String> extraExtensions,
                               DatabaseHelper dbHelper, List<File> result) {
        if (!dir.exists() || !dir.isDirectory()) {
            return;
        }
        // Check if this directory is excluded
        for (String excl : excludeSet) {
            if (dir.getAbsolutePath().startsWith(excl)) {
                return;
            }
        }
        File[] children = dir.listFiles();
        if (children == null) {
            return;
        }
        for (File child : children) {
            if (child.isDirectory()) {
                scanDirectory(child, excludeSet, extraExtensions, dbHelper, result);
            } else if (child.isFile()) {
                String name = child.getName().toLowerCase(Locale.US);
                int dot = name.lastIndexOf('.');
                String ext = dot >= 0 ? name.substring(dot + 1) : "";
                boolean keep = IMAGE_EXTENSIONS.contains(ext) || extraExtensions.contains(ext);
                if (keep && !PhotosTable.isUploaded(dbHelper.getReadableDatabase(),
                        child.getAbsolutePath(), child.length(), child.lastModified())) {
                    result.add(child);
                }
            }
        }
    }

    // -------------------------------------------------------------------------------
    // Upload
    // -------------------------------------------------------------------------------

    private boolean uploadFile(File file, String project, String deviceId,
                               Double lat, Double lon, String address) {
        ServerService primary   = ServerServiceKeeper.getServerServiceInstance(context);
        ServerService secondary = ServerServiceKeeper.getSecondaryServerServiceInstance(context);

        RequestBody body = RequestBody.create(MediaType.parse("application/octet-stream"), file);

        try {
            retrofit2.Response<okhttp3.ResponseBody> r = primary.uploadPhoto(
                    project, deviceId,
                    file.getName(), file.lastModified(),
                    lat, lon, address,
                    body).execute();
            if (r.isSuccessful()) return true;
            Log.w(Const.LOG_TAG, "PhotosUploadWorker: server returned HTTP " + r.code() + " for " + file.getName());
        } catch (Exception e) {
            e.printStackTrace();
        }

        try {
            retrofit2.Response<okhttp3.ResponseBody> r = secondary.uploadPhoto(
                    project, deviceId,
                    file.getName(), file.lastModified(),
                    lat, lon, address,
                    body).execute();
            return r.isSuccessful();
        } catch (Exception e) {
            e.printStackTrace();
        }
        return false;
    }

    // -------------------------------------------------------------------------------
    // Location / geocoding
    // -------------------------------------------------------------------------------

    /** Read GPS coordinates from JPEG/HEIC EXIF data. Returns [lat, lon] or null. */
    private double[] getExifLatLon(File file) {
        try {
            ExifInterface exif = new ExifInterface(file.getAbsolutePath());
            float[] latLong = new float[2];
            if (exif.getLatLong(latLong)) {
                return new double[]{latLong[0], latLong[1]};
            }
        } catch (Exception e) {
            // Not a JPEG/HEIC or no EXIF — that's fine
        }
        return null;
    }

    private Location getLastKnownLocation() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            return null;
        }
        try {
            LocationManager lm = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
            Location best = null;
            for (String provider : lm.getProviders(true)) {
                Location loc = lm.getLastKnownLocation(provider);
                if (loc != null && (best == null || loc.getTime() > best.getTime())) {
                    best = loc;
                }
            }
            return best;
        } catch (Exception e) {
            e.printStackTrace();
            return null;
        }
    }

    private String reverseGeocode(double lat, double lon) {
        if (!Geocoder.isPresent()) {
            return null;
        }
        try {
            Geocoder geocoder = new Geocoder(context, Locale.getDefault());
            List<Address> addresses = geocoder.getFromLocation(lat, lon, 1);
            if (addresses != null && !addresses.isEmpty()) {
                Address addr = addresses.get(0);
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i <= addr.getMaxAddressLineIndex(); i++) {
                    if (i > 0) sb.append(", ");
                    sb.append(addr.getAddressLine(i));
                }
                return sb.toString();
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return null;
    }
}
