/*
 * SPDX-FileCopyrightText: 2024-2026 Medulla / Natsu, http://www.medulla-tech.io
 * SPDX-License-Identifier: GPL-3.0-or-later
*/

package com.hmdm.launcher.pro.worker;

import android.Manifest;
import android.content.ContentProviderOperation;
import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.provider.ContactsContract;
import android.util.Base64;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.OneTimeWorkRequest;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import com.hmdm.launcher.Const;
import com.hmdm.launcher.helper.SettingsHelper;
import com.hmdm.launcher.json.ContactInfo;
import com.hmdm.launcher.json.ContactsConfig;
import com.hmdm.launcher.json.ContactsConfigResponse;
import com.hmdm.launcher.server.ServerService;
import com.hmdm.launcher.server.ServerServiceKeeper;
import com.hmdm.launcher.util.RemoteLogger;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import retrofit2.Response;

public class ContactsDownloadWorker extends Worker {

    private static final String WORK_TAG_PERIODIC  = "com.hmdm.launcher.WORK_TAG_CONTACTS_DOWNLOAD_PERIODIC";
    private static final String WORK_TAG_IMMEDIATE = "com.hmdm.launcher.WORK_TAG_CONTACTS_DOWNLOAD_NOW";
    private static final int DEFAULT_INTERVAL_HOURS = 24;

    // SOURCE_ID prefix used to identify MDM-managed contacts so we can replace them on each sync
    private static final String MDM_SOURCE_PREFIX = "hmdm:";

    private final Context context;
    private final SettingsHelper settingsHelper;

