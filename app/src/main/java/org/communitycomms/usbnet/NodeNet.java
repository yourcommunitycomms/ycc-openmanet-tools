// SPDX-License-Identifier: Apache-2.0
package org.communitycomms.usbnet;

import android.annotation.TargetApi;
import android.content.Context;
import android.hardware.usb.UsbConfiguration;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.RouteInfo;
import android.os.Build;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.URL;

/**
 * Native-first networking to the node. The SR9900 is switched to its standard USB Ethernet configuration and handed to
 * Android, which brings up a wired Ethernet network (DHCP from the node). That network has no validated internet, so
 * Android never makes it the default: this app binds its own connections to it, and keeps a request on it so Android
 * holds it up. The node's gateway / DNS are never used for anything else ("mesh has no internet").
 */
public final class NodeNet {
    private NodeNet() {
    }

    private static volatile Network held;
    private static boolean requested;

    /** Files our request for "an Ethernet network, internet not needed" (once per process). */
    @TargetApi(21)
    public static synchronized void init(Context c) {
        if (requested || Build.VERSION.SDK_INT < 21) return;
        requested = true;
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getApplicationContext().getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkRequest req = new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build();
            cm.requestNetwork(req, new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network n) {
                    held = n;
                    DebugLog.i("Ethernet: Android's wired network is up (the node over USB)");
                }

                @Override
                public void onLost(Network n) {
                    if (n.equals(held)) {
                        held = null;
                        DebugLog.i("Ethernet: wired network gone");
                    }
                }
            });
        } catch (RuntimeException e) {
            DebugLog.i("Ethernet: cannot request the wired network (" + e.getMessage() + ")");
        }
    }

    /** Android's wired Ethernet network, or null. */
    @TargetApi(21)
    public static Network ethernet(Context c) {
        if (Build.VERSION.SDK_INT < 21) return null;
        if (held != null) return held;
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return n;
            }
        } catch (RuntimeException ignored) {
        }
        return null;
    }

    /** {interface, our address, node (gateway) address} of the wired network, or null. */
    @TargetApi(21)
    public static String[] ethInfo(Context c) {
        Network n = ethernet(c);
        if (n == null) return null;
        ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
        LinkProperties lp = cm.getLinkProperties(n);
        String[] r = {"?", "", ""};
        if (lp == null) return r;
        r[0] = lp.getInterfaceName();
        for (LinkAddress la : lp.getLinkAddresses())
            if (la.getAddress() instanceof Inet4Address) r[1] = la.getAddress().getHostAddress() + "/" + la.getPrefixLength();
        for (RouteInfo ri : lp.getRoutes())
            if (ri.getGateway() instanceof Inet4Address && !ri.getGateway().isAnyLocalAddress()) {
                r[2] = ri.getGateway().getHostAddress();
                break;
            }
        if (r[2].length() == 0) for (InetAddress d : lp.getDnsServers()) if (d instanceof Inet4Address) r[2] = d.getHostAddress();
        return r;
    }

    /** The node this phone is plugged into: wired gateway, else the app's own (VPN mode) DHCP lease, else null. */
    public static String nodeAddress(Context c) {
        if (Build.VERSION.SDK_INT >= 21) {
            String[] e = ethInfo(c);
            if (e != null && e[2].length() > 0) return e[2];
        }
        NetStack s = Engine.get().stack();
        NetStack.Lease l = s == null ? null : s.lease();
        if (l != null) return NetStack.ipStr(l.router != 0 ? l.router : l.server);
        return null;
    }

    static boolean privateV4(String host) {
        String[] p = host.split("\\.");
        if (p.length != 4) return false;
        try {
            int a = Integer.parseInt(p[0]), b = Integer.parseInt(p[1]);
            return a == 10 || a == 192 && b == 168 || a == 172 && b >= 16 && b <= 31 || a == 169 && b == 254;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    public static volatile String lastRoute = "";

    /** A private address goes over the wired network when there is one; otherwise the ordinary route (WiFi, VPN). */
    public static HttpURLConnection open(Context c, URL u) throws IOException {
        if (Build.VERSION.SDK_INT >= 21 && c != null && privateV4(u.getHost())) {
            Network n = ethernet(c);
            if (n != null) {
                lastRoute = "USB Ethernet";
                return (HttpURLConnection) n.openConnection(u);
            }
        }
        lastRoute = "default route";
        return (HttpURLConnection) u.openConnection();
    }

    /**
     * Switches the chip to its standard USB Ethernet configuration (only if it is not there already) and lets go of it,
     * so Android's own driver takes it. Never sends a vendor command. Returns "switched", "already" or a reason.
     */
    @TargetApi(21)
    public static String toEthernet(UsbManager um, UsbDevice d) {
        if (d == null) return "no HT-HD01 on the USB port";
        if (!um.hasPermission(d)) return "no USB permission yet";
        if (Engine.get().running()) return "the app's own link (VPN mode) is using the chip";
        for (int i = 0; i < d.getConfigurationCount(); i++) {
            UsbConfiguration cfg = d.getConfiguration(i);
            boolean ctl = false, data = false;
            for (int j = 0; j < cfg.getInterfaceCount(); j++) {
                UsbInterface f = cfg.getInterface(j);
                if (f.getInterfaceClass() == 2 && f.getInterfaceSubclass() == 6) ctl = true;
                if (f.getInterfaceClass() == 10) data = true;
            }
            if (!ctl || !data) continue;
            UsbDeviceConnection conn = um.openDevice(d);
            if (conn == null) return "could not open the USB device";
            try {
                byte[] b = new byte[1];
                int r = conn.controlTransfer(0x80, 0x08, 0, 0, b, 1, 1000);
                if (r == 1 && (b[0] & 0xff) == cfg.getId()) return "already";
                boolean ok = conn.setConfiguration(cfg);
                r = conn.controlTransfer(0x80, 0x08, 0, 0, b, 1, 1000);
                if (r == 1 && (b[0] & 0xff) == cfg.getId()) return "switched";
                return ok ? "the chip stayed in configuration " + (r == 1 ? b[0] & 0xff : -1) : "Android refused the switch";
            } finally {
                conn.close();
            }
        }
        return "this USB device has no standard Ethernet configuration";
    }

    /** toEthernet, then waits up to 25 s for Android's wired network. Returns a sentence. Call off the UI thread. */
    public static String goNative(Context c, UsbManager um, UsbDevice d) {
        if (Build.VERSION.SDK_INT < 21) return "Needs Android 5 or newer.";
        String r = toEthernet(um, d);
        DebugLog.i("Ethernet: switch -> " + r);
        if (!"switched".equals(r) && !"already".equals(r)) return "Could not switch: " + r + ".";
        for (int i = 0; i < 25; i++) {
            String[] e = ethInfo(c);
            if (e != null && e[1].length() > 0) return "Connected: " + e[0] + " " + e[1] + (e[2].length() > 0 ? ", node " + e[2] : "") + ".";
            ChipDriver.sleep(1000);
        }
        return "The chip is in standard USB Ethernet mode, but Android brought up no wired network in 25 s (this phone may lack "
                + "the driver, or the node is still starting). Try again in a minute, or use the VPN option.";
    }
}
