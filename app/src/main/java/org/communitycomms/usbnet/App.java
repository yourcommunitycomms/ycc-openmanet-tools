// SPDX-License-Identifier: Apache-2.0
package org.communitycomms.usbnet;

import android.content.Context;
import android.content.SharedPreferences;

/** Shared bits: the app context, settings, and the logged-in node session (one node at a time). */
public final class App {
    private App() {
    }

    public static volatile Context ctx;

    // settings (prefs "usbnet")
    static final String P_VPN_MODE = "vpnMode", P_AUTO_ATTACH = "autoAttach", P_BOOT = "bootSwitch";
    static final String P_HOST = "nodeHost", P_USER = "nodeUser", P_PASS = "nodePass", P_REMEMBER = "rememberPass";

    static void init(Context c) {
        if (ctx == null) ctx = c.getApplicationContext();
        DebugLog.init(c);
        NodeNet.init(c);
    }

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("usbnet", Context.MODE_PRIVATE);
    }

    /** The logged-in node (null until My node > Log in). */
    static volatile Ubus ubus;
    static volatile String nodeHost, nodeUser, nodePass, nodeName, nodeVia;
    /** After a WiFi login: which node's WiFi the phone is on, as a status note ("" = the connected node), or null (not checked). */
    static volatile String nodeOn;
    /** Nodes seen this app session (address → name, or ""), for the node picker. */
    static final java.util.LinkedHashMap<String, String> seenNodes = new java.util.LinkedHashMap<String, String>();

    /** Node picker: address → reachable now (true), no answer (false); missing = not checked. */
    static final java.util.Map<String, Boolean> reach = java.util.Collections.synchronizedMap(new java.util.HashMap<String, Boolean>());

    private static volatile boolean seenLoaded, seenDirty;

    /** Once per app start: the node picker's list from last time, plus Change the mesh's saved nodes (names + addresses). */
    static void loadSeen(android.content.Context c) {
        if (seenLoaded) return;
        seenLoaded = true;
        try {
            org.json.JSONObject o = new org.json.JSONObject(prefs(c).getString("seenNodes", "{}"));
            for (java.util.Iterator<String> it = o.keys(); it.hasNext(); ) {
                String k = it.next();
                seen(k, o.optString(k, ""));
            }
        } catch (Exception ignored) {
        }
        try {
            org.json.JSONArray a = new org.json.JSONArray(c.getSharedPreferences("meshctl", android.content.Context.MODE_PRIVATE).getString("nodes", "[]"));
            for (int i = 0; i < a.length(); i++) {
                org.json.JSONObject n = a.optJSONObject(i);
                if (n != null && n.optString("ip", "").length() > 0) seen(n.optString("ip"), n.optString("name", ""));
            }
        } catch (Exception ignored) {
        }
        seenDirty = false;
    }

    static void saveSeen(android.content.Context c) {
        if (!seenDirty) return;
        seenDirty = false;
        synchronized (seenNodes) {
            prefs(c).edit().putString("seenNodes", new org.json.JSONObject(seenNodes).toString()).apply();
        }
    }
    static void seen(String host, String name) {
        if (host == null || host.length() == 0) return;
        synchronized (seenNodes) {
            String old = seenNodes.get(host);
            if (name != null && name.length() > 0 && !name.equals(old)) {
                seenNodes.put(host, name);
                seenDirty = true;
            } else if (old == null) {
                seenNodes.put(host, "");
                seenDirty = true;
            }
        }
    }

    // A login typed on another page (Change the mesh): memory only, reused everywhere until the app closes.
    private static volatile String sharedUser, sharedPass;

    static void setSharedLogin(String u, String p) {
        sharedUser = u;
        sharedPass = p;
    }

    /** The node login saved by My node ("Remember the password"), or null. */
    static String[] savedLogin(Context c) {
        SharedPreferences p = prefs(c);
        String pw = p.getString(P_PASS, "");
        if (pw.length() == 0) return null;
        String u = p.getString(P_USER, "root");
        return new String[]{u.length() == 0 ? "root" : u, pw};
    }

    /** The one login for the whole app: My node's current one, else one typed elsewhere, else the saved one. */
    static String[] sharedLogin(Context c) {
        if (nodePass != null) return new String[]{nodeUser == null || nodeUser.length() == 0 ? "root" : nodeUser, nodePass};
        if (sharedPass != null) return new String[]{sharedUser == null || sharedUser.length() == 0 ? "root" : sharedUser, sharedPass};
        return savedLogin(c);
    }
}
