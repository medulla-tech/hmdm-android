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

package com.hmdm.launcher.pro;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AppOpsManager;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.PixelFormat;
import android.location.Location;
import android.os.Build;
import android.os.Process;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

import com.hmdm.launcher.AdminReceiver;
import com.hmdm.launcher.R;
import com.hmdm.launcher.db.DatabaseHelper;
import com.hmdm.launcher.db.LocationTable;
import com.hmdm.launcher.helper.SettingsHelper;
import com.hmdm.launcher.json.ServerConfig;
import com.hmdm.launcher.util.Utils;

import java.util.Calendar;

public class ProUtils {

    public static boolean isPro() {
        return true;
    }

    public static boolean kioskModeRequired(Context context) {
        try {
            ServerConfig config = SettingsHelper.getInstance(context).getConfig();
            return config != null && config.isKioskMode();
        } catch (Exception e) {
            e.printStackTrace();
            return false;
        }
    }

    public static void initCrashlytics(Context context) {
    }

    public static void sendExceptionToCrashlytics(Throwable e) {
    }

    public static boolean checkAccessibilityService(Context context) {
        try {
            String enabled = Settings.Secure.getString(
                    context.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            return enabled != null && enabled.contains(context.getPackageName());
        } catch (Exception e) {
            e.printStackTrace();
            return false;
        }
    }

    public static boolean checkUsageStatistics(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) {
            return true;
        }
        try {
            DevicePolicyManager dpm = (DevicePolicyManager)
                    context.getSystemService(Context.DEVICE_POLICY_SERVICE);
            if (dpm != null && dpm.isDeviceOwnerApp(context.getPackageName())) {
                return true;
            }

            AppOpsManager appOps =
                    (AppOpsManager) context.getSystemService(Context.APP_OPS_SERVICE);
            if (appOps == null) return false;
            int mode = appOps.checkOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.getPackageName());
            return mode == AppOpsManager.MODE_ALLOWED;
        } catch (Exception e) {
            e.printStackTrace();
            return false;
        }
    }

    public static View preventStatusBarExpansion(Activity activity) {
        try {
            int sbHeight = 0;
            int resId = activity.getResources()
                    .getIdentifier("status_bar_height", "dimen", "android");
            if (resId > 0) {
                sbHeight = activity.getResources().getDimensionPixelSize(resId);
            }
            if (sbHeight <= 0) {
                sbHeight = Math.round(24 * activity.getResources().getDisplayMetrics().density);
            }

            View blockView = new View(activity);

            WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    sbHeight,
                    Utils.OverlayWindowType(),
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            params.gravity = Gravity.TOP;

            WindowManager wm =
                    (WindowManager) activity.getSystemService(Context.WINDOW_SERVICE);
            if (wm != null) {
                wm.addView(blockView, params);
                return blockView;
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return null;
    }

    public static View preventApplicationsList(Activity activity) {
        try {
            int width = activity.getResources().getDimensionPixelSize(
                    R.dimen.prevent_applications_list_width);

            View blockView = new View(activity);

            WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                    width,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    Utils.OverlayWindowType(),
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            params.gravity = Gravity.RIGHT;

            WindowManager wm =
                    (WindowManager) activity.getSystemService(Context.WINDOW_SERVICE);
            if (wm != null) {
                wm.addView(blockView, params);
                return blockView;
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return null;
    }

    public static View createKioskUnlockButton(Activity activity) {
        try {
            int sizePx = Math.round(50 * activity.getResources().getDisplayMetrics().density);

            View button = new View(activity);

            WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                    sizePx,
                    sizePx,
                    Utils.OverlayWindowType(),
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            params.gravity = Gravity.BOTTOM | Gravity.RIGHT;

            WindowManager wm =
                    (WindowManager) activity.getSystemService(Context.WINDOW_SERVICE);
            if (wm != null) {
                wm.addView(button, params);
                return button;
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return null;
    }

    public static boolean isKioskAppInstalled(Context context) {
        try {
            ServerConfig config = SettingsHelper.getInstance(context).getConfig();
            if (config == null) return false;
            String mainApp = config.getMainApp();
            if (mainApp == null || mainApp.trim().isEmpty()) return false;
            context.getPackageManager().getPackageInfo(mainApp.trim(), 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        } catch (Exception e) {
            e.printStackTrace();
            return false;
        }
    }

    public static boolean isKioskModeRunning(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                ActivityManager am =
                        (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
                if (am != null) {
                    return am.getLockTaskModeState()
                            != ActivityManager.LOCK_TASK_MODE_NONE;
                }
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
        return false;
    }

    public static Intent getKioskAppIntent(String kioskApp, Activity activity) {
        if (kioskApp == null || kioskApp.trim().isEmpty()) return null;
        try {
            Intent intent = activity.getPackageManager()
                    .getLaunchIntentForPackage(kioskApp.trim());
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            }
            return intent;
        } catch (Exception e) {
            e.printStackTrace();
            return null;
        }
    }

    public static boolean startCosuKioskMode(String kioskApp, Activity activity,
                                             boolean enableSettings) {
        if (kioskApp == null || kioskApp.trim().isEmpty()) return false;
        try {
            DevicePolicyManager dpm = (DevicePolicyManager)
                    activity.getSystemService(Context.DEVICE_POLICY_SERVICE);
            if (dpm == null || !dpm.isDeviceOwnerApp(activity.getPackageName())) {
                return false;
            }
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) {
                return false;
            }

            ComponentName admin = new ComponentName(activity, AdminReceiver.class);

            String[] allowed = enableSettings
                    ? new String[]{activity.getPackageName(), kioskApp.trim(),
                                   "com.android.settings"}
                    : new String[]{activity.getPackageName(), kioskApp.trim()};

            dpm.setLockTaskPackages(admin, allowed);

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                ServerConfig config = SettingsHelper.getInstance(activity).getConfig();
                dpm.setLockTaskFeatures(admin,
                        buildLockTaskFeatures(config, enableSettings));
            }

            activity.startLockTask();

            Intent kioskIntent = activity.getPackageManager()
                    .getLaunchIntentForPackage(kioskApp.trim());
            if (kioskIntent != null) {
                kioskIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                activity.startActivity(kioskIntent);
            }
            return true;
        } catch (Exception e) {
            e.printStackTrace();
            return false;
        }
    }

    public static void updateKioskOptions(Activity activity) {
        try {
            ServerConfig config = SettingsHelper.getInstance(activity).getConfig();
            if (config == null) return;

            DevicePolicyManager dpm = (DevicePolicyManager)
                    activity.getSystemService(Context.DEVICE_POLICY_SERVICE);
            if (dpm == null || !dpm.isDeviceOwnerApp(activity.getPackageName())) return;

            ComponentName admin = new ComponentName(activity, AdminReceiver.class);

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                dpm.setKeyguardDisabled(admin,
                        !Boolean.TRUE.equals(config.getKioskKeyguard()));
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                dpm.setLockTaskFeatures(admin,
                        buildLockTaskFeatures(config, false));
            }

            if (Boolean.TRUE.equals(config.getKioskScreenOn())) {
                activity.getWindow().addFlags(
                        WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public static void updateKioskAllowedApps(String kioskApp, Activity activity,
                                              boolean enableSettings) {
        if (kioskApp == null || kioskApp.trim().isEmpty()) return;
        try {
            DevicePolicyManager dpm = (DevicePolicyManager)
                    activity.getSystemService(Context.DEVICE_POLICY_SERVICE);
            if (dpm == null || !dpm.isDeviceOwnerApp(activity.getPackageName())) return;
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) return;

            ComponentName admin = new ComponentName(activity, AdminReceiver.class);

            String[] allowed = enableSettings
                    ? new String[]{activity.getPackageName(), kioskApp.trim(),
                                   "com.android.settings"}
                    : new String[]{activity.getPackageName(), kioskApp.trim()};

            dpm.setLockTaskPackages(admin, allowed);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public static void unlockKiosk(Activity activity) {
        try {
            activity.stopLockTask();
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public static void processConfig(Context context, ServerConfig config) {
    }

    public static void processLocation(Context context, Location location, String provider) {
        try {
            DatabaseHelper db = DatabaseHelper.instance(context);
            LocationTable.insert(db.getWritableDatabase(),
                    new LocationTable.Location(location));
            LocationTable.deleteOldItems(db.getWritableDatabase());
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public static String getAppName(Context context) {
        try {
            ServerConfig config = SettingsHelper.getInstance(context).getConfig();
            if (config != null && config.getAppName() != null
                    && !config.getAppName().isEmpty()) {
                return config.getAppName();
            }
        } catch (Exception ignored) {}
        return context.getString(R.string.app_name);
    }

    public static String getCopyright(Context context) {
        String vendor;
        try {
            ServerConfig config = SettingsHelper.getInstance(context).getConfig();
            vendor = (config != null && config.getVendor() != null)
                    ? config.getVendor()
                    : context.getString(R.string.vendor);
        } catch (Exception ignored) {
            vendor = context.getString(R.string.vendor);
        }
        return "(c) " + Calendar.getInstance().get(Calendar.YEAR) + " " + vendor;
    }

    @android.annotation.TargetApi(Build.VERSION_CODES.P)
    private static int buildLockTaskFeatures(ServerConfig config,
                                             boolean enableSettings) {
        int features = DevicePolicyManager.LOCK_TASK_FEATURE_NONE;
        if (config == null) return features;

        if (Boolean.TRUE.equals(config.getKioskHome())) {
            features |= DevicePolicyManager.LOCK_TASK_FEATURE_HOME;
        }
        if (Boolean.TRUE.equals(config.getKioskRecents())) {
            features |= DevicePolicyManager.LOCK_TASK_FEATURE_OVERVIEW;
        }
        if (Boolean.TRUE.equals(config.getKioskNotifications())) {
            features |= DevicePolicyManager.LOCK_TASK_FEATURE_NOTIFICATIONS;
        }
        if (Boolean.TRUE.equals(config.getKioskSystemInfo())) {
            features |= DevicePolicyManager.LOCK_TASK_FEATURE_SYSTEM_INFO;
        }
        if (Boolean.TRUE.equals(config.getKioskKeyguard())) {
            features |= DevicePolicyManager.LOCK_TASK_FEATURE_KEYGUARD;
        }
        if (!Boolean.TRUE.equals(config.getKioskLockButtons()) || enableSettings) {
            features |= DevicePolicyManager.LOCK_TASK_FEATURE_GLOBAL_ACTIONS;
        }
        return features;
    }
}
