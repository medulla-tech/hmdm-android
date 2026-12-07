/*
 * SPDX-FileCopyrightText: 2024-2026 Medulla / Natsu, http://www.medulla-tech.io
 * SPDX-License-Identifier: GPL-3.0-or-later
*/

package com.hmdm.launcher.netfilter;

import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Log;

import com.hmdm.launcher.AdminReceiver;
import com.hmdm.launcher.helper.SettingsHelper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class NetworkFilterManager {

    private static final String TAG = "HmdmNetFilter";
    private static NetworkFilterManager instance;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    private NetworkFilterManager() {}

    public static synchronized NetworkFilterManager getInstance() {
        if (instance == null) {
            instance = new NetworkFilterManager();
        }
        return instance;
    }

    public void syncAndApply(final Context context) {
        executor.submit(() -> {
            try {
                NetFilterConfig config = fetchConfig(context);
                if (config == null) {
                    Log.w(TAG, "syncAndApply: no config received from server");
                    return;
                }
                applyConfig(context, config);
            } catch (Exception e) {
                Log.e(TAG, "syncAndApply failed", e);
            }
        });
    }

    public void applyConfig(Context context, NetFilterConfig config) {
        if (!config.isEnabled()) {
            stopVpn(context);
            return;
        }
        startVpn(context, config);
    }

    public void stopVpn(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                DevicePolicyManager dpm = (DevicePolicyManager) context.getSystemService(Context.DEVICE_POLICY_SERVICE);
                ComponentName admin = new ComponentName(context, AdminReceiver.class);
                if (dpm != null && dpm.isDeviceOwnerApp(context.getPackageName())) {
                    dpm.setAlwaysOnVpnPackage(admin, null, false);
                    Log.i(TAG, "Cleared always-on VPN via DPM");
                }
            } catch (Exception e) {
                Log.e(TAG, "Failed to clear always-on VPN", e);
            }
        }
        Intent stopIntent = new Intent(context, NetworkFilterVpnService.class);
        stopIntent.setAction(NetworkFilterVpnService.ACTION_STOP);
        context.startService(stopIntent);
        Log.i(TAG, "Stopping NetFilter VPN");
    }

    private void saveConfigToPrefs(Context context, NetFilterConfig config) {
        ArrayList<String> blocked = new ArrayList<>();
        ArrayList<String> allowed = new ArrayList<>();
        for (NetFilterRule rule : config.getRules()) {
            if ("BLOCK".equals(rule.getRuleType())) blocked.add(rule.getDomain());
            else if ("ALLOW".equals(rule.getRuleType())) allowed.add(rule.getDomain());
        }
        // Always allow the HMDM server itself to prevent self-lockout
        try {
            String baseUrl = SettingsHelper.getInstance(context).getBaseUrl();
            if (baseUrl != null && !baseUrl.isEmpty()) {
                android.net.Uri uri = android.net.Uri.parse(baseUrl);
                String serverHost = uri.getHost();
                if (serverHost != null && !serverHost.isEmpty() && !allowed.contains(serverHost)) {
                    allowed.add(serverHost);
                    Log.i(TAG, "Auto-allowed HMDM server hostname: " + serverHost);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Could not auto-allow server hostname", e);
        }
        SharedPreferences prefs = context.getSharedPreferences("netfilter", Context.MODE_PRIVATE);
        prefs.edit()
                .putString(NetworkFilterVpnService.EXTRA_FILTER_MODE, config.getFilterMode())
                .putString("blockedDomainsJson", new org.json.JSONArray(blocked).toString())
                .putString("allowedDomainsJson", new org.json.JSONArray(allowed).toString())
                .apply();
        Log.d(TAG, "Saved netfilter config to prefs: mode=" + config.getFilterMode()
                + " blocked=" + blocked.size() + " allowed=" + allowed.size());
    }

    private void startVpn(Context context, NetFilterConfig config) {
        saveConfigToPrefs(context, config);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                DevicePolicyManager dpm = (DevicePolicyManager) context.getSystemService(Context.DEVICE_POLICY_SERVICE);
                ComponentName admin = new ComponentName(context, AdminReceiver.class);
                if (dpm != null && dpm.isDeviceOwnerApp(context.getPackageName())) {
                    dpm.setAlwaysOnVpnPackage(admin, context.getPackageName(), false);
                    Log.i(TAG, "Set always-on VPN via DPM (silent, no consent dialog)");
                    return;
                }
            } catch (Exception e) {
                Log.w(TAG, "DPM setAlwaysOnVpnPackage failed, falling back to direct start", e);
            }
        }

        // Fallback: device is not owner — start service directly (VPN must already be consented)
        ArrayList<String> blocked = new ArrayList<>();
        ArrayList<String> allowed = new ArrayList<>();
        for (NetFilterRule rule : config.getRules()) {
            if ("BLOCK".equals(rule.getRuleType())) blocked.add(rule.getDomain());
            else if ("ALLOW".equals(rule.getRuleType())) allowed.add(rule.getDomain());
        }
        Intent intent = new Intent(context, NetworkFilterVpnService.class);
        intent.putExtra(NetworkFilterVpnService.EXTRA_FILTER_MODE, config.getFilterMode());
        intent.putStringArrayListExtra(NetworkFilterVpnService.EXTRA_BLOCKED_DOMAINS, blocked);
        intent.putStringArrayListExtra(NetworkFilterVpnService.EXTRA_ALLOWED_DOMAINS, allowed);
        context.startService(intent);
        Log.i(TAG, "Started NetFilter VPN directly: mode=" + config.getFilterMode()
                + " blocked=" + blocked.size() + " allowed=" + allowed.size());
    }

    private NetFilterConfig fetchConfig(Context context) throws Exception {
        SettingsHelper settings = SettingsHelper.getInstance(context);
        String baseUrl = settings.getBaseUrl();
        if (baseUrl == null || baseUrl.isEmpty()) {
            Log.w(TAG, "No server URL configured");
            return null;
        }
        String deviceId = settings.getDeviceId();
        if (deviceId == null || deviceId.isEmpty()) {
            Log.w(TAG, "No device ID configured");
            return null;
        }

        String serverProject = settings.getServerProject();
        String url = baseUrl + (serverProject != null && !serverProject.isEmpty() ? "/" + serverProject : "")
                + "/rest/plugins/netfilter/public/config/" + deviceId;

        Log.d(TAG, "Fetching netfilter config from: " + url);
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(10000);
        conn.setRequestMethod("GET");

        int responseCode = conn.getResponseCode();
        if (responseCode != 200) {
            Log.w(TAG, "Server returned HTTP " + responseCode + " for netfilter config");
            return null;
        }

        BufferedReader reader = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = reader.readLine()) != null) sb.append(line);
        reader.close();

        JSONObject json = new JSONObject(sb.toString());
        if (!"OK".equals(json.optString("status"))) {
            Log.w(TAG, "Server returned error for netfilter config: " + json.optString("message"));
            return null;
        }

        JSONObject data = json.optJSONObject("data");
        if (data == null) return null;

        NetFilterConfig config = new NetFilterConfig();
        config.setEnabled(data.optBoolean("enabled", false));
        config.setFilterMode(data.optString("filterMode", "BLOCKLIST"));

        List<NetFilterRule> rules = new ArrayList<>();
        JSONArray rulesArr = data.optJSONArray("rules");
        if (rulesArr != null) {
            for (int i = 0; i < rulesArr.length(); i++) {
                JSONObject r = rulesArr.getJSONObject(i);
                NetFilterRule rule = new NetFilterRule();
                rule.setDomain(r.optString("domain", ""));
                rule.setRuleType(r.optString("ruleType", "BLOCK"));
                rule.setEnabled(r.optBoolean("enabled", true));
                rules.add(rule);
            }
        }
        config.setRules(rules);
        return config;
    }

    public static class NetFilterConfig {
        private boolean enabled;
        private String filterMode;
        private List<NetFilterRule> rules = new ArrayList<>();

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }

        public String getFilterMode() { return filterMode; }
        public void setFilterMode(String filterMode) { this.filterMode = filterMode; }

        public List<NetFilterRule> getRules() { return rules; }
        public void setRules(List<NetFilterRule> rules) { this.rules = rules; }
    }

    public static class NetFilterRule {
        private String domain;
        private String ruleType;
        private boolean enabled;

        public String getDomain() { return domain; }
        public void setDomain(String domain) { this.domain = domain; }

        public String getRuleType() { return ruleType; }
        public void setRuleType(String ruleType) { this.ruleType = ruleType; }

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
    }
}