    public ContactsDownloadWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
        this.context = context;
        this.settingsHelper = SettingsHelper.getInstance(context);
    }

    public static void schedule(Context context) {
        PeriodicWorkRequest request = new PeriodicWorkRequest.Builder(
                ContactsDownloadWorker.class, DEFAULT_INTERVAL_HOURS, TimeUnit.HOURS)
                .addTag(Const.WORK_TAG_COMMON)
                .build();
        WorkManager.getInstance(context.getApplicationContext())
                .enqueueUniquePeriodicWork(WORK_TAG_PERIODIC,
                        ExistingPeriodicWorkPolicy.KEEP, request);
        Log.i(Const.LOG_TAG, "ContactsDownloadWorker: periodic job scheduled (" + DEFAULT_INTERVAL_HOURS + "h)");
    }

    public static void syncNow(Context context) {
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(ContactsDownloadWorker.class)
                .addTag(Const.WORK_TAG_COMMON)
                .build();
        WorkManager.getInstance(context.getApplicationContext())
                .enqueueUniqueWork(WORK_TAG_IMMEDIATE, ExistingWorkPolicy.REPLACE, request);
        Log.i(Const.LOG_TAG, "ContactsDownloadWorker: immediate download triggered");
    }

    @NonNull
    @Override
    public Result doWork() {
        if (settingsHelper == null || settingsHelper.getConfig() == null) {
            return Result.failure();
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CONTACTS)
                != PackageManager.PERMISSION_GRANTED) {
            RemoteLogger.log(context, Const.LOG_WARN, "ContactsDownloadWorker: WRITE_CONTACTS permission not granted");
            return Result.failure();
        }

        ContactsConfig config = fetchConfig();
        if (config == null) {
            RemoteLogger.log(context, Const.LOG_WARN, "ContactsDownloadWorker: could not fetch config");
            return Result.failure();
        }
        if (config.getUrl() == null || config.getUrl().trim().isEmpty()) {
            Log.i(Const.LOG_TAG, "ContactsDownloadWorker: no VCF URL configured, skipping");
            return Result.success();
        }

        String vcfContent = downloadVcf(config.getUrl(), config.getLogin(), config.getPassword());
        if (vcfContent == null) {
            RemoteLogger.log(context, Const.LOG_WARN, "ContactsDownloadWorker: VCF download failed");
            return Result.failure();
        }

        List<ContactInfo> contacts = parseVcf(vcfContent);
        Log.i(Const.LOG_TAG, "ContactsDownloadWorker: parsed " + contacts.size() + " contact(s) from VCF");

        try {
            deleteMdmContacts();
            if (Boolean.TRUE.equals(config.getWipeContacts()) && contacts.isEmpty()) {
                Log.i(Const.LOG_TAG, "ContactsDownloadWorker: wipeContacts=true, removed all MDM contacts");
                return Result.success();
            }
            insertContacts(contacts);
            Log.i(Const.LOG_TAG, "ContactsDownloadWorker: wrote " + contacts.size() + " contact(s) to device");
        } catch (Exception e) {
            RemoteLogger.log(context, Const.LOG_WARN, "ContactsDownloadWorker: write failed: " + e.getMessage());
            e.printStackTrace();
            return Result.failure();
        }

        return Result.success();
    }

    // -------------------------------------------------------------------------
    // Server config fetch
    // -------------------------------------------------------------------------

    private ContactsConfig fetchConfig() {
        ServerService primary   = ServerServiceKeeper.getServerServiceInstance(context);
        ServerService secondary = ServerServiceKeeper.getSecondaryServerServiceInstance(context);
        String project  = settingsHelper.getServerProject();
        String deviceId = settingsHelper.getDeviceId();

        try {
            Response<ContactsConfigResponse> r =
                    primary.getContactsConfig(project, deviceId).execute();
            if (r.isSuccessful() && r.body() != null && r.body().getData() != null) {
                return r.body().getData();
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        try {
            Response<ContactsConfigResponse> r =
                    secondary.getContactsConfig(project, deviceId).execute();
            if (r.isSuccessful() && r.body() != null && r.body().getData() != null) {
                return r.body().getData();
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return null;
    }

    // -------------------------------------------------------------------------
    // VCF download
    // -------------------------------------------------------------------------

    private String downloadVcf(String vcfUrl, String username, String password) {
        try {
            URL url = new URL(vcfUrl);
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setRequestMethod("GET");
            if (username != null && !username.isEmpty() && password != null) {
                String credentials = username + ":" + password;
                String encoded = Base64.encodeToString(
                        credentials.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
                conn.setRequestProperty("Authorization", "Basic " + encoded);
            }
            int responseCode = conn.getResponseCode();
            if (responseCode != HttpURLConnection.HTTP_OK) {
                Log.w(Const.LOG_TAG, "ContactsDownloadWorker: VCF download returned HTTP " + responseCode);
                return null;
            }
            InputStream is = conn.getInputStream();
            BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line).append("\n");
            }
            reader.close();
            conn.disconnect();
            return sb.toString();
        } catch (Exception e) {
            e.printStackTrace();
            return null;
        }
    }

    // -------------------------------------------------------------------------
    // VCF parser (vCard 2.1 / 3.0 — handles FN, TEL, EMAIL; line folding)
    // -------------------------------------------------------------------------

    private List<ContactInfo> parseVcf(String vcfContent) {
        List<ContactInfo> result = new ArrayList<>();
        // Unfold continuation lines (lines starting with SPACE or TAB are continuations)
        String unfolded = vcfContent.replace("\r\n ", "").replace("\r\n\t", "")
                .replace("\n ", "").replace("\n\t", "");

        String[] lines = unfolded.split("\\r?\\n");
        ContactInfo current = null;
        for (String rawLine : lines) {
            String line = rawLine.trim();
            if (line.equalsIgnoreCase("BEGIN:VCARD")) {
                current = new ContactInfo();
                current.setPhones(new ArrayList<>());
                current.setEmails(new ArrayList<>());
            } else if (line.equalsIgnoreCase("END:VCARD")) {
                if (current != null) {
                    result.add(current);
                    current = null;
                }
            } else if (current != null) {
                // Split on first colon, ignoring parameter sections
                int colonIdx = line.indexOf(':');
                if (colonIdx < 0) continue;
                String key   = line.substring(0, colonIdx).toUpperCase();
                String value = line.substring(colonIdx + 1).trim();
                // Strip parameters from key (e.g. "TEL;TYPE=CELL" → "TEL")
                String baseKey = key.contains(";") ? key.substring(0, key.indexOf(';')) : key;
                switch (baseKey) {
                    case "FN":
                        current.setName(decodeVcfValue(key, value));
                        break;
                    case "TEL":
                        if (!value.isEmpty()) {
                            current.getPhones().add(value);
                        }
                        break;
                    case "EMAIL":
                        if (!value.isEmpty()) {
                            current.getEmails().add(value);
                        }
                        break;
                }
            }
        }
        return result;
    }

    /** Minimal quoted-printable decode for VCF values */
    private String decodeVcfValue(String key, String value) {
        if (key.contains("QUOTED-PRINTABLE")) {
            return decodeQuotedPrintable(value);
        }
        return value;
    }

    private String decodeQuotedPrintable(String s) {
        try {
            byte[] bytes = s.getBytes(StandardCharsets.ISO_8859_1);
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            for (int i = 0; i < bytes.length; i++) {
                if (bytes[i] == '=' && i + 2 < bytes.length) {
                    int hi = Character.digit((char) bytes[i + 1], 16);
                    int lo = Character.digit((char) bytes[i + 2], 16);
                    if (hi >= 0 && lo >= 0) {
                        out.write((hi << 4) | lo);
                        i += 2;
                        continue;
                    }
                }
                out.write(bytes[i]);
            }
            return out.toString("UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    // -------------------------------------------------------------------------
    // ContactsContract write
    // -------------------------------------------------------------------------

    /** Delete all raw contacts previously written by MDM (identified by SOURCE_ID prefix). */
    private void deleteMdmContacts() throws Exception {
        ContentResolver cr = context.getContentResolver();
        Cursor cursor = cr.query(
                ContactsContract.RawContacts.CONTENT_URI,
                new String[]{ContactsContract.RawContacts._ID},
                ContactsContract.RawContacts.SOURCE_ID + " LIKE ?",
                new String[]{MDM_SOURCE_PREFIX + "%"},
                null);
        if (cursor == null) return;
        ArrayList<ContentProviderOperation> ops = new ArrayList<>();
        try {
            int idIdx = cursor.getColumnIndexOrThrow(ContactsContract.RawContacts._ID);
            while (cursor.moveToNext()) {
                long rawId = cursor.getLong(idIdx);
                ops.add(ContentProviderOperation
                        .newDelete(ContactsContract.RawContacts.CONTENT_URI)
                        .withSelection(ContactsContract.RawContacts._ID + "=?",
                                new String[]{String.valueOf(rawId)})
                        .build());
            }
        } finally {
            cursor.close();
        }
        if (!ops.isEmpty()) {
            cr.applyBatch(ContactsContract.AUTHORITY, ops);
            Log.i(Const.LOG_TAG, "ContactsDownloadWorker: deleted " + ops.size() + " existing MDM contact(s)");
        }
    }

    private void insertContacts(List<ContactInfo> contacts) throws Exception {
        ContentResolver cr = context.getContentResolver();
        ArrayList<ContentProviderOperation> ops = new ArrayList<>();
        for (ContactInfo contact : contacts) {
            int rawContactIdx = ops.size();
            // Raw contact (null account → Device contacts)
            ops.add(ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                    .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
                    .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null)
                    .withValue(ContactsContract.RawContacts.SOURCE_ID,
                            MDM_SOURCE_PREFIX + (contact.getName() != null ? contact.getName() : ""))
                    .build());
            // Display name
            if (contact.getName() != null && !contact.getName().isEmpty()) {
                ops.add(ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, rawContactIdx)
                        .withValue(ContactsContract.Data.MIMETYPE,
                                ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                        .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME,
                                contact.getName())
                        .build());
            }
            // Phone numbers
            if (contact.getPhones() != null) {
                for (String phone : contact.getPhones()) {
                    ops.add(ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                            .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, rawContactIdx)
                            .withValue(ContactsContract.Data.MIMETYPE,
                                    ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                            .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, phone)
                            .withValue(ContactsContract.CommonDataKinds.Phone.TYPE,
                                    ContactsContract.CommonDataKinds.Phone.TYPE_OTHER)
                            .build());
                }
            }
            // Email addresses
            if (contact.getEmails() != null) {
                for (String email : contact.getEmails()) {
                    ops.add(ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                            .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, rawContactIdx)
                            .withValue(ContactsContract.Data.MIMETYPE,
                                    ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE)
                            .withValue(ContactsContract.CommonDataKinds.Email.ADDRESS, email)
                            .withValue(ContactsContract.CommonDataKinds.Email.TYPE,
                                    ContactsContract.CommonDataKinds.Email.TYPE_OTHER)
                            .build());
                }
            }
            // Flush in batches to avoid TransactionTooLargeException
            if (ops.size() >= 100) {
                cr.applyBatch(ContactsContract.AUTHORITY, ops);
                ops.clear();
            }
        }
        if (!ops.isEmpty()) {
            cr.applyBatch(ContactsContract.AUTHORITY, ops);
        }
    }
}
