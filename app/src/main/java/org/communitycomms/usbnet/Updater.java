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
 * beside the APK. A newer code -> the browser downloads the APK and Android's installer asks.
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

    /**
     * Opens the new APK's address in the browser, which downloads it; tapping the download opens Android's installer.
     * The app itself never installs anything (no install permission), like any other sideloaded update.
     */
    public static void download(Context c, String base, String apk) {
        String url = folder(base) + apk;
        DebugLog.i("Update: opening " + url + " in the browser (tap the download when it finishes)");
        try {
            c.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) {
            DebugLog.i("Update: no browser to open it (" + e.getMessage() + ")");
        }
    }
}