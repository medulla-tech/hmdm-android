/*
 * SPDX-FileCopyrightText: 2024-2026 Medulla / Natsu, http://www.medulla-tech.io
 * SPDX-License-Identifier: GPL-3.0-or-later
*/

package com.hmdm.launcher.pro.worker;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.provider.ContactsContract;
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
import com.hmdm.launcher.server.ServerService;
import com.hmdm.launcher.server.ServerServiceKeeper;
import com.hmdm.launcher.util.RemoteLogger;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import okhttp3.ResponseBody;
import retrofit2.Response;

public class ContactsSyncWorker extends Worker {

    private static final String WORK_TAG_PERIODIC  = "com.hmdm.launcher.WORK_TAG_CONTACTS_PERIODIC";
    private static final String WORK_TAG_IMMEDIATE = "com.hmdm.launcher.WORK_TAG_CONTACTS_NOW";
    private static final int DEFAULT_INTERVAL_HOURS = 24;

    private final Context context;
    private final SettingsHelper settingsHelper;

    public ContactsSyncWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
        this.context = context;
        this.settingsHelper = SettingsHelper.getInstance(context);
    }

    public static void schedule(Context context) {
        PeriodicWorkRequest request = new PeriodicWorkRequest.Builder(
                ContactsSyncWorker.class, DEFAULT_INTERVAL_HOURS, TimeUnit.HOURS)
                .addTag(Const.WORK_TAG_COMMON)
                .build();
        WorkManager.getInstance(context.getApplicationContext())
                .enqueueUniquePeriodicWork(WORK_TAG_PERIODIC,
                        ExistingPeriodicWorkPolicy.KEEP, request);
        Log.i(Const.LOG_TAG, "ContactsSyncWorker: periodic job scheduled (" + DEFAULT_INTERVAL_HOURS + " h)");
    }

    public static void syncNow(Context context) {
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(ContactsSyncWorker.class)
                .addTag(Const.WORK_TAG_COMMON)
                .build();
        WorkManager.getInstance(context.getApplicationContext())
                .enqueueUniqueWork(WORK_TAG_IMMEDIATE, ExistingWorkPolicy.REPLACE, request);
        Log.i(Const.LOG_TAG, "ContactsSyncWorker: immediate sync triggered");
    }

    @NonNull
    @Override
    public Result doWork() {
        if (settingsHelper == null || settingsHelper.getConfig() == null) {
            return Result.failure();
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS)
                != PackageManager.PERMISSION_GRANTED) {
            RemoteLogger.log(context, Const.LOG_WARN, "ContactsSyncWorker: READ_CONTACTS permission not granted");
            return Result.failure();
        }

        List<ContactInfo> contacts = readContacts();
        if (contacts.isEmpty()) {
            Log.i(Const.LOG_TAG, "ContactsSyncWorker: no contacts to upload");
            return Result.success();
        }

        if (!upload(contacts)) {
            RemoteLogger.log(context, Const.LOG_WARN, "ContactsSyncWorker: upload failed, will retry next cycle");
            return Result.failure();
        }

        Log.i(Const.LOG_TAG, "ContactsSyncWorker: uploaded " + contacts.size() + " contact(s)");
        return Result.success();
    }

    private List<ContactInfo> readContacts() {
        List<ContactInfo> result = new ArrayList<>();
        Cursor cursor = context.getContentResolver().query(
                ContactsContract.Contacts.CONTENT_URI,
                new String[]{ContactsContract.Contacts._ID, ContactsContract.Contacts.DISPLAY_NAME_PRIMARY},
                null, null, ContactsContract.Contacts.DISPLAY_NAME_PRIMARY + " ASC");
        if (cursor == null) {
            return result;
        }
        try {
            int idIdx   = cursor.getColumnIndexOrThrow(ContactsContract.Contacts._ID);
            int nameIdx = cursor.getColumnIndexOrThrow(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY);
            while (cursor.moveToNext()) {
                String contactId = cursor.getString(idIdx);
                String name      = cursor.getString(nameIdx);

                ContactInfo info = new ContactInfo();
                info.setName(name != null ? name : "");
                info.setPhones(readPhones(contactId));
                info.setEmails(readEmails(contactId));
                result.add(info);
            }
        } finally {
            cursor.close();
        }
        return result;
    }

    private List<String> readPhones(String contactId) {
        List<String> phones = new ArrayList<>();
        Cursor cursor = context.getContentResolver().query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                new String[]{ContactsContract.CommonDataKinds.Phone.NUMBER},
                ContactsContract.CommonDataKinds.Phone.CONTACT_ID + " = ?",
                new String[]{contactId}, null);
        if (cursor == null) return phones;
        try {
            int numIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.NUMBER);
            while (cursor.moveToNext()) {
                String number = cursor.getString(numIdx);
                if (number != null && !number.isEmpty()) {
                    phones.add(number);
                }
            }
        } finally {
            cursor.close();
        }
        return phones;
    }

    private List<String> readEmails(String contactId) {
        List<String> emails = new ArrayList<>();
        Cursor cursor = context.getContentResolver().query(
                ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                new String[]{ContactsContract.CommonDataKinds.Email.ADDRESS},
                ContactsContract.CommonDataKinds.Email.CONTACT_ID + " = ?",
                new String[]{contactId}, null);
        if (cursor == null) return emails;
        try {
            int addrIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Email.ADDRESS);
            while (cursor.moveToNext()) {
                String addr = cursor.getString(addrIdx);
                if (addr != null && !addr.isEmpty()) {
                    emails.add(addr);
                }
            }
        } finally {
            cursor.close();
        }
        return emails;
    }

    private boolean upload(List<ContactInfo> contacts) {
        ServerService primary   = ServerServiceKeeper.getServerServiceInstance(context);
        ServerService secondary = ServerServiceKeeper.getSecondaryServerServiceInstance(context);
        String project  = settingsHelper.getServerProject();
        String deviceId = settingsHelper.getDeviceId();

        try {
            Response<ResponseBody> r = primary.sendContacts(project, deviceId, contacts).execute();
            if (r.isSuccessful()) return true;
        } catch (Exception e) {
            e.printStackTrace();
        }

        try {
            Response<ResponseBody> r = secondary.sendContacts(project, deviceId, contacts).execute();
            return r.isSuccessful();
        } catch (Exception e) {
            e.printStackTrace();
        }

        return false;
    }
}
