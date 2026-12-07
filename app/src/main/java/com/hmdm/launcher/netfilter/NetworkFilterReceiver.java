/*
 * SPDX-FileCopyrightText: 2024-2026 Medulla / Natsu, http://www.medulla-tech.io
 * SPDX-License-Identifier: GPL-3.0-or-later
*/

package com.hmdm.launcher.netfilter;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class NetworkFilterReceiver extends BroadcastReceiver {

    public static final String ACTION_SYNC = "com.hmdm.push.netFilterUpdate";

    @Override
    public void onReceive(Context context, Intent intent) {
        NetworkFilterManager.getInstance().syncAndApply(context);
    }
}
