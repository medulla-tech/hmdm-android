/*
 * SPDX-FileCopyrightText: 2024-2026 Medulla / Natsu, http://www.medulla-tech.io
 * SPDX-License-Identifier: GPL-3.0-or-later
*/

package com.hmdm.launcher.remotecontrol;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;

import androidx.annotation.RequiresApi;

import java.util.ArrayList;

@RequiresApi(api = Build.VERSION_CODES.LOLLIPOP)
public class ScreenCaptureRequestActivity extends Activity {

    private static final int REQUEST_CODE_SCREEN_CAPTURE = 1001;

    private int sessionId;
    private ArrayList<String> stunUrls;
    private String turnUrl;
    private String turnUsername;
    private String turnPassword;
    private String deviceNumber;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // If the system is recreating this activity (e.g. config change), don't re-request
        // the permission — that would overwrite the static with a new token before the
        // original dialog is answered, dropping the real result.
        if (savedInstanceState != null) {
            finish();
            return;
        }

        sessionId = getIntent().getIntExtra("sessionId", -1);
        stunUrls = getIntent().getStringArrayListExtra("stunUrls");
        turnUrl = getIntent().getStringExtra("turnUrl");
        turnUsername = getIntent().getStringExtra("turnUsername");
        turnPassword = getIntent().getStringExtra("turnPassword");
        deviceNumber = getIntent().getStringExtra("deviceNumber");

        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        startActivityForResult(mpm.createScreenCaptureIntent(), REQUEST_CODE_SCREEN_CAPTURE);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);

        if (requestCode == REQUEST_CODE_SCREEN_CAPTURE) {
            RemoteControlService.setProjectionResult(resultCode, data);

            Intent serviceIntent = new Intent(this, RemoteControlService.class);
            serviceIntent.setAction(RemoteControlService.ACTION_PROJECTION_RESULT);
            serviceIntent.putExtra("sessionId", sessionId);
            serviceIntent.putStringArrayListExtra("stunUrls", stunUrls);
            serviceIntent.putExtra("turnUrl", turnUrl);
            serviceIntent.putExtra("turnUsername", turnUsername);
            serviceIntent.putExtra("turnPassword", turnPassword);
            serviceIntent.putExtra("deviceNumber", deviceNumber);
            startService(serviceIntent);
        }

        finish();
    }
}
