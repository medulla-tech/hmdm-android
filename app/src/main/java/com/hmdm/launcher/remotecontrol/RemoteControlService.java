/*
 * SPDX-FileCopyrightText: 2024-2026 Medulla / Natsu, http://www.medulla-tech.io
 * SPDX-License-Identifier: GPL-3.0-or-later
*/

package com.hmdm.launcher.remotecontrol;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;
import androidx.core.app.NotificationCompat;

import com.hmdm.launcher.Const;
import com.hmdm.launcher.R;
import com.hmdm.launcher.util.RemoteLogger;

import java.util.ArrayList;

@RequiresApi(api = Build.VERSION_CODES.LOLLIPOP)
public class RemoteControlService extends Service {

    private static final String TAG = "RemoteControlService";
    public static final String ACTION_START = "com.hmdm.rc.START";
    public static final String ACTION_STOP = "com.hmdm.rc.STOP";
    public static final String ACTION_PROJECTION_RESULT = "com.hmdm.rc.PROJECTION_RESULT";
    private static final String CHANNEL_ID = "hmdm_rc_channel";
    private static final int NOTIFICATION_ID = 7890;

    private static int pendingResultCode;
    private static Intent pendingResultData;

    private RCWebRTCManager webRTCManager;

    public static void setProjectionResult(int resultCode, Intent data) {
        pendingResultCode = resultCode;
        pendingResultData = data;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            stopSelf();
            return START_NOT_STICKY;
        }

        String action = intent.getAction();

        if (ACTION_STOP.equals(action)) {
            cleanup();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }

        if (ACTION_START.equals(action)) {
            // On Android 14+, startForeground with mediaProjection type requires the
            // MediaProjection token — defer it to ACTION_PROJECTION_RESULT.
            // For older versions, start foreground here without the token.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIFICATION_ID, createNotification());
            }

            int sessionId = intent.getIntExtra("sessionId", -1);
            ArrayList<String> stunUrls = intent.getStringArrayListExtra("stunUrls");
            String turnUrl = intent.getStringExtra("turnUrl");
            String turnUsername = intent.getStringExtra("turnUsername");
            String turnPassword = intent.getStringExtra("turnPassword");
            String deviceNumber = intent.getStringExtra("deviceNumber");

            RemoteLogger.log(this, Const.LOG_INFO, "RC: service started, requesting projection");

            Intent permIntent = new Intent(this, ScreenCaptureRequestActivity.class);
            permIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            permIntent.putExtra("sessionId", sessionId);
            permIntent.putStringArrayListExtra("stunUrls", stunUrls);
            permIntent.putExtra("turnUrl", turnUrl);
            permIntent.putExtra("turnUsername", turnUsername);
            permIntent.putExtra("turnPassword", turnPassword);
            permIntent.putExtra("deviceNumber", deviceNumber);
            startActivity(permIntent);

            return START_NOT_STICKY;
        }

        if (ACTION_PROJECTION_RESULT.equals(action)) {
            if (pendingResultCode != Activity.RESULT_OK || pendingResultData == null) {
                RemoteLogger.log(this, Const.LOG_WARN, "RC: projection denied by user");
                cleanup();
                stopForeground(true);
                stopSelf();
                return START_NOT_STICKY;
            }

            // Android 14+ requires startForeground with mediaProjection token
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
                startForeground(NOTIFICATION_ID, createNotification(),
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            }

            int sessionId = intent.getIntExtra("sessionId", -1);
            ArrayList<String> stunUrls = intent.getStringArrayListExtra("stunUrls");
            String turnUrl = intent.getStringExtra("turnUrl");
            String turnUsername = intent.getStringExtra("turnUsername");
            String turnPassword = intent.getStringExtra("turnPassword");
            String deviceNumber = intent.getStringExtra("deviceNumber");

            try {
                if (pendingResultData == null) {
                    RemoteLogger.log(this, Const.LOG_ERROR, "RC: no projection result data");
                    cleanup();
                    stopForeground(true);
                    stopSelf();
                    return START_NOT_STICKY;
                }

                Intent resultData = pendingResultData;
                pendingResultCode = 0;
                pendingResultData = null;

                RemoteControlManager rcManager = RemoteControlManager.getInstance(this);
                webRTCManager = new RCWebRTCManager(this, rcManager, resultData,
                        stunUrls, turnUrl, turnUsername, turnPassword);
                rcManager.setWebRTCManager(webRTCManager);
                webRTCManager.start();

                RemoteLogger.log(this, Const.LOG_INFO, "RC: WebRTC started, waiting for connection");
            } catch (Exception e) {
                Log.e(TAG, "Error starting WebRTC", e);
                RemoteLogger.log(this, Const.LOG_ERROR, "RC: error starting WebRTC: " + e.getMessage());
                cleanup();
                stopForeground(true);
                stopSelf();
            }

            return START_NOT_STICKY;
        }

        return START_NOT_STICKY;
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        cleanup();
        super.onDestroy();
    }

    private void cleanup() {
        pendingResultCode = 0;
        pendingResultData = null;
        if (webRTCManager != null) {
            webRTCManager.dispose();
            webRTCManager = null;
        }
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(CHANNEL_ID,
                    "Remote Control", NotificationManager.IMPORTANCE_LOW);
            channel.setDescription("Remote control session active");
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) {
                nm.createNotificationChannel(channel);
            }
        }
    }

    private Notification createNotification() {
        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle("Remote Control")
                .setContentText("Screen is being shared")
                .setSmallIcon(R.drawable.ic_mqtt_service)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setOngoing(true)
                .build();
    }
}
