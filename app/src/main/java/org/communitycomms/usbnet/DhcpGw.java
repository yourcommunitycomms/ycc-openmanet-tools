// SPDX-License-Identifier: Apache-2.0
package org.communitycomms.usbnet;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * "Don't give out a gateway (DHCP router option)": the node's DHCP (dnsmasq) stops telling phones to use the node as
 * their router, by sending DHCP option 3 empty (uci dhcp.&lt;section&gt;.dhcp_option "3"). Optionally DNS too (option 6
 * empty). DHCP itself keeps running: phones still get a 10.41.x address and reach the mesh directly, and keep their
 * own internet (mobile data or WiFi). Used by My node (the connected node) and Change the mesh (every node).
 * Before each change the node's options are saved on this phone (key dhcpUndo_&lt;address&gt;) so Undo puts back exactly
 * what was there.
 */
final class DhcpGw {
    private DhcpGw() {
    }

    static final String LABEL = "Don't give out a gateway (DHCP router option)";
    static final String HELP = "The node's DHCP stops telling phones to use it as their router (option 3). Phones keep their own internet "
            + "(mobile data or Wi-Fi) and still reach the mesh 10.41.x range directly. Use this when the mesh has no internet. "
            + "DHCP itself stays on. Devices pick it up when they renew their address (or rejoin).";

    /** A node's LAN DHCP as read. */
    static final class State {
        String section; // "ahwlan" or "lan", null = none
        JSONArray opts = new JSONArray();
        boolean ignore; // this node hands out no addresses at all

        boolean gwOff() {
            return has(opts, "3");
        }

        boolean dnsOff() {
            return has(opts, "6");
        }

        /** The router address from a "3,&lt;ip&gt;" option (a custom gateway), or null. */
        String customGw() {
            return value(opts, "3");
        }

        String customDns() {
            return value(opts, "6");
        }

        String text() {
            if (section == null) return "no LAN DHCP on this node";
            if (ignore) return "hands out no addresses (another node does)";
            if (customGw() != null) return "custom gateway " + customGw() + " given out" + (customDns() != null ? ", DNS " + customDns() : "");
            return (gwOff() ? "gateway NOT given out" : "gateway given out (normal)") + (dnsOff() ? ", DNS not given out" : "");
        }
    }

    static final String CUSTOM_LABEL = "Use a custom gateway";

    /** The address in "num,addr" (first one), or null. */
    private static String value(JSONArray o, String num) {
        for (int i = 0; o != null && i < o.length(); i++) {
            String v = o.optString(i).trim();
            if (v.startsWith(num + ",") && v.length() > num.length() + 1) {
                String r = v.substring(num.length() + 1).split(",")[0].trim();
                if (r.length() > 0) return r;
            }
        }
        return null;
    }

    /** Options with router (and, if dns, DNS) set to ip: any earlier option 3 (empty or not) is replaced. */
    static List<String> wantedCustom(JSONArray before, String ip, boolean dns) {
        List<String> keep = new ArrayList<String>();
        for (int i = 0; i < before.length(); i++) {
            String v = before.optString(i).trim();
            if (v.equals("3") || v.startsWith("3,")) continue;
            if (dns && (v.equals("6") || v.startsWith("6,"))) continue;
            keep.add(before.optString(i));
        }
        keep.add("3," + ip);
        if (dns) keep.add("6," + ip);
        return keep;
    }

    static String netUndoKey(String host) {
        return "gwNetUndo_" + host;
    }

    /**
     * Custom gateway: DHCP gives out ip as the router (option 3) and, if dns, as DNS (option 6). If the node itself
     * has a gateway / DNS set on its mesh interface (ahwlan, not its own address) those move to ip too. Both are
     * saved first for Undo. Returns a line on what changed.
     */
    static String applyCustom(SharedPreferences p, Ubus u, String host, String ip, boolean dns) throws Exception {
        State s = read(u);
        if (s.section == null) throw new Exception("no LAN DHCP section on this node");
        backup(p, host, s);
        write(u, s.section, wantedCustom(s.opts, ip, dns));
        State after = read(u);
        if (!ip.equals(after.customGw())) throw new Exception("the node did not keep the change (" + after.opts + ")");
        String res = "DHCP gives out " + ip + " as the gateway" + (dns ? " and DNS" : "") + ".";
        JSONObject net = u.call("uci", "get", new JSONObject().put("config", "network")).optJSONObject("values");
        JSONObject ah = net == null ? null : net.optJSONObject("ahwlan");
        if (ah != null) {
            String own = ah.optString("ipaddr", "");
            String gw = ah.optString("gateway", ""), dn = ah.optString("dns", "");
            JSONObject set = new JSONObject();
            if (gw.length() > 0 && !gw.equals(own) && !gw.equals(ip)) set.put("gateway", ip);
            if (dns && dn.length() > 0 && !dn.equals(own) && !dn.equals(ip)) set.put("dns", ip);
            if (set.length() > 0) {
                if (!p.contains(netUndoKey(host)))
                    p.edit().putString(netUndoKey(host), new JSONObject().put("gateway", gw).put("dns", dn).toString()).commit();
                u.call("uci", "set", new JSONObject().put("config", "network").put("section", "ahwlan").put("values", set));
                u.call("uci", "commit", new JSONObject().put("config", "network"));
                try {
                    u.call("network", "reload", new JSONObject());
                } catch (Ubus.UbusException e) {
                    if (!e.noAnswer()) throw e; // the link blinks as it reloads
                }
                res += " The node's own " + (set.has("gateway") ? "gateway" : "") + (set.length() > 1 ? " and " : "")
                        + (set.has("dns") ? "DNS" : "") + " moved to " + ip + " too.";
            }
        }
        DebugLog.i("Node " + host + ": custom gateway " + ip + ", DHCP options " + s.opts + " -> " + after.opts + " (undo saved)");
        return res;
    }

