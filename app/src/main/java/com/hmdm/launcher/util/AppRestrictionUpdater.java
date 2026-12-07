package com.hmdm.launcher.util;

import android.annotation.TargetApi;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;

import com.hmdm.launcher.json.ApplicationSetting;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class AppRestrictionUpdater {

    // Matches keys like  server_configuration_list[0].server_url
    private static final Pattern INDEXED_KEY = Pattern.compile("^(.+)\\[(\\d+)]\\.(.+)$");

    @TargetApi(Build.VERSION_CODES.LOLLIPOP)
    public static void updateAppRestrictions(Context context, List<ApplicationSetting> appSettings) {
        // Per package: flat bundle values
        Map<String, Bundle> flatBundles = new HashMap<>();
        // Per package -> per array-name -> per index -> sub-bundle
        Map<String, Map<String, TreeMap<Integer, Bundle>>> indexedBundles = new HashMap<>();

        for (ApplicationSetting setting : appSettings) {
            String pkg = setting.getPackageId();
            String name = setting.getName();
            String val = setting.getValue();

            // Ensure flat bundle exists for this package
            if (!flatBundles.containsKey(pkg)) {
                flatBundles.put(pkg, new Bundle());
            }

            Matcher m = INDEXED_KEY.matcher(name);
            if (m.matches()) {
                // Indexed bundle key: e.g. server_configuration_list[0].server_url
                String arrayName = m.group(1);
                int index = Integer.parseInt(m.group(2));
                String subKey = m.group(3);

                if (!indexedBundles.containsKey(pkg)) {
                    indexedBundles.put(pkg, new HashMap<>());
                }
                Map<String, TreeMap<Integer, Bundle>> pkgArrays = indexedBundles.get(pkg);
                if (!pkgArrays.containsKey(arrayName)) {
                    pkgArrays.put(arrayName, new TreeMap<>());
                }
                TreeMap<Integer, Bundle> indexMap = pkgArrays.get(arrayName);
                if (!indexMap.containsKey(index)) {
                    indexMap.put(index, new Bundle());
                }
                Bundle subBundle = indexMap.get(index);
                putValue(subBundle, subKey, val);
            } else {
                // Flat key
                Bundle bundle = flatBundles.get(pkg);
                putValue(bundle, name, val);
            }
        }

        // Merge indexed bundle arrays into flat bundles
        for (Map.Entry<String, Map<String, TreeMap<Integer, Bundle>>> pkgEntry : indexedBundles.entrySet()) {
            String pkg = pkgEntry.getKey();
            Bundle bundle = flatBundles.get(pkg);
            for (Map.Entry<String, TreeMap<Integer, Bundle>> arrayEntry : pkgEntry.getValue().entrySet()) {
                String arrayName = arrayEntry.getKey();
                TreeMap<Integer, Bundle> indexMap = arrayEntry.getValue();
                Bundle[] bundleArray = indexMap.values().toArray(new Bundle[0]);
                bundle.putParcelableArray(arrayName, bundleArray);
            }
        }

        // Apply restrictions per package
        for (Map.Entry<String, Bundle> entry : flatBundles.entrySet()) {
            try {
                DevicePolicyManager dpm = (DevicePolicyManager) context.getSystemService(
                        Context.DEVICE_POLICY_SERVICE);
                ComponentName admin = LegacyUtils.getAdminComponentName(context);
                dpm.setApplicationRestrictions(admin, entry.getKey(), entry.getValue());
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
    }

    private static void putValue(Bundle bundle, String key, String val) {
        Integer intVal = getIntValue(val);
        if (val.equalsIgnoreCase("true")) {
            bundle.putBoolean(key, true);
        } else if (val.equalsIgnoreCase("false")) {
            bundle.putBoolean(key, false);
        } else if (intVal != null) {
            bundle.putInt(key, intVal);
        } else if (val.startsWith("\"") && val.endsWith("\"") && val.length() >= 2) {
            bundle.putString(key, val.substring(1, val.length() - 1));
        } else if (val.startsWith("[") && val.endsWith("]")) {
            try {
                JSONArray arr = new JSONArray(val);
                if (arr.length() > 0 && arr.get(0) instanceof JSONObject) {
                    Bundle[] bundles = new Bundle[arr.length()];
                    for (int i = 0; i < arr.length(); i++) {
                        bundles[i] = jsonObjectToBundle(arr.getJSONObject(i));
                    }
                    bundle.putParcelableArray(key, bundles);
                } else {
                    String[] strArr = new String[arr.length()];
                    for (int i = 0; i < arr.length(); i++) {
                        strArr[i] = arr.getString(i);
                    }
                    bundle.putStringArray(key, strArr);
                }
            } catch (JSONException e) {
                bundle.putString(key, val);
            }
        } else if (val.startsWith("{") && val.endsWith("}")) {
            try {
                bundle.putBundle(key, jsonObjectToBundle(new JSONObject(val)));
            } catch (JSONException e) {
                bundle.putString(key, val);
            }
        } else {
            bundle.putString(key, val);
        }
    }

    private static Bundle jsonObjectToBundle(JSONObject json) throws JSONException {
        Bundle bundle = new Bundle();
        Iterator<String> keys = json.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            Object value = json.get(key);
            if (value instanceof JSONObject) {
                bundle.putBundle(key, jsonObjectToBundle((JSONObject) value));
            } else if (value instanceof JSONArray) {
                JSONArray arr = (JSONArray) value;
                if (arr.length() > 0 && arr.get(0) instanceof JSONObject) {
                    Bundle[] bundles = new Bundle[arr.length()];
                    for (int i = 0; i < arr.length(); i++) {
                        bundles[i] = jsonObjectToBundle(arr.getJSONObject(i));
                    }
                    bundle.putParcelableArray(key, bundles);
                } else {
                    String[] strArr = new String[arr.length()];
                    for (int i = 0; i < arr.length(); i++) {
                        strArr[i] = arr.get(i).toString();
                    }
                    bundle.putStringArray(key, strArr);
                }
            } else if (value instanceof Boolean) {
                bundle.putBoolean(key, (Boolean) value);
            } else if (value instanceof Integer) {
                bundle.putInt(key, (Integer) value);
            } else {
                bundle.putString(key, value.toString());
            }
        }
        return bundle;
    }

    private static Integer getIntValue(String val) {
        try {
            return Integer.parseInt(val);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
