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
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;

import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.URL;
import java.util.Collections;

/**
 * "Native test": can Android use the node as ordinary wired Ethernet, with no VPN? Switches the SR9900 to its
 * standard CDC-ECM configuration, lets go of it so Android's own USB Ethernet driver can take it, then watches for an
 * Ethernet network for 40 s and tries the node's web page through it. Everything goes to the log.
 */
@TargetApi(21)
public final class NativeTest {
    private NativeTest() {
    }

    public static void run(Context c, UsbManager um, UsbDevice d, String fallbackNode) {
        DebugLog.i("== Native test: switch the chip to standard USB Ethernet, let Android take it, look for Ethernet");
        if (Engine.get().running()) {
            UsbVpnService.stopIt();
            Engine.get().stop();
            ChipDriver.sleep(500);
        }
        String before = interfaces();
        DebugLog.i("Native: network interfaces before: " + before);
        if (!switchToEcm(um, d)) {
            DebugLog.i("Native: RESULT could not switch the chip; see above");
            return;
        }
        ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
        Network eth = null;
        long until = System.currentTimeMillis() + 40000;
        String lastIf = before;
        while (System.currentTimeMillis() < until && eth == null) {
            ChipDriver.sleep(2000);
            String now = interfaces();
            if (!now.equals(lastIf)) {
                DebugLog.i("Native: network interfaces now: " + now);
                lastIf = now;
            }
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) eth = n;
            }
        }
        if (eth == null) {
            DebugLog.i("Native: RESULT no Ethernet network appeared in 40 s" + (lastIf.equals(before) ? " and no new network interface" :
                    " (a new interface did appear: Android's driver took the chip but no Ethernet network came up)"));
            DebugLog.i("Native: the chip stays in standard mode until the node is unplugged; Start uses it again");
            return;
        }
        NetworkCapabilities nc = cm.getNetworkCapabilities(eth);
        LinkProperties lp = cm.getLinkProperties(eth);
        DebugLog.i("Native: Ethernet network found: " + (lp != null ? lp.getInterfaceName() : "?")
                + ", internet " + (nc != null && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
                + ", validated " + (nc != null && android.os.Build.VERSION.SDK_INT >= 23 && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)));
        String node = fallbackNode;
        if (lp != null) {
            DebugLog.i("Native: addresses " + lp.getLinkAddresses() + ", routes " + lp.getRoutes() + ", DNS " + lp.getDnsServers());
            for (android.net.RouteInfo r : lp.getRoutes())
                if (r.getGateway() instanceof Inet4Address && !r.getGateway().isAnyLocalAddress()) node = r.getGateway().getHostAddress();
            for (InetAddress dns : lp.getDnsServers()) if (dns instanceof Inet4Address && node == null) node = dns.getHostAddress();
        }
        if (node == null) node = "10.41.224.225";
        String bound = get(eth, "http://" + node + "/");
        String plain = get(null, "http://" + node + "/");
        DebugLog.i("Native: GET http://" + node + "/ through the Ethernet network: " + bound);
        DebugLog.i("Native: GET http://" + node + "/ the normal way (what apps do): " + plain);
        boolean ok = bound.startsWith("HTTP"), apps = plain.startsWith("HTTP");
        DebugLog.i("Native: RESULT Ethernet works natively: " + (ok ? "YES" : "NO") + "; ordinary apps reach the node without the VPN: " + (apps ? "YES" : "NO"));
    }

    private static boolean switchToEcm(UsbManager um, UsbDevice d) {
        for (int c = 0; c < d.getConfigurationCount(); c++) {
            UsbConfiguration cfg = d.getConfiguration(c);
            UsbInterface ctl = null, data = null;
            for (int i = 0; i < cfg.getInterfaceCount(); i++) {
                UsbInterface f = cfg.getInterface(i);
                if (f.getInterfaceClass() == 2 && f.getInterfaceSubclass() == 6) ctl = f;
                if (f.getInterfaceClass() == 10 && f.getEndpointCount() >= 2) data = f;
            }
            if (ctl == null || data == null) continue;
            UsbDeviceConnection conn = um.openDevice(d);
            if (conn == null) {
                DebugLog.i("Native: could not open the USB device");
                return false;
            }
            try {
                byte[] b = new byte[1];
                int r = conn.controlTransfer(0x80, 0x08, 0, 0, b, 1, 1000);
                int cur = r == 1 ? b[0] & 0xff : -1;
                DebugLog.i("Native: active configuration " + cur);
                if (cur == cfg.getId()) {
                    // already there; the app's Stop closed its connection, which hands the interfaces back to Android
                    DebugLog.i("Native: chip already in standard USB Ethernet mode; leaving it to Android");
                    return true;
                }
                DebugLog.i("Native: switch to configuration " + cfg.getId() + " -> " + conn.setConfiguration(cfg));
                r = conn.controlTransfer(0x80, 0x08, 0, 0, b, 1, 1000);
                cur = r == 1 ? b[0] & 0xff : -1;
                if (cur != cfg.getId()) {
                    DebugLog.i("Native: the device stayed in configuration " + cur);
                    return false;
                }
                DebugLog.i("Native: chip switched to standard USB Ethernet mode, released to Android");
                return true;
            } finally {
                conn.close();
            }
        }
        DebugLog.i("Native: this device has no standard USB Ethernet configuration");
        return false;
    }

    private static String interfaces() {
        StringBuilder s = new StringBuilder();
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (n.isLoopback()) continue;
                s.append(n.getName()).append(n.isUp() ? "" : "(down)");
                for (InetAddress a : Collections.list(n.getInetAddresses()))
                    if (a instanceof Inet4Address) s.append(' ').append(a.getHostAddress());
                s.append("; ");
            }
        } catch (Exception e) {
            s.append("(could not list: ").append(e.getMessage()).append(')');
        }
        return s.toString();
    }

    private static String get(Network n, String url) {
        HttpURLConnection h = null;
        try {
            h = (HttpURLConnection) (n != null ? n.openConnection(new URL(url)) : new URL(url).openConnection());
            h.setConnectTimeout(5000);
            h.setReadTimeout(5000);
            h.setInstanceFollowRedirects(false);
            return "HTTP " + h.getResponseCode();
        } catch (Exception e) {
            return "failed (" + e.getMessage() + ")";
        } finally {
            if (h != null) h.disconnect();
        }
    }
}
