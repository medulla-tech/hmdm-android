/*
 * SPDX-FileCopyrightText: 2024-2026 Medulla / Natsu, http://www.medulla-tech.io
 * SPDX-License-Identifier: GPL-3.0-or-later
*/

package com.hmdm.launcher.remotecontrol;

import android.content.Context;
import android.os.Build;
import android.util.Log;

import androidx.annotation.RequiresApi;

import org.json.JSONObject;

@RequiresApi(api = Build.VERSION_CODES.LOLLIPOP)
public class RCInputInjector {

    private static final String TAG = "RCInputInjector";

    private static float lastX = -1;
    private static float lastY = -1;

    public static void inject(Context context, JSONObject input) {
        try {
            String type = input.getString("type");

            if ("touch".equals(type)) {
                handleTouch(input);
            } else if ("key".equals(type)) {
                handleKey(input);
            }
        } catch (Exception e) {
            Log.e(TAG, "Error injecting input", e);
        }
    }

    private static void handleTouch(JSONObject input) throws Exception {
        String action = input.getString("action");
        float x = (float) input.getDouble("x");
        float y = (float) input.getDouble("y");

        RCAccessibilityService service = RCAccessibilityService.getInstance();
        if (service == null) return;

        if ("down".equals(action)) {
            lastX = x;
            lastY = y;
        } else if ("up".equals(action)) {
            if (lastX >= 0 && lastY >= 0) {
                float dx = Math.abs(x - lastX);
                float dy = Math.abs(y - lastY);
                if (dx < 0.02f && dy < 0.02f) {
                    service.performTap(x, y);
                } else {
                    service.performSwipe(lastX, lastY, x, y);
                }
            }
            lastX = -1;
            lastY = -1;
        }
    }

    private static void handleKey(JSONObject input) throws Exception {
        int keyCode = input.getInt("keyCode");

        RCAccessibilityService service = RCAccessibilityService.getInstance();
        if (service == null) return;

        switch (keyCode) {
            case 4:
                service.performBack();
                break;
            case 3:
                service.performHome();
                break;
            case 187:
                service.performRecents();
                break;
        }
    }
}
