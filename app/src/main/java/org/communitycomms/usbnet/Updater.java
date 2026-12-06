// SPDX-License-Identifier: Apache-2.0
package org.communitycomms.usbnet;

import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;

import android.app.PendingIntent;
import android.content.pm.PackageInstaller;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Update check, like YCC's: the update folder holds version.txt (first line = version code, second = APK file name)
 * beside the APK. A newer code -> download the APK with Android's download manager and open the installer.
 */
public final class Updater {
    private Updater() {
    }

    /** {versionCode, apkName} from <base>version.txt, or null with the reason logged. Run off the UI thread. */
    public static String[] check(String base) {
        if (base == null || base.trim().length() == 0) {
            DebugLog.i("Update: no update address set");
            return null;
        }
        base = folder(base);
        HttpURLConnection h = null;
        try {
            h = (HttpURLConnection) new URL(base + "version.txt").openConnection();
            h.setConnectTimeout(6000);
            h.setReadTimeout(6000);
            h.setUseCaches(false);
            int code = h.getResponseCode();
            if (code != 200) {
                DebugLog.i("Update: " + base + "version.txt answered " + code);
                return null;
            }
            InputStream in = h.getInputStream();
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[1024];
            int n;
            while ((n = in.read(b)) > 0 && o.size() < 4096) o.write(b, 0, n);
            String[] lines = o.toString("UTF-8").trim().split("\\s*\\n\\s*");
            if (lines.length < 2 || !lines[0].trim().matches("\\d+")) {
                DebugLog.i("Update: version.txt is not readable");
                return null;
            }
            return new String[]{lines[0].trim(), lines[1].trim()};
        } catch (Exception e) {
            DebugLog.i("Update: could not reach " + base + " (" + e.getMessage() + ")");
            return null;
        } finally {
            if (h != null) h.disconnect();
        }
    }

    /** The update folder, always ending in '/'. A pasted APK or version.txt address works too. */
    public static String folder(String base) {
        base = base.trim();
        if (base.endsWith(".apk") || base.endsWith("version.txt")) base = base.substring(0, base.lastIndexOf('/') + 1);
        if (!base.endsWith("/")) base += "/";
        return base;
    }

    private static final String ACTION_INSTALLED = "org.communitycomms.usbnet.INSTALL_STATUS";
    private static volatile boolean busy;

