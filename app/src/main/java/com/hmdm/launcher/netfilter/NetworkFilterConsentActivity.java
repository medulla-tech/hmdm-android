/*
 * SPDX-FileCopyrightText: 2024-2026 Medulla / Natsu, http://www.medulla-tech.io
 * SPDX-License-Identifier: GPL-3.0-or-later
*/

package com.hmdm.launcher.netfilter;

import android.app.Activity;
import android.content.Intent;
import android.net.VpnService;
import android.os.Bundle;
import android.util.Log;

public class NetworkFilterConsentActivity extends Activity {

    private static final String TAG = "HmdmNetFilter";
    private static final int REQUEST_CODE_VPN = 1002;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Intent prepare = VpnService.prepare(this);
        if (prepare == null) {
            startVpnService();
            finish();
        } else {
            startActivityForResult(prepare, REQUEST_CODE_VPN);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_CODE_VPN) {
            if (resultCode == RESULT_OK) {
                startVpnService();
            } else {
                Log.w(TAG, "User denied VPN consent");
            }
        }
        finish();
    }

    private void startVpnService() {
        Intent intent = new Intent(this, NetworkFilterVpnService.class);
        intent.putExtras(getIntent().getExtras() != null ? getIntent().getExtras() : new Bundle());
        startService(intent);
    }
}