    /** True when the options hold that number sent empty ("3" or "3,"). */
    private static boolean has(JSONArray o, String num) {
        for (int i = 0; o != null && i < o.length(); i++) {
            String v = o.optString(i).trim();
            if (v.equals(num) || v.equals(num + ",")) return true;
        }
        return false;
    }

    static State read(Ubus u) throws Exception {
        State s = new State();
        JSONObject all = u.call("uci", "get", new JSONObject().put("config", "dhcp")).optJSONObject("values");
        s.section = all != null && all.optJSONObject("ahwlan") != null ? "ahwlan" : all != null && all.optJSONObject("lan") != null ? "lan" : null;
        if (s.section == null) return s;
        JSONObject sec = all.optJSONObject(s.section);
        JSONArray o = sec.optJSONArray("dhcp_option");
        if (o == null && sec.optString("dhcp_option", "").length() > 0) o = new JSONArray().put(sec.optString("dhcp_option"));
        s.opts = o == null ? new JSONArray() : o;
        s.ignore = "1".equals(sec.optString("ignore", "0"));
        return s;
    }

    /**
     * The options with the router (and, if asked, DNS) option set as wanted. Only options 3 and 6 are touched, and
     * only the "sent empty" form: an option that gives a real address (e.g. "6,10.41.0.1") is kept unless DNS is turned off.
     */
    static List<String> wanted(JSONArray before, boolean gwOff, boolean dnsOff) {
        List<String> keep = new ArrayList<String>();
        for (int i = 0; i < before.length(); i++) {
            String v = before.optString(i).trim();
            boolean gw = v.equals("3") || v.startsWith("3,"); // a custom gateway goes too: the two are one or the other
            boolean dnsEmpty = v.equals("6") || v.equals("6,");
            boolean dnsAny = dnsEmpty || v.startsWith("6,");
            if (gw) continue;
            if (dnsOff ? dnsAny : dnsEmpty) continue;
            keep.add(before.optString(i));
        }
        if (gwOff) keep.add("3");
        if (dnsOff) keep.add("6");
        return keep;
    }

    /** Writes the options, commits and restarts dnsmasq (DHCP keeps running). */
    static void write(Ubus u, String sec, List<String> opts) throws Exception {
        if (opts.isEmpty())
            u.call("uci", "delete", new JSONObject().put("config", "dhcp").put("section", sec).put("option", "dhcp_option"));
        else
            u.call("uci", "set", new JSONObject().put("config", "dhcp").put("section", sec).put("values", new JSONObject().put("dhcp_option", new JSONArray(opts))));
        u.call("uci", "commit", new JSONObject().put("config", "dhcp"));
        try {
            u.call("luci", "setInitAction", new JSONObject().put("name", "dnsmasq").put("action", "restart"));
        } catch (Ubus.UbusException e) {
            if (!e.noAnswer()) throw e;
        }
    }

    static String undoKey(String host) {
        return "dhcpUndo_" + host;
    }

    /** Saves the node's options for Undo (only if none are saved yet, so Undo goes back to the original). */
    static void backup(SharedPreferences p, String host, State s) {
        if (!p.contains(undoKey(host))) p.edit().putString(undoKey(host), s.opts.toString()).commit();
    }

    /** Sets the gateway / DNS options on one node, with backup. Returns the new state. */
    static State apply(SharedPreferences p, Ubus u, String host, boolean gwOff, boolean dnsOff) throws Exception {
        State s = read(u);
        if (s.section == null) throw new Exception("no LAN DHCP section on this node");
        backup(p, host, s);
        write(u, s.section, wanted(s.opts, gwOff, dnsOff));
        State after = read(u);
        if (after.gwOff() != gwOff || after.dnsOff() != dnsOff) throw new Exception("the node did not keep the change (" + after.opts + ")");
        DebugLog.i("Node " + host + ": DHCP options " + s.opts + " -> " + after.opts + " (undo saved)");
        return after;
    }

    /** Puts back the saved options. Returns false when nothing was saved for this node. */
    static boolean undo(SharedPreferences p, Ubus u, String host) throws Exception {
        String saved = p.getString(undoKey(host), null);
        if (saved == null) return false;
        State s = read(u);
        if (s.section == null) throw new Exception("no LAN DHCP section on this node");
        JSONArray o = new JSONArray(saved);
        List<String> l = new ArrayList<String>();
        for (int i = 0; i < o.length(); i++) l.add(o.optString(i));
        write(u, s.section, l);
        p.edit().remove(undoKey(host)).commit();
        String net = p.getString(netUndoKey(host), null);
        if (net != null) { // the node's own gateway / DNS, if the custom gateway moved them
            JSONObject b = new JSONObject(net), set = new JSONObject();
            if (b.optString("gateway").length() > 0) set.put("gateway", b.optString("gateway"));
            if (b.optString("dns").length() > 0) set.put("dns", b.optString("dns"));
            if (set.length() > 0) {
                u.call("uci", "set", new JSONObject().put("config", "network").put("section", "ahwlan").put("values", set));
                u.call("uci", "commit", new JSONObject().put("config", "network"));
                try {
                    u.call("network", "reload", new JSONObject());
                } catch (Ubus.UbusException e) {
                    if (!e.noAnswer()) throw e;
                }
            }
            p.edit().remove(netUndoKey(host)).commit();
            DebugLog.i("Node " + host + ": own gateway/DNS put back to " + net);
        }
        DebugLog.i("Node " + host + ": DHCP options put back to " + saved);
        return true;
    }
}
