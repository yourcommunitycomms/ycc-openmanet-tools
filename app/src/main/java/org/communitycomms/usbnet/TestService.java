// SPDX-License-Identifier: Apache-2.0
package org.communitycomms.usbnet;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.net.VpnService;
import android.os.Build;
import android.os.IBinder;

import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Hands-free testing: runs every test in the background (foreground service with a notification, so the phone can be
 * put down), uploads the log, then keeps checking for updates. A new version installs itself where Android allows,
 * and the app runs the tests again after the update (see UpdatedReceiver).
 */
public final class TestService extends Service {
    public static final String EXTRA_REASON = "reason";
    private static final String CH = "tests";
    private static volatile boolean running;
    private static volatile Thread worker;

    public static void start(Context c, String reason) {
        Intent i = new Intent(c, TestService.class).putExtra(EXTRA_REASON, reason);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Exception e) {
            DebugLog.i("Tests: could not start the test service (" + e.getMessage() + ")");
        }
    }

    private static volatile boolean testing;

    /** True while the tests themselves run (not while only watching for updates). */
    public static boolean busy() {
        return testing;
    }

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        DebugLog.init(this);
        note("Running the USB Ethernet tests");
        final String reason = intent != null && intent.getStringExtra(EXTRA_REASON) != null ? intent.getStringExtra(EXTRA_REASON) : "?";
        if (running && !testing) { // already watching for updates: just run the tests again
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        runAll(reason);
                    } catch (Throwable t) {
                        DebugLog.i("Tests: stopped by an error: " + t);
                    }
                }
            }, "usbnet-tests2").start();
        } else if (!running) {
            running = true;
            worker = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        runAll(reason);
                        watchUpdates();
                    } catch (Throwable t) {
                        DebugLog.i("Tests: stopped by an error: " + t);
                    } finally {
                        running = false;
                        stopSelf();
                    }
                }
            }, "usbnet-tests");
            worker.start();
        }
        return START_NOT_STICKY;
    }

    private void note(String text) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel(CH, "Tests and updates", NotificationManager.IMPORTANCE_LOW));
            b = new Notification.Builder(this, CH);
        } else b = new Notification.Builder(this);
        int fl = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
        b.setContentTitle("YCC OpenMANET Tools").setContentText(text).setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), fl)).setOngoing(true);
        Notification n = b.build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(11, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        else startForeground(11, n);
    }

    private SharedPreferences prefs() {
        return getSharedPreferences("usbnet", MODE_PRIVATE);
    }

    private String updateUrl() {
        return prefs().getString("updateUrl", BuildConfig.UPDATE_URL);
    }

    /** All tests, one after the other, then the log goes to the server by itself. */
    void runAll(String reason) {
        testing = true;
        try {
            runAllInner(reason);
        } finally {
            testing = false;
        }
    }

    private void runAllInner(String reason) {
        DebugLog.i("==== Run all tests (0.1." + BuildConfig.VERSION_CODE + ", started by " + reason + ")");
        StringBuilder sum = new StringBuilder();
        UsbManager um = (UsbManager) getSystemService(USB_SERVICE);
        UsbDevice d = Engine.find(um);
        if (d == null) {
            DebugLog.i("Tests: no HT-HD01 plugged in (or not in USB mode)");
            sum.append("node: not found");
        } else if (!permission(um, d)) {
            sum.append("node: found, USB permission not given");
        } else {
            // 1. the app's own link (standard USB Ethernet, DHCP, ARP, ping)
            SharedPreferences p = prefs();
            Engine e = Engine.get();
            if (e.running()) {
                UsbVpnService.stopIt();
                e.stop();
            }
            e.promiscuous = false;
            e.vendorMode = false;
            e.start(um, d);
            NetStack.Lease l = null;
            for (int i = 0; i < 40 && e.running(); i++) {
                NetStack s = e.stack();
                if (s != null && s.lease() != null) {
                    l = s.lease();
                    break;
                }
                ChipDriver.sleep(1000);
            }
            String node = "10.41.224.225";
            if (l == null) sum.append("app link: NO address (").append(e.state).append(")");
            else {
                node = NetStack.ipStr(l.router != 0 ? l.router : l.server);
                sum.append("app link: address ").append(NetStack.ipStr(l.ip)).append(" from ").append(node);
                ChipDriver.sleep(4000); // the announce + 3 pings in the DHCP thread
                String ping = e.stack().ping(l.router != 0 ? l.router : l.server);
                DebugLog.i(ping);
                sum.append(", ping ").append(ping.contains("reply") ? "OK" : "no reply");
                // 2. ordinary apps through the VPN
                if (VpnService.prepare(this) == null) {
                    // the screen's "VPN on by itself" may already be starting it: don't start a second one
                    for (int i = 0; i < 6 && !e.vpnOn; i++) ChipDriver.sleep(500);
                    if (!e.vpnOn) startService(new Intent(this, UsbVpnService.class).putExtra(UsbVpnService.EXTRA_ROUTE, p.getString("route", "")));
                    for (int i = 0; i < 10 && !e.vpnOn; i++) ChipDriver.sleep(500);
                    ChipDriver.sleep(1500);
                    String g = get("http://" + node + "/");
                    DebugLog.i("Tests: GET http://" + node + "/ through the VPN: " + g);
                    sum.append(", node web page through VPN: ").append(g);
                    NetStack s = e.stack();
                    if (s != null) sum.append(String.format(" (VPN in %d out %d)", s.rxToTun, s.txFromTun));
                } else sum.append(", VPN not allowed yet (open the app and tap VPN on once)");
            }
            UsbVpnService.stopIt();
            e.stop();
            ChipDriver.sleep(1000);
            // 3. can Android take the chip as its own Ethernet?
            if (Build.VERSION.SDK_INT >= 21) {
                NativeTest.run(this, um, d, l == null ? null : node);
                sum.append("; native: see 'Native: RESULT'");
            }
        }
        DebugLog.i("==== SUMMARY: " + sum);
        DebugLog.i(LogUpload.send(updateUrl(), p("uploadUser", BuildConfig.UPLOAD_USER), p("uploadPass", BuildConfig.UPLOAD_PASS)));
        note("Tests done, log uploaded. Watching for updates.");
    }

    private String p(String k, String def) {
        return prefs().getString(k, def);
    }

    private boolean permission(UsbManager um, UsbDevice d) {
        if (um.hasPermission(d)) return true;
        DebugLog.i("Tests: asking for USB permission (tap OK on the phone)");
        Intent pi = new Intent("org.communitycomms.usbnet.USB_PERMISSION").setPackage(getPackageName());
        int fl = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
        um.requestPermission(d, PendingIntent.getBroadcast(this, 1, pi, fl | PendingIntent.FLAG_UPDATE_CURRENT));
        for (int i = 0; i < 120; i++) {
            if (um.hasPermission(d)) return true;
            ChipDriver.sleep(1000);
        }
        DebugLog.i("Tests: no USB permission after 2 minutes");
        return false;
    }

    /** Keeps checking for a newer version (every minute, for 8 hours) and installs it. */
    private void watchUpdates() {
        if (!prefs().getBoolean("devAuto", BuildConfig.DEV_AUTO)) return;
        long until = System.currentTimeMillis() + 8 * 3600 * 1000L;
        while (System.currentTimeMillis() < until) {
            ChipDriver.sleep(60000);
            String[] v = Updater.check(updateUrl());
            if (v != null && Long.parseLong(v[0]) > BuildConfig.VERSION_CODE) {
                DebugLog.i("Update: 0.1." + v[0] + " found by the background check, installing");
                note("Installing update 0.1." + v[0]);
                Updater.downloadNow(this, updateUrl(), v[1]);
                ChipDriver.sleep(120000); // if it needs a tap, give the user time; the update ends this process
            }
        }
    }

    private static String get(String url) {
        HttpURLConnection h = null;
        try {
            h = (HttpURLConnection) new URL(url).openConnection();
            h.setConnectTimeout(6000);
            h.setReadTimeout(6000);
            h.setInstanceFollowRedirects(false);
            return "HTTP " + h.getResponseCode();
        } catch (Exception e) {
            return "failed (" + e.getMessage() + ")";
        } finally {
            if (h != null) h.disconnect();
        }
    }
}
