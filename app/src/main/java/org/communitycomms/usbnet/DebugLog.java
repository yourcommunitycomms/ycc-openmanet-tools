// SPDX-License-Identifier: Apache-2.0
package org.communitycomms.usbnet;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** The on-screen debug log, also written to a file that "Share log" sends. Every driver step goes here. */
public final class DebugLog {
    public interface Listener {
        void onLine(String line);
    }

    private static final int MAX = 2000;
    private static final List<String> lines = new ArrayList<String>();
    private static final List<Listener> listeners = new ArrayList<Listener>();
    private static File file;
    private static final SimpleDateFormat fmt = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);

    private DebugLog() {
    }

    public static synchronized void init(Context c) {
        if (file == null) {
            File dir = c.getExternalFilesDir(null);
            if (dir == null) dir = c.getFilesDir();
            file = new File(dir, "usbnet-log.txt");
            if (file.length() > 2_000_000) file.delete();
        }
    }

    public static File file() {
        return file;
    }

    public static void i(String msg) {
        String line;
        synchronized (DebugLog.class) {
            line = fmt.format(new Date()) + " " + msg;
            lines.add(line);
            if (lines.size() > MAX) lines.remove(0);
            if (file != null) {
                try {
                    FileOutputStream o = new FileOutputStream(file, true);
                    o.write((line + "\n").getBytes("UTF-8"));
                    o.close();
                } catch (Exception ignored) {
                }
            }
        }
        android.util.Log.i("YccUsbNet", msg);
        List<Listener> ls;
        synchronized (DebugLog.class) {
            ls = new ArrayList<Listener>(listeners);
        }
        for (Listener l : ls) l.onLine(line);
    }

    public static synchronized List<String> all() {
        return new ArrayList<String>(lines);
    }

    public static synchronized void add(Listener l) {
        listeners.add(l);
    }

    public static synchronized void remove(Listener l) {
        listeners.remove(l);
    }

    public static String hex(byte[] b, int off, int len) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < len && off + i < b.length; i++) {
            if (i > 0) s.append(' ');
            s.append(String.format(Locale.US, "%02x", b[off + i] & 0xff));
        }
        return s.toString();
    }
}
