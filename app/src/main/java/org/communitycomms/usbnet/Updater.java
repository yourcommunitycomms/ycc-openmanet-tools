// SPDX-License-Identifier: Apache-2.0
package org.communitycomms.usbnet;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Update check, like YCC's: the update folder holds version.txt (first line = version code, second = APK file name)
 * beside the APK. A newer code -> the app downloads the APK and opens Android's installer, as YCC does.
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
            String apk = lines[1].trim();
            // Line 2 must be the APK's file name (or a full URL to it). Anything else (a version name was published
            // there once, giving a 404) falls back to the usual name in the same folder.
            if (!apk.toLowerCase(java.util.Locale.US).endsWith(".apk")) {
                DebugLog.i("Update: version.txt line 2 \"" + apk + "\" is not an APK name; using YCC-USBEth.apk");
                apk = "YCC-USBEth.apk";
            }
            return new String[]{lines[0].trim(), apk};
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

    private static volatile boolean busy;

    /**
     * As YCC does it: downloads the APK inside the app, then opens Android's installer on it (the person taps Install;
     * Android may first ask to allow installs from this app). Nothing installs by itself, nothing checks in the background.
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
                    String url = apk.startsWith("http://") || apk.startsWith("https://") ? apk : folder(base) + apk;
                    DebugLog.i("Update: downloading " + url);
                    java.io.File dir = android.os.Build.VERSION.SDK_INT >= 24 ? UpdateProvider.dir(app) : app.getExternalFilesDir("update");
                    if (dir == null) dir = UpdateProvider.dir(app);
                    dir.mkdirs();
                    for (java.io.File old : dir.listFiles()) old.delete();
                    java.io.File f = new java.io.File(dir, "update-" + System.currentTimeMillis() / 1000 + ".apk");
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
                    InputStream in = h.getInputStream();
                    java.io.OutputStream o = new java.io.FileOutputStream(f);
                    byte[] b = new byte[16384];
                    int n;
                    long total = 0;
                    while ((n = in.read(b)) > 0) {
                        o.write(b, 0, n);
                        total += n;
                    }
                    o.close();
                    h.disconnect();
                    f.setReadable(true, false);
                    DebugLog.i("Update: downloaded " + total + " bytes, opening Android's installer");
                    Intent i = new Intent(Intent.ACTION_VIEW);
                    if (android.os.Build.VERSION.SDK_INT >= 24) {
                        i.setDataAndType(UpdateProvider.uri(f), "application/vnd.android.package-archive");
                        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    } else i.setDataAndType(Uri.fromFile(f), "application/vnd.android.package-archive");
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    app.startActivity(toSystemInstaller(app, i));
                } catch (Exception e) {
                    DebugLog.i("Update: failed (" + e + ")");
                } finally {
                    busy = false;
                }
            }
        }, "omt-update").start();
    }

    /**
     * Sends an install intent to Android's own package installer, not to whatever app claims APK files (some file
     * managers / zip viewers do, and then the update only opens the APK's contents). Falls back to the plain intent.
     */
    public static Intent toSystemInstaller(Context c, Intent i) {
        try {
            android.content.pm.PackageManager pm = c.getPackageManager();
            String best = null;
            for (android.content.pm.ResolveInfo r : pm.queryIntentActivities(i, 0)) {
                if (r.activityInfo == null || (r.activityInfo.applicationInfo.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) == 0) continue;
                String p = r.activityInfo.packageName;
                if (p.contains("packageinstaller")) {
                    best = p;
                    break;
                }
                if (best == null) best = p;
            }
            if (best != null) i.setPackage(best);
        } catch (RuntimeException ignored) {
        }
        return i;
    }}
