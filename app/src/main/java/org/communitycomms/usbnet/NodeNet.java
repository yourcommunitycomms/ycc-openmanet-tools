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

    /**
     * A private address goes over the WiFi / wired network whose subnet holds it (an OpenMANET WiFi without internet is
     * not the default network while mobile data is up), else over the wired network, else the ordinary route (VPN).
     */
    public static HttpURLConnection open(Context c, URL u) throws IOException {
        if (Build.VERSION.SDK_INT >= 21 && c != null && privateV4(u.getHost())) {
            Network n = networkFor(c, u.getHost());
            if (n == null) n = ethernet(c);
            if (n != null) return (HttpURLConnection) n.openConnection(u);
        }
        lastRoute = "default route";
        return (HttpURLConnection) u.openConnection();
    }

    /** The WiFi or wired network whose own subnet holds this address (sets lastRoute), or null. */
    @TargetApi(21)
    static Network networkFor(Context c, String host) {
        if (Build.VERSION.SDK_INT < 21) return null;
        int ip;
        try {
            ip = NetStack.parseIp(host);
        } catch (Exception e) {
            return null;
        }
        ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
        try {
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                if (nc == null) continue;
                boolean eth = nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET), wifi = nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
                if (!eth && !wifi) continue;
                LinkProperties lp = cm.getLinkProperties(n);
                if (lp == null) continue;
                for (LinkAddress la : lp.getLinkAddresses()) {
                    if (!(la.getAddress() instanceof Inet4Address)) continue;
                    int pre = la.getPrefixLength(), m = pre == 0 ? 0 : -1 << (32 - pre);
                    if ((NetStack.parseIp(la.getAddress().getHostAddress()) & m) == (ip & m)) {
                        lastRoute = (eth ? "USB Ethernet " : "WiFi ") + lp.getInterfaceName();
                        return n;
                    }
                }
            }
        } catch (RuntimeException ignored) {
        }
        return null;
    }

    /**
     * The network the mesh is on: the one holding the connected node's address (My node), else the USB cable's, else
     * null (the ordinary route, e.g. VPN mode).
     */
    static Network meshNetwork(Context c) {
        if (Build.VERSION.SDK_INT < 21) return null;
        String h = App.nodeHost;
        Network n = h != null ? networkFor(c, h) : null;
        return n != null ? n : ethernet(c);
    }

    /** Like probe, but a mesh address outside the phone's own subnets goes over the mesh network (not mobile data). */
    static boolean reach(Context c, String host, int port, int ms) {
        java.net.Socket s = null;
        try {
            Network n = Build.VERSION.SDK_INT >= 21 ? networkFor(c, host) : null;
            if (n == null && Build.VERSION.SDK_INT >= 21 && privateV4(host)) n = meshNetwork(c);
            s = n != null && Build.VERSION.SDK_INT >= 21 ? n.getSocketFactory().createSocket() : new java.net.Socket();
            s.connect(new java.net.InetSocketAddress(host, port), ms);
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            try {
                if (s != null) s.close();
            } catch (Exception ignored) {
            }
        }
    }

    /** "Ping" without ICMP (apps can't send it): the first of web / SSH / HTTPS that answers, or 0 for none. Not DNS: some networks (and the emulator) answer TCP 53 for any address. */
    static int answers(Context c, String host) {
        for (int port : new int[]{80, 22, 443, 8080}) if (reach(c, host, port, 1500)) return port;
        return 0;
    }

    /** Does host:port accept a connection (over the network that holds it)? */
    static boolean probe(Context c, String host, int port, int ms) {
        java.net.Socket s = null;
        try {
            Network n = Build.VERSION.SDK_INT >= 21 ? networkFor(c, host) : null;
            s = n != null && Build.VERSION.SDK_INT >= 21 ? n.getSocketFactory().createSocket() : new java.net.Socket();
            s.connect(new java.net.InetSocketAddress(host, port), ms);
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            try {
                if (s != null) s.close();
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * Finds the OpenMANET node this phone is connected to: the gateway of the USB cable, then of each WiFi, then the
     * VPN lease, then openmanet.local. The first that answers on openmanetd's port 8080 (else the web port 80) wins.
     * Returns {address, how it was found} or null. Call off the UI thread.
     */
    public static String[] detect(Context c) {
        return detect(c, false);
    }

    /** The OpenMANET node whose WiFi the phone is on, from the WiFi name "localnet&lt;hostname&gt;", or null (unknown or hidden). */
    @SuppressWarnings("deprecation")
    static String wifiNodeName(Context c) {
        try {
            android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm == null || wm.getConnectionInfo() == null) return null;
            String s = wm.getConnectionInfo().getSSID();
            if (s == null) return null;
            s = s.replace("\"", "");
            if (s.regionMatches(true, 0, "localnet", 0, 8) && s.length() > 8) return s.substring(8);
        } catch (RuntimeException ignored) {
        }
        return null;
    }

    /** The raw WiFi name, or null (not on WiFi, or hidden by Android without location permission). */
    @SuppressWarnings("deprecation")
    static String wifiSsid(Context c) {
        try {
            android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm == null || wm.getConnectionInfo() == null) return null;
            String s = wm.getConnectionInfo().getSSID();
            if (s == null) return null;
            s = s.replace("\"", "");
            return s.length() == 0 || s.equals("<unknown ssid>") ? null : s;
        } catch (RuntimeException ignored) {
        }
        return null;
    }

    /** {kind, iface, ipv4/prefix, gateway} for WiFi and wired networks the phone is on now. */
    static java.util.List<String[]> links(Context c) {
        java.util.List<String[]> out = new java.util.ArrayList<String[]>();
        if (Build.VERSION.SDK_INT < 21) return out;
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                if (nc == null) continue;
                String kind = nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ? "wifi" : nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ? "eth"
                        : nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ? "vpn" : nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ? "cell" : null;
                if (kind == null) continue;
                LinkProperties lp = cm.getLinkProperties(n);
                String[] r = {kind, lp == null ? "" : String.valueOf(lp.getInterfaceName()), "", ""};
                if (lp != null) {
                    for (LinkAddress la : lp.getLinkAddresses())
                        if (la.getAddress() instanceof Inet4Address) r[2] = la.getAddress().getHostAddress();
                    for (RouteInfo ri : lp.getRoutes())
                        if (ri.getGateway() instanceof Inet4Address && !ri.getGateway().isAnyLocalAddress()) {
                            r[3] = ri.getGateway().getHostAddress();
                            break;
                        }
                }
                out.add(r);
            }
        } catch (RuntimeException ignored) {
        }
        return out;
    }
    /** The DHCP server that gave the phone its WiFi address (the node it is on), as text, or null. */
    @SuppressWarnings("deprecation")
    static String wifiDhcpServer(Context c) {
        try {
            android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm == null || wm.getDhcpInfo() == null) return null;
            int a = wm.getDhcpInfo().serverAddress;
            if (a == 0) return null;
            String ip = (a & 0xff) + "." + (a >> 8 & 0xff) + "." + (a >> 16 & 0xff) + "." + (a >>> 24);
            return privateV4(ip) ? ip : null;
        } catch (RuntimeException ignored) {
        }
        return null;
    }

    /** Every address the last detect() looked at: {address, how}. */
    static volatile java.util.List<String[]> lastCands = new java.util.ArrayList<String[]>();

    /** strict: only a node with openmanetd (port 8080) or openmanet.local counts, and nothing is logged (the background scan). */
    public static String[] detect(Context c, boolean strict) {
        java.util.List<String[]> cand = new java.util.ArrayList<String[]>();
        // WiFi: the node the phone is ON comes first. Its own name from the WiFi name (OpenMANET APs are
        // "localnet<hostname>", readable only on older Androids), then the node that gave the phone its address (DHCP
        // server). The WiFi route's gateway can be another node (the gateway's DHCP may answer over the mesh), which
        // would connect to a node the phone is not on.
        String ap = wifiNodeName(c);
        if (ap != null) {
            String m = OmApi.mdnsLookup(ap, 1500);
            if (m != null) cand.add(new String[]{m, ap + "'s WiFi"});
        }
        String srv = wifiDhcpServer(c);
        if (srv != null) cand.add(new String[]{srv, "WiFi (DHCP server)"});
        if (Build.VERSION.SDK_INT >= 21) {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            for (int pass = 0; pass < 2; pass++)
                try {
                    for (Network n : cm.getAllNetworks()) {
                        NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                        if (nc == null || !nc.hasTransport(pass == 0 ? NetworkCapabilities.TRANSPORT_ETHERNET : NetworkCapabilities.TRANSPORT_WIFI)) continue;
                        LinkProperties lp = cm.getLinkProperties(n);
                        if (lp == null) continue;
                        for (RouteInfo ri : lp.getRoutes())
                            if (ri.getGateway() instanceof Inet4Address && !ri.getGateway().isAnyLocalAddress()) {
                                cand.add(new String[]{ri.getGateway().getHostAddress(), (pass == 0 ? "USB Ethernet " : "WiFi ") + lp.getInterfaceName()});
                                break;
                            }
                    }
                } catch (RuntimeException ignored) {
                }
        }
        NetStack s = Engine.get().stack();
        NetStack.Lease l = s == null ? null : s.lease();
        if (l != null) cand.add(new String[]{NetStack.ipStr(l.router != 0 ? l.router : l.server), "VPN link"});
        lastCands = new java.util.ArrayList<String[]>(cand);
        for (int port : strict ? new int[]{OmApi.PORT} : new int[]{OmApi.PORT, 80})
            for (String[] x : cand) {
                if (privateV4(x[0]) && probe(c, x[0], port, 1500)) {
                    if (!strict) DebugLog.i("Node: found " + x[0] + " (" + x[1] + ", port " + port + ")");
                    return new String[]{x[0], x[1] + (port == OmApi.PORT ? (strict ? "" : ", openmanetd") : ", web page only")};
                }
            }
        String m = OmApi.mdnsLookup("openmanet", 2000);
        if (m != null) return new String[]{m, "openmanet.local"};
        if (!strict) DebugLog.i("Node: none found (tried " + cand.size() + " gateway(s) and openmanet.local)");
        return null;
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
