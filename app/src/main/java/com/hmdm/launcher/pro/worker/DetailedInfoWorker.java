/*
 * Headwind MDM: Open Source Android MDM Software
 * https://h-mdm.com
 *
 * Copyright (C) 2019 Headwind Solutions LLC (http://h-sms.com)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.hmdm.launcher.pro.worker;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.OneTimeWorkRequest;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import com.hmdm.launcher.Const;
import com.hmdm.launcher.db.DatabaseHelper;
import com.hmdm.launcher.db.LocationTable;
import com.hmdm.launcher.helper.SettingsHelper;
import com.hmdm.launcher.json.DetailedInfo;
import com.hmdm.launcher.json.DetailedInfoConfig;
import com.hmdm.launcher.json.DetailedInfoConfigResponse;
import com.hmdm.launcher.server.ServerService;
import com.hmdm.launcher.server.ServerServiceKeeper;
import com.hmdm.launcher.util.RemoteLogger;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import okhttp3.ResponseBody;
import retrofit2.Response;

public class DetailedInfoWorker extends Worker {

    private static final String WORK_TAG_PERIODIC  = "com.hmdm.launcher.WORK_TAG_LOCATION_PERIODIC";
    private static final String WORK_TAG_IMMEDIATE = "com.hmdm.launcher.WORK_TAG_LOCATION_NOW";
    private static final int DEFAULT_INTERVAL_MINS = 15;
    private static final int BATCH_SIZE = 200;

    private final Context context;
    private final SettingsHelper settingsHelper;

    public DetailedInfoWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
        this.context = context;
        this.settingsHelper = SettingsHelper.getInstance(context);
    }

    public static void schedule(Context context) {
        PeriodicWorkRequest request = new PeriodicWorkRequest.Builder(
                DetailedInfoWorker.class, DEFAULT_INTERVAL_MINS, TimeUnit.MINUTES)
                .addTag(Const.WORK_TAG_COMMON)
                .build();
        WorkManager.getInstance(context.getApplicationContext())
                .enqueueUniquePeriodicWork(WORK_TAG_PERIODIC,
                        ExistingPeriodicWorkPolicy.KEEP, request);
        Log.i(Const.LOG_TAG, "DetailedInfoWorker: periodic job scheduled (" + DEFAULT_INTERVAL_MINS + " min)");
    }

    public static void requestConfigUpdate(Context context) {
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(DetailedInfoWorker.class)
                .addTag(Const.WORK_TAG_COMMON)
                .build();
        WorkManager.getInstance(context.getApplicationContext())
                .enqueueUniqueWork(WORK_TAG_IMMEDIATE, ExistingWorkPolicy.REPLACE, request);
        Log.i(Const.LOG_TAG, "DetailedInfoWorker: immediate upload triggered");
    }

    @NonNull
    @Override
    public Result doWork() {
        if (settingsHelper == null || settingsHelper.getConfig() == null) {
            return Result.failure();
        }

        DetailedInfoConfig config = fetchConfig();
        if (config == null) {
            RemoteLogger.log(context, Const.LOG_WARN, "DetailedInfoWorker: could not fetch config, skipping upload");
            return Result.failure();
        }

        Boolean sendData = config.getSendData();
        if (sendData == null || !sendData) {
            Log.i(Const.LOG_TAG, "DetailedInfoWorker: sendData=false, nothing to upload");
            return Result.success();
        }

        DatabaseHelper dbHelper = DatabaseHelper.instance(context);
        while (true) {
            List<LocationTable.Location> batch =
                    LocationTable.select(dbHelper.getReadableDatabase(), BATCH_SIZE);
            if (batch.isEmpty()) {
                break;
            }
            if (!uploadLocations(batch)) {
                RemoteLogger.log(context, Const.LOG_WARN, "DetailedInfoWorker: upload failed, will retry next cycle");
                return Result.failure();
            }
            LocationTable.delete(dbHelper.getWritableDatabase(), batch);
            Log.i(Const.LOG_TAG, "DetailedInfoWorker: uploaded " + batch.size() + " location(s)");
        }

        return Result.success();
    }

    private DetailedInfoConfig fetchConfig() {
        ServerService primary   = ServerServiceKeeper.getServerServiceInstance(context);
        ServerService secondary = ServerServiceKeeper.getSecondaryServerServiceInstance(context);
        String project  = settingsHelper.getServerProject();
        String deviceId = settingsHelper.getDeviceId();

        try {
            Response<DetailedInfoConfigResponse> r =
                    primary.getDetailedInfoConfig(project, deviceId).execute();
            if (r.isSuccessful() && r.body() != null && r.body().getData() != null) {
                return r.body().getData();
            }
        } catch (Exception e) {
            e.printStackTrace();
        }

        try {
            Response<DetailedInfoConfigResponse> r =
                    secondary.getDetailedInfoConfig(project, deviceId).execute();
            if (r.isSuccessful() && r.body() != null && r.body().getData() != null) {
                return r.body().getData();
            }
        } catch (Exception e) {
            e.printStackTrace();
        }

        return null;
    }

    private boolean uploadLocations(List<LocationTable.Location> items) {
        ServerService primary   = ServerServiceKeeper.getServerServiceInstance(context);
        ServerService secondary = ServerServiceKeeper.getSecondaryServerServiceInstance(context);
        String project  = settingsHelper.getServerProject();
        String deviceId = settingsHelper.getDeviceId();

        List<DetailedInfo> payload = new ArrayList<>(items.size());
        for (LocationTable.Location loc : items) {
            DetailedInfo info = new DetailedInfo();
            info.setTs(loc.getTs());
            DetailedInfo.Gps gps = new DetailedInfo.Gps();
            gps.setState("available");
            gps.setLat(loc.getLat());
            gps.setLon(loc.getLon());
            info.setGps(gps);
            payload.add(info);
        }

        try {
            Response<ResponseBody> r =
                    primary.sendDetailedInfo(project, deviceId, payload).execute();
            if (r.isSuccessful()) return true;
        } catch (Exception e) {
            e.printStackTrace();
        }

        try {
            Response<ResponseBody> r =
                    secondary.sendDetailedInfo(project, deviceId, payload).execute();
            return r.isSuccessful();
        } catch (Exception e) {
            e.printStackTrace();
        }

        return false;
    }
}
