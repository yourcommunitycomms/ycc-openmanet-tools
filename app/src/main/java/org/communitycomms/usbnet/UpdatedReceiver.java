// SPDX-License-Identifier: Apache-2.0
package org.communitycomms.usbnet;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** After this app is updated: run all tests again by themselves (when hands-free testing is on). */
public final class UpdatedReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        if (!Intent.ACTION_MY_PACKAGE_REPLACED.equals(i.getAction())) return;
        DebugLog.init(c);
        if (!c.getSharedPreferences("usbnet", Context.MODE_PRIVATE).getBoolean("devAuto", BuildConfig.DEV_AUTO)) return;
        DebugLog.i("Updated to 0.1." + BuildConfig.VERSION_CODE + ": running all tests");
        c.getSharedPreferences("usbnet", Context.MODE_PRIVATE).edit().putInt("testedVersion", BuildConfig.VERSION_CODE).apply();
        TestService.start(c, "update");
    }
}
