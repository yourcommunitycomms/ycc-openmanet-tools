package org.communitycomms.usbnet;

import android.content.Context;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.Inet4Address;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Finds the OpenMANET node whose WiFi access point this phone is on. The usual clues do not work on a mesh:
 * every node runs an authoritative DHCP server on the same bridged network, so the address, the DHCP server and
 * the default gateway can all come from another node (seen: a phone on one node's WiFi got its address and gateway
 * 10.41.0.1 from the gateway's DHCP, across the mesh). The WiFi name says it ("localnet&lt;hostname&gt;"), but Android
 * hides it unless the app has location permission. So the reliable test needs no permission: find this phone's
 * MAC (from the connected node's host hints or ARP table, by the phone's WiFi address) and ask each node which
 * phones are associated with its access point. Every step goes to the debug log.
 */
final class AttachedNode {

    static final class Result {
        /** The attached node, logged in, when it is not the one already connected; else null. */
        Ubus ubus;
        String host, name;
        /** Proven: the phone's MAC is in that node's access point list, or the WiFi name/BSSID matches. */
        boolean known;
        /** The attached node's name even when we could not log in to it. */
        String onName;
        /** One line for the status: why we think so, or that we could not tell. */
        String note;
    }

    private AttachedNode() {
    }

    /** Runs off the main thread. cur is the node just logged in to (curName its hostname). */
    static Result find(Context c, Ubus cur, String curHost, String curName, String user, String pw) {
        Result r = new Result();
        String ip = phoneWifiIp(c);
        String ssid = NodeNet.wifiNodeName(c);
        String bssid = wifiBssid(c);
        DebugLog.i("Attached node: phone WiFi address " + ip + ", WiFi name " + (ssid != null ? "localnet" + ssid : "hidden (no location permission)")
                + ", BSSID " + (bssid != null ? bssid : "hidden") + ", DHCP server " + NodeNet.wifiDhcpServer(c));
        String mac = ip == null ? null : phoneMac(cur, ip);
        DebugLog.i("Attached node: phone MAC on " + curHost + " = " + (mac != null ? mac : "not found"));
        if (mac == null && bssid == null && ssid == null) {
            r.note = "couldn't tell which node's WiFi you're on";
            return r;
        }
        // 1. the node already connected
        Match m = check(cur, curHost, mac, bssid);
        if (m == Match.YES || (ssid != null && curName != null && ssid.equalsIgnoreCase(curName))) {
            DebugLog.i("Attached node: " + curHost + " (" + curName + ") is the node this phone is on");
            r.known = true;
            r.onName = curName;
            return r;
        }
        // 2. every other node openmanetd knows, logged in with the same user and password
        Map<String, String> nodes = nodeIps(curHost, user, pw);
        DebugLog.i("Attached node: other nodes to check " + nodes);
        for (Map.Entry<String, String> e : nodes.entrySet()) {
            String h = e.getKey(), nm = e.getValue();
            if (h.equals(curHost)) continue;
            boolean byName = ssid != null && nm != null && ssid.equalsIgnoreCase(nm);
            Ubus u = new Ubus(h, 5000);
            try {
                u.login(user, pw);
            } catch (Exception ex) {
                DebugLog.i("Attached node: " + h + " (" + nm + ") login: " + ex.getMessage());
                if (byName) {
                    r.known = true;
                    r.onName = nm;
                    r.note = "you're on " + nm + "'s WiFi, reached " + (curName != null ? curName : curHost) + " through the mesh (couldn't log in to " + nm + ")";
                    return r;
                }
                continue;
            }
            Match mm = byName ? Match.YES : check(u, h, mac, bssid);
            if (mm == Match.YES) {
                String real = nm;
                try {
                    real = u.call("system", "board", null).optString("hostname", nm);
                } catch (Exception ignored) {
                }
                DebugLog.i("Attached node: " + h + " (" + real + ") is the node this phone is on");
                r.ubus = u;
                r.host = h;
                r.name = real;
                r.onName = real;
                r.known = true;
                return r;
            }
            u.logout();
        }
        if (ssid != null) { // named but not found among the nodes
            r.known = true;
            r.onName = ssid;
            r.note = "you're on " + ssid + "'s WiFi, reached " + (curName != null ? curName : curHost) + " through the mesh";
            return r;
        }
        r.note = "couldn't tell which node's WiFi you're on";
        return r;
    }

    private enum Match {YES, NO, UNKNOWN}

    /** Is the phone (mac, or the BSSID it is on) on one of this node's access points? */
    private static Match check(Ubus u, String host, String mac, String bssid) {
        try {
            JSONArray devs = u.call("iwinfo", "devices", new JSONObject()).optJSONArray("devices");
            boolean any = false;
            for (int i = 0; devs != null && i < devs.length(); i++) {
                String d = devs.optString(i);
                JSONObject info = u.call("iwinfo", "info", new JSONObject().put("device", d));
                String mode = info.optString("mode", "");
                if (!mode.equalsIgnoreCase("Master") && !mode.toLowerCase(Locale.US).contains("access point")) continue;
                any = true;
                String b = info.optString("bssid", "");
                if (bssid != null && b.equalsIgnoreCase(bssid)) {
                    DebugLog.i("Attached node: " + host + " " + d + " BSSID matches");
                    return Match.YES;
                }
                if (mac == null) continue;
                JSONArray list = u.call("iwinfo", "assoclist", new JSONObject().put("device", d)).optJSONArray("results");
                StringBuilder seen = new StringBuilder();
                for (int k = 0; list != null && k < list.length(); k++) {
                    String am = list.optJSONObject(k) == null ? "" : list.optJSONObject(k).optString("mac", "");
                    seen.append(am).append(' ');
                    if (am.equalsIgnoreCase(mac)) {
                        DebugLog.i("Attached node: " + host + " " + d + " (" + info.optString("ssid") + ") has this phone associated");
                        return Match.YES;
                    }
                }
                DebugLog.i("Attached node: " + host + " " + d + " (" + info.optString("ssid") + ") associated: " + (seen.length() == 0 ? "none" : seen.toString().trim()));
            }
            if (!any) DebugLog.i("Attached node: " + host + " has no access point");
            return Match.NO;
        } catch (Exception e) {
            DebugLog.i("Attached node: " + host + " WiFi list: " + e.getMessage());
            return Match.UNKNOWN;
        }
    }

    /** The phone's MAC as the node sees it (Android uses a random MAC per WiFi), by its address. */
    private static String phoneMac(Ubus u, String ip) {
        try {
            JSONObject hints = u.call("luci-rpc", "getHostHints", new JSONObject());
            for (Iterator<String> it = hints.keys(); it.hasNext(); ) {
                String k = it.next();
                JSONObject h = hints.optJSONObject(k);
                JSONArray ips = h == null ? null : h.optJSONArray("ipaddrs");
                for (int i = 0; ips != null && i < ips.length(); i++) if (ip.equals(ips.optString(i))) return k;
            }
        } catch (Exception e) {
            DebugLog.i("Attached node: host hints: " + e.getMessage());
        }
        try {
            String arp = u.call("file", "read", new JSONObject().put("path", "/proc/net/arp")).optString("data", "");
            for (String line : arp.split("\n")) {
                String[] f = line.trim().split("\\s+");
                if (f.length >= 4 && f[0].equals(ip) && !f[3].equals("00:00:00:00:00:00")) return f[3];
            }
        } catch (Exception e) {
            DebugLog.i("Attached node: ARP table: " + e.getMessage());
        }
        return null;
    }

    /** address → hostname of the nodes openmanetd lists. */
    private static Map<String, String> nodeIps(String host, String user, String pw) {
        Map<String, String> out = new LinkedHashMap<>();
        try {
            OmApi api = new OmApi(host, 6000);
            api.login(user, pw);
            JSONArray ln = api.call(OmApi.NODES + "ListNodes", new JSONObject()).optJSONArray("nodes");
            List<String> noIp = new ArrayList<>();
            for (int i = 0; ln != null && i < ln.length(); i++) {
                JSONObject o = ln.optJSONObject(i);
                if (o == null) continue;
                String nm = MeshNodeList.clean(o.optString("hostname", ""));
                String ip = o.optString("ipaddr", "");
                if (ip.length() > 0) {
                    out.put(ip, nm);
                    App.seen(ip, nm);
                }
                else if (nm.length() > 0) noIp.add(nm);
            }
            for (String nm : noIp) {
                if (out.containsValue(nm)) continue;
                String ip = OmApi.mdnsLookup(nm, 1200);
                if (ip != null) {
                    out.put(ip, nm);
                    App.seen(ip, nm);
                }
            }
        } catch (Exception e) {
            DebugLog.i("Attached node: node list from " + host + ": " + e.getMessage());
        }
        return out;
    }

    /** This phone's IPv4 address on WiFi, or null. */
    static String phoneWifiIp(Context c) {
        if (Build.VERSION.SDK_INT < 21) return null;
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                if (nc == null || !nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue;
                LinkProperties lp = cm.getLinkProperties(n);
                if (lp == null) continue;
                for (LinkAddress la : lp.getLinkAddresses())
                    if (la.getAddress() instanceof Inet4Address) return la.getAddress().getHostAddress();
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** The access point's MAC, readable only with location permission; null when hidden. */
    @SuppressWarnings("deprecation")
    static String wifiBssid(Context c) {
        try {
            android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm == null || wm.getConnectionInfo() == null) return null;
            String b = wm.getConnectionInfo().getBSSID();
            if (b == null || b.equals("02:00:00:00:00:00") || b.equals("00:00:00:00:00:00")) return null;
            return b;
        } catch (Exception e) {
            return null;
        }
    }

    static boolean hasLocation(Context c) {
        return Build.VERSION.SDK_INT < 23 || c.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }
}