    /**
     * Downloads the APK itself (plain HttpURLConnection, so it works wherever the update check works) and hands it to
     * Android's package installer, which asks the user to confirm. Android 4.x opens the file with the installer.
     */
    public static void download(final Context c, final String base, final String apk) {
        if (busy) {
            DebugLog.i("Update: already downloading");
            return;
        }
        busy = true;
        final Context app = c.getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String url = folder(base) + apk;
                    DebugLog.i("Update: downloading " + url);
                    File dir = app.getExternalFilesDir(null) != null ? app.getExternalFilesDir(null) : app.getFilesDir();
                    File f = new File(dir, "update.apk");
                    HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
                    h.setConnectTimeout(8000);
                    h.setReadTimeout(20000);
                    h.setUseCaches(false);
                    int code = h.getResponseCode();
                    if (code != 200) {
                        DebugLog.i("Update: download answered " + code);
                        h.disconnect();
                        return;
                    }
                    long total = 0;
                    InputStream in = h.getInputStream();
                    OutputStream o = new FileOutputStream(f);
                    byte[] b = new byte[16384];
                    int n;
                    while ((n = in.read(b)) > 0) {
                        o.write(b, 0, n);
                        total += n;
                    }
                    o.close();
                    h.disconnect();
                    DebugLog.i("Update: downloaded " + total + " bytes, opening the installer");
                    if (Build.VERSION.SDK_INT >= 21) installSession(app, f);
                    else {
                        f.setReadable(true, false);
                        app.startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(f), "application/vnd.android.package-archive")
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    }
                } catch (Exception e) {
                    DebugLog.i("Update: failed (" + e + ")");
                } finally {
                    busy = false;
                }
            }
        }, "usbnet-download").start();
    }

    @android.annotation.TargetApi(21)
    private static void installSession(final Context app, File f) throws Exception {
        PackageInstaller pi = app.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        p.setAppPackageName(app.getPackageName());
        // Android 12+: an app may update itself without a prompt once it installed the current version itself
        if (Build.VERSION.SDK_INT >= 31) p.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        int id = pi.createSession(p);
        PackageInstaller.Session s = pi.openSession(id);
        InputStream in = new FileInputStream(f);
        OutputStream o = s.openWrite("update.apk", 0, f.length());
        byte[] b = new byte[65536];
        int n;
        while ((n = in.read(b)) > 0) o.write(b, 0, n);
        s.fsync(o);
        o.close();
        in.close();
        BroadcastReceiver r = new BroadcastReceiver() {
            @Override
            public void onReceive(Context ctx, Intent i) {
                int st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, -999);
                if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
                    if (confirm != null) {
                        confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        DebugLog.i("Update: Android asks to confirm the install");
                        try {
                            app.startActivity(confirm);
                        } catch (Exception e) {
                            DebugLog.i("Update: could not show the install prompt (" + e.getMessage() + ")");
                        }
                        notifyConfirm(app, confirm); // from the background Android may not show it: a notification to tap
                    }
                    return;
                }
                try {
                    app.unregisterReceiver(this);
                } catch (Exception ignored) {
                }
                if (st == PackageInstaller.STATUS_SUCCESS) DebugLog.i("Update: installed");
                else DebugLog.i("Update: install did not finish (" + st + " " + i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) + ")");
            }
        };
        IntentFilter flt = new IntentFilter(ACTION_INSTALLED);
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(r, flt, Context.RECEIVER_NOT_EXPORTED);
        else app.registerReceiver(r, flt);
        int fl = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
        PendingIntent cb = PendingIntent.getBroadcast(app, id, new Intent(ACTION_INSTALLED).setPackage(app.getPackageName()), fl);
        s.commit(cb.getIntentSender());
        s.close();
    }

    public static void downloadNow(Context c, String base, String apk) {
        download(c, base, apk);
    }

    private static void notifyConfirm(Context app, Intent confirm) {
        try {
            android.app.NotificationManager nm = (android.app.NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
            android.app.Notification.Builder b;
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new android.app.NotificationChannel("update", "Updates", android.app.NotificationManager.IMPORTANCE_HIGH));
                b = new android.app.Notification.Builder(app, "update");
            } else b = new android.app.Notification.Builder(app);
            int fl = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            b.setContentTitle("YCC OpenMANET Tools update ready").setContentText("Tap to install")
                    .setSmallIcon(android.R.drawable.stat_sys_download_done).setAutoCancel(true)
                    .setContentIntent(PendingIntent.getActivity(app, 5, confirm, fl));
            nm.notify(12, b.build());
        } catch (Exception e) {
            DebugLog.i("Update: notification failed (" + e.getMessage() + ")");
        }
    }

    /** The old way (Android's download manager); kept for reference, not used. */
    static void downloadWithManager(final Context c, String base, String apk) {
        final String url = folder(base) + apk;
        final DownloadManager dm = (DownloadManager) c.getSystemService(Context.DOWNLOAD_SERVICE);
        DownloadManager.Request r = new DownloadManager.Request(Uri.parse(url));
        r.setTitle("YCC OpenMANET Tools update");
        r.setMimeType("application/vnd.android.package-archive");
        r.setDestinationInExternalFilesDir(c, Environment.DIRECTORY_DOWNLOADS, apk);
        if (Build.VERSION.SDK_INT >= 11) r.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
        final long id = dm.enqueue(r);
        DebugLog.i("Update: downloading " + url);
        final Context app = c.getApplicationContext();
        BroadcastReceiver done = new BroadcastReceiver() {
            @Override
            public void onReceive(Context ctx, Intent i) {
                if (i.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1) != id) return;
                try {
                    app.unregisterReceiver(this);
                } catch (Exception ignored) {
                }
                Uri u = dm.getUriForDownloadedFile(id);
                if (u == null) {
                    DebugLog.i("Update: download failed");
                    return;
                }
                DebugLog.i("Update: downloaded, opening the installer");
                Intent inst = new Intent(Intent.ACTION_VIEW).setDataAndType(u, "application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                try {
                    app.startActivity(inst);
                } catch (Exception e) {
                    DebugLog.i("Update: could not open the installer (" + e.getMessage() + "); open the download from the notification");
                }
            }
        };
        IntentFilter f = new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE);
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(done, f, Context.RECEIVER_EXPORTED);
        else app.registerReceiver(done, f);
    }
}
