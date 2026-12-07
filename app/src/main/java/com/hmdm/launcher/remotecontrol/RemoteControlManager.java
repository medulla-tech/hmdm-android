/*
 * SPDX-FileCopyrightText: 2024-2026 Medulla / Natsu, http://www.medulla-tech.io
 * SPDX-License-Identifier: GPL-3.0-or-later
*/

package com.hmdm.launcher.remotecontrol;

import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

import androidx.annotation.RequiresApi;

import com.hmdm.launcher.Const;
import com.hmdm.launcher.helper.SettingsHelper;
import com.hmdm.launcher.util.PushNotificationMqttWrapper;
import com.hmdm.launcher.util.RemoteLogger;

import org.json.JSONObject;

@RequiresApi(api = Build.VERSION_CODES.LOLLIPOP)
public class RemoteControlManager {

    private static final String TAG = "RemoteControlManager";
    private static RemoteControlManager instance;

    private Context context;
    private RCWebRTCManager webRTCManager;
    private int sessionId;
    private String deviceNumber;
    private boolean active;

    public static synchronized RemoteControlManager getInstance(Context context) {
        if (instance == null) {
            instance = new RemoteControlManager(context.getApplicationContext());
        }
        return instance;
    }

    private RemoteControlManager(Context context) {
        this.context = context;
    }

    public void handleStartSession(JSONObject payload) {
        if (payload == null) {
            RemoteLogger.log(context, Const.LOG_WARN, "RC: start session with null payload");
            return;
        }

        try {
            sessionId = payload.getInt("sessionId");
            String stunUrl = payload.optString("stunUrl", "stun:stun.l.google.com:19302");
            String turnUrl = payload.optString("turnUrl", "");
            String turnUsername = payload.optString("turnUsername", "");
            String turnPassword = payload.optString("turnPassword", "");

            Log.d(TAG, "RC startSession: stunUrl=" + stunUrl + " turnUrl=" + turnUrl + " turnUsername=" + turnUsername);

            SettingsHelper helper = SettingsHelper.getInstance(context);
            if (helper != null) {
                deviceNumber = helper.getDeviceId();
            }
            if (deviceNumber == null || deviceNumber.isEmpty()) {
                RemoteLogger.log(context, Const.LOG_ERROR, "RC: cannot determine device number");
                return;
            }

            RemoteLogger.log(context, Const.LOG_INFO, "RC: starting session " + sessionId);

            Intent serviceIntent = new Intent(context, RemoteControlService.class);
            serviceIntent.setAction(RemoteControlService.ACTION_START);
            serviceIntent.putExtra("sessionId", sessionId);
            serviceIntent.putExtra("stunUrl", stunUrl);
            serviceIntent.putExtra("turnUrl", turnUrl);
            serviceIntent.putExtra("turnUsername", turnUsername);
            serviceIntent.putExtra("turnPassword", turnPassword);
            serviceIntent.putExtra("deviceNumber", deviceNumber);

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(serviceIntent);
            } else {
                context.startService(serviceIntent);
            }

            active = true;
        } catch (Exception e) {
            Log.e(TAG, "Error starting RC session", e);
            RemoteLogger.log(context, Const.LOG_ERROR, "RC: error starting session: " + e.getMessage());
        }
    }

    public void handleSignaling(JSONObject payload) {
        if (payload == null || webRTCManager == null) return;
        try {
            webRTCManager.handleSignalingMessage(payload);
        } catch (Exception e) {
            Log.e(TAG, "Error handling RC signaling", e);
        }
    }

    public void setWebRTCManager(RCWebRTCManager manager) {
        this.webRTCManager = manager;
    }

    public void sendSignaling(JSONObject message) {
        if (deviceNumber == null) return;
        String topic = "rc/toServer/" + deviceNumber;
        PushNotificationMqttWrapper.getInstance().publishQos0(topic, message.toString());
    }

    public void stopSession() {
        active = false;
        if (webRTCManager != null) {
            webRTCManager.dispose();
            webRTCManager = null;
        }
        Intent serviceIntent = new Intent(context, RemoteControlService.class);
        serviceIntent.setAction(RemoteControlService.ACTION_STOP);
        context.startService(serviceIntent);
        RemoteLogger.log(context, Const.LOG_INFO, "RC: session stopped");
    }

    public boolean isActive() {
        return active;
    }

    public int getSessionId() {
        return sessionId;
    }

    public Context getContext() {
        return context;
    }
}
