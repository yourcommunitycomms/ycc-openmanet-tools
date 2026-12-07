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
}
