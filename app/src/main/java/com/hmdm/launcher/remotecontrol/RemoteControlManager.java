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

import com.hmdm.launcher.BuildConfig;
import com.hmdm.launcher.Const;
import com.hmdm.launcher.helper.CryptoHelper;
import com.hmdm.launcher.helper.SettingsHelper;
import com.hmdm.launcher.json.ServerConfig;
import com.hmdm.launcher.server.ServerService;
import com.hmdm.launcher.server.ServerServiceKeeper;
import com.hmdm.launcher.util.PushNotificationMqttWrapper;
import com.hmdm.launcher.util.RemoteLogger;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import okhttp3.MediaType;
import okhttp3.RequestBody;
import okhttp3.ResponseBody;
import retrofit2.Response;

@RequiresApi(api = Build.VERSION_CODES.LOLLIPOP)
public class RemoteControlManager {

    private static final String TAG = "RemoteControlManager";
    private static final String DEFAULT_STUN_URL = "stun:stun.l.google.com:19302";
    private static RemoteControlManager instance;
    // Single thread keeps HTTP signaling in order; ICE candidates arrive in bursts
    private static final ExecutorService httpSignalingExecutor = Executors.newSingleThreadExecutor();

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

    // The server sends the full list in "stunUrls", in priority order. "stunUrl" is only its first entry.
    private static ArrayList<String> parseStunUrls(JSONObject payload) {
        ArrayList<String> urls = new ArrayList<>();
        JSONArray array = payload.optJSONArray("stunUrls");
        if (array != null) {
            for (int i = 0; i < array.length(); i++) {
                String url = array.optString(i, "").trim();
                if (!url.isEmpty()) {
                    urls.add(url);
                }
            }
        }
        if (urls.isEmpty()) {
            String single = payload.optString("stunUrl", "").trim();
            urls.add(single.isEmpty() ? DEFAULT_STUN_URL : single);
        }
        return urls;
    }

    public void handleStartSession(JSONObject payload) {
        if (payload == null) {
            RemoteLogger.log(context, Const.LOG_WARN, "RC: start session with null payload");
            return;
        }

        try {
            sessionId = payload.getInt("sessionId");
            ArrayList<String> stunUrls = parseStunUrls(payload);
            String turnUrl = payload.optString("turnUrl", "");
            String turnUsername = payload.optString("turnUsername", "");
            String turnPassword = payload.optString("turnPassword", "");

            Log.d(TAG, "RC startSession: stunUrls=" + stunUrls + " turnUrl=" + turnUrl + " turnUsername=" + turnUsername);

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
            serviceIntent.putStringArrayListExtra("stunUrls", stunUrls);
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
        String body = message.toString();
        if (usesMqttSignaling()) {
            PushNotificationMqttWrapper.getInstance().publishQos0("rc/toServer/" + deviceNumber, body);
        } else {
            httpSignalingExecutor.execute(() -> postSignalingOverHttp(body));
        }
    }

    // MQTT devices keep the MQTT path while the broker is connected; everything else uses HTTP
    private boolean usesMqttSignaling() {
        try {
            ServerConfig config = SettingsHelper.getInstance(context).getConfig();
            String pushOptions = config != null ? config.getPushOptions() : null;
            boolean mqttPush = ServerConfig.PUSH_OPTIONS_MQTT_WORKER.equals(pushOptions)
                    || ServerConfig.PUSH_OPTIONS_MQTT_ALARM.equals(pushOptions);
            return mqttPush && PushNotificationMqttWrapper.getInstance().isConnected();
        } catch (Exception e) {
            return false;
        }
    }

    private void postSignalingOverHttp(String body) {
        try {
            SettingsHelper settingsHelper = SettingsHelper.getInstance(context);
            String path = settingsHelper.getServerProject() + "/rest/plugins/remotecontrol/public/sessions/"
                    + URLEncoder.encode(deviceNumber, "utf8") + "/signal";
            String signature = CryptoHelper.getSHA1String(BuildConfig.REQUEST_SIGNATURE + path);
            RequestBody requestBody = RequestBody.create(MediaType.parse("application/json; charset=utf-8"), body);

            if (!trySignalingPost(ServerServiceKeeper.getServerServiceInstance(context), settingsHelper, signature, requestBody)
                    && !trySignalingPost(ServerServiceKeeper.getSecondaryServerServiceInstance(context), settingsHelper, signature, requestBody)) {
                RemoteLogger.log(context, Const.LOG_WARN, "RC: failed to send signaling message to server");
            }
        } catch (Exception e) {
            RemoteLogger.log(context, Const.LOG_WARN, "RC: failed to send signaling message: " + e.getMessage());
        }
    }

    // Returns false on network error or 5xx so the caller can try the secondary server. 4xx is final.
    private boolean trySignalingPost(ServerService service, SettingsHelper settingsHelper,
                                     String signature, RequestBody requestBody) {
        try {
            Response<ResponseBody> response = service.sendRemoteControlSignal(
                    settingsHelper.getServerProject(), deviceNumber, signature, requestBody).execute();
            ResponseBody responseBody = response.isSuccessful() ? response.body() : response.errorBody();
            if (responseBody != null) {
                responseBody.close();
            }
            if (response.code() >= 500) {
                return false;
            }
            if (!response.isSuccessful()) {
                RemoteLogger.log(context, Const.LOG_WARN, "RC: server rejected signaling message: HTTP " + response.code());
            }
            return true;
        } catch (Exception e) {
            return false;
        }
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
