// SPDX-License-Identifier: Apache-2.0
package org.communitycomms.usbnet;

import android.os.Build;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.List;

/**
 * "Upload log": POSTs the debug log to a YCC files server (POST /usbeth/log, its upload-only login). The server is the
 * one in the update address (same scheme, host and port). The login can only add logs; it cannot read anything.
 */
public final class LogUpload {
    private LogUpload() {
    }

    /** http://host:port/usbeth/log from the update folder address, or null. */
    public static String endpoint(String updateUrl) {
        try {
            URL u = new URL(updateUrl.trim());
            return u.getProtocol() + "://" + u.getHost() + (u.getPort() > 0 ? ":" + u.getPort() : "") + "/usbeth/log";
        } catch (Exception e) {
            return null;
        }
    }

    /** Sends the log; returns a line for the log saying what happened. Run off the UI thread. */
    public static String send(String updateUrl, String user, String pass) {
        String ep = endpoint(updateUrl);
        if (ep == null) return "Upload: set the update address first (the server the log goes to)";
        if (user == null || user.length() == 0) return "Upload: no upload user name set (long-press Upload log)";
        HttpURLConnection h = null;
        try {
            StringBuilder b = new StringBuilder();
            b.append("YCC OpenMANET Tools 0.1.").append(BuildConfig.VERSION_CODE).append(" on ").append(Build.MANUFACTURER).append(' ')
                    .append(Build.MODEL).append(", Android ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
            List<String> lines = DebugLog.all();
            for (String l : lines) b.append(l).append('\n');
            byte[] body = b.toString().getBytes("UTF-8");
            if (body.length > 2000000) body = java.util.Arrays.copyOfRange(body, body.length - 2000000, body.length);
            String model = (Build.MANUFACTURER + "-" + Build.MODEL).replaceAll("[^A-Za-z0-9._-]+", "_");
            h = (HttpURLConnection) new URL(ep + "?model=" + URLEncoder.encode(model, "UTF-8")).openConnection();
            h.setConnectTimeout(8000);
            h.setReadTimeout(15000);
            h.setDoOutput(true);
            h.setRequestMethod("POST");
            h.setFixedLengthStreamingMode(body.length);
            h.setRequestProperty("Content-Type", "text/plain; charset=utf-8");
            String auth = Base64.encodeToString((user + ":" + (pass == null ? "" : pass)).getBytes("UTF-8"), Base64.NO_WRAP);
            h.setRequestProperty("Authorization", "Basic " + auth);
            OutputStream o = h.getOutputStream();
            o.write(body);
            o.close();
            int code = h.getResponseCode();
            if (code == 201) {
                InputStream in = h.getInputStream();
                ByteArrayOutputStream r = new ByteArrayOutputStream();
                byte[] buf = new byte[512];
                int n;
                while ((n = in.read(buf)) > 0 && r.size() < 2048) r.write(buf, 0, n);
                return "Upload: done, " + lines.size() + " lines. " + r.toString("UTF-8").trim();
            }
            if (code == 401) return "Upload: the server refused the upload user name / password (long-press Upload log to change them)";
            return "Upload: the server answered " + code + " (" + ep + ")";
        } catch (Exception e) {
            return "Upload: could not reach " + ep + " (" + e.getMessage() + ")";
        } finally {
            if (h != null) h.disconnect();
        }
    }
}
