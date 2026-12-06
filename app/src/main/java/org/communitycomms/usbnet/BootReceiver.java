// SPDX-License-Identifier: Apache-2.0
package org.communitycomms.usbnet;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.Build;

/**
 * Optional, off by default (My node > "Also at phone start-up"): when the phone starts with an HT-HD01 on its USB-C,
 * switch it to native Ethernet. Needs the USB permission to have been kept (Android's "Always" for this app); without
 * it, or in VPN mode, leaves a notification to tap.
 */
public final class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(final Context c, Intent i) {
        if (i == null || !Intent.ACTION_BOOT_COMPLETED.equals(i.getAction())) return;
        if (!App.prefs(c).getBoolean(App.P_BOOT, false)) return;
        App.init(c);
        final PendingResult pr = goAsync();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    UsbManager um = (UsbManager) c.getSystemService(Context.USB_SERVICE);
                    UsbDevice d = null;
                    for (int k = 0; k < 15 && d == null; k++) {
                        d = Engine.find(um);
                        if (d == null) ChipDriver.sleep(2000);
                    }
                    if (d == null) return;
                    DebugLog.i("Start-up: HT-HD01 found on USB");
                    if (App.prefs(c).getBoolean(App.P_VPN_MODE, false) || !um.hasPermission(d) || Build.VERSION.SDK_INT < 21)
                        note(c, "HT-HD01 on USB: tap to connect");
                    else {
                        String r = NodeNet.toEthernet(um, d);
                        DebugLog.i("Start-up: switch -> " + r);
                        if (!"switched".equals(r) && !"already".equals(r)) note(c, "HT-HD01 on USB: " + r + " (tap to try again)");
                    }
                } catch (Exception e) {
                    DebugLog.i("Start-up: " + e);
                } finally {
                    pr.finish();
                }
            }
        }, "omt-boot").start();
    }

    private static void note(Context c, String text) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel("node", "Node on USB", NotificationManager.IMPORTANCE_DEFAULT));
            b = new Notification.Builder(c, "node");
        } else b = new Notification.Builder(c);
        int fl = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
        Intent open = new Intent(c, MainActivity.class).putExtra("connect", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        b.setContentTitle(c.getString(R.string.app_name)).setContentText(text).setSmallIcon(android.R.drawable.stat_notify_more)
                .setAutoCancel(true).setContentIntent(PendingIntent.getActivity(c, 21, open, fl | PendingIntent.FLAG_UPDATE_CURRENT));
        nm.notify(21, b.build());
    }
}
