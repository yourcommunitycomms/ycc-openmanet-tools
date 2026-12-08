// SPDX-License-Identifier: Apache-2.0
package org.communitycomms.usbnet;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * A node's upstream DNS servers: where its dnsmasq sends names it does not know itself. OpenWrt normally takes them
 * from the uplink (an interface's "dns" option plus what its DHCP learned, in /tmp/resolv.conf.d/resolv.conf.auto),
 * and dnsmasq asks them all, so a public one (e.g. 1.1.1.1) can answer "no such name" for a home name first.
 * Setting them here writes dnsmasq's own server list (uci dhcp.@dnsmasq[0].server), with noresolv (ignore the
 * learned ones) and strictorder (primary first, then the next). The uplink settings are not touched.
 * Forwarding a local domain: dnsmasq has local=/lan/, which answers .lan itself and never forwards it, so a home
 * router's names (e.g. myserver.lan) never resolve from the mesh. "Also forward" adds server=/lan/&lt;primary&gt;, drops
 * local=/lan/ and adds lan to rebind_domain (private answers allowed). The mesh's own .lan names (DHCP leases,
 * /etc/hosts) are still answered by the node first. Everything is saved first (dnsUndo_&lt;host&gt;) for Back.
 */
final class DnsUp {
    private DnsUp() {
    }

    static final String[] KEYS = {"server", "noresolv", "strictorder", "local", "rebind_domain"};

    static final class State {
        String section;
        JSONObject sec = new JSONObject();
        List<String> servers = new ArrayList<String>(); // plain upstream servers in dnsmasq's list
        String fwdDomain, fwdTo; // a "/domain/server" entry, if any
        boolean noresolv, strict;
        String uplink = ""; // interfaces' dns options, e.g. "lan: 1.1.1.1"
        String learned = ""; // resolv.conf.auto nameservers

        String text() {
            StringBuilder b = new StringBuilder();
            if (!servers.isEmpty()) b.append("Set here: ").append(join(servers)).append(strict ? " (in that order)" : "")
                    .append(noresolv ? "" : ", plus the uplink's");
            else b.append("Automatic, from the uplink: ").append(learned.length() > 0 ? learned : "none found")
                    .append(learned.length() > 0 ? " (asked all at once, fastest answer wins)" : "");
            if (uplink.length() > 0) b.append("\nTyped on the uplink: ").append(uplink);
            if (fwdDomain != null) b.append("\nNames ending .").append(fwdDomain).append(" go to ").append(fwdTo);
            else if (sec.optString("local", "").length() > 0)
                b.append("\nNames ending ").append(sec.optString("local").replace("/", ".").replaceAll("\\.$", ""))
                        .append(" are answered by the node only (never forwarded)");
            return b.toString();
        }
    }

    static String join(List<String> l) {
        StringBuilder b = new StringBuilder();
        for (String s : l) b.append(b.length() > 0 ? ", " : "").append(s);
        return b.toString();
    }

    private static List<String> list(JSONObject o, String k) {
        List<String> l = new ArrayList<String>();
        JSONArray a = o.optJSONArray(k);
        if (a != null) for (int i = 0; i < a.length(); i++) l.add(a.optString(i));
        else if (o.optString(k, "").length() > 0) l.add(o.optString(k));
        return l;
    }

    static State read(Ubus u) throws Exception {
        State s = new State();
        JSONObject all = u.call("uci", "get", new JSONObject().put("config", "dhcp").put("type", "dnsmasq")).optJSONObject("values");
        if (all == null || !all.keys().hasNext()) throw new Exception("no dnsmasq on this node");
        s.section = all.keys().next();
        s.sec = all.optJSONObject(s.section);
        for (String v : list(s.sec, "server")) {
            if (v.startsWith("/")) {
                String[] f = v.split("/");
                if (f.length >= 3 && s.fwdDomain == null) {
                    s.fwdDomain = f[1];
                    s.fwdTo = f[2];
                }
            } else s.servers.add(v);
        }
        s.noresolv = "1".equals(s.sec.optString("noresolv", "0"));
        s.strict = "1".equals(s.sec.optString("strictorder", "0"));
        try {
            JSONObject net = u.call("uci", "get", new JSONObject().put("config", "network")).optJSONObject("values");
            StringBuilder b = new StringBuilder();
            for (java.util.Iterator<String> it = net.keys(); it.hasNext(); ) {
                String k = it.next();
                JSONObject o = net.optJSONObject(k);
                if (o == null || k.equals("ahwlan") || !"interface".equals(o.optString(".type"))) continue;
                List<String> d = list(o, "dns");
                if (!d.isEmpty()) b.append(b.length() > 0 ? "; " : "").append(k).append(": ").append(join(d));
            }
            s.uplink = b.toString();
        } catch (Exception ignored) {
        }
        try {
            String f = u.call("file", "read", new JSONObject().put("path", "/tmp/resolv.conf.d/resolv.conf.auto")).optString("data", "");
            List<String> l = new ArrayList<String>();
            for (String line : f.split("\n"))
                if (line.trim().startsWith("nameserver")) {
                    String ns = line.trim().substring(10).trim();
                    if (!l.contains(ns)) l.add(ns);
                }
            s.learned = join(l);
        } catch (Exception ignored) {
        }
        return s;
    }

    static boolean validIp(String s) {
        return s.matches("\\d{1,3}(\\.\\d{1,3}){3}(#\\d{1,5})?") || (s.contains(":") && s.matches("[0-9a-fA-F:.]+"));
    }

    static String undoKey(String host) {
        return "dnsUndo_" + host;
    }

    /** servers: in order (empty = back to automatic); fwd: a domain to send to the first server, or null. */
    static void apply(SharedPreferences p, Ubus u, String host, List<String> servers, String fwd) throws Exception {
        State s = read(u);
        if (!p.contains(undoKey(host))) {
            JSONObject b = new JSONObject();
            for (String k : KEYS) if (s.sec.has(k)) b.put(k, s.sec.get(k));
            p.edit().putString(undoKey(host), b.toString()).commit();
        }
        JSONArray srv = new JSONArray();
        if (fwd != null && !servers.isEmpty()) srv.put("/" + fwd + "/" + servers.get(0));
        for (String v : servers) srv.put(v);
        JSONObject set = new JSONObject();
        List<String> del = new ArrayList<String>();
        if (srv.length() > 0) set.put("server", srv);
        else del.add("server");
        if (!servers.isEmpty()) {
            set.put("noresolv", "1");
            set.put("strictorder", "1");
        } else {
            del.add("noresolv");
            del.add("strictorder");
        }
        if (fwd != null && !servers.isEmpty()) {
            if (s.sec.optString("local", "").equals("/" + fwd + "/")) del.add("local");
            List<String> rd = list(s.sec, "rebind_domain");
            if (!rd.contains(fwd)) {
                rd.add(fwd);
                set.put("rebind_domain", new JSONArray(rd));
            }
        }
        u.call("uci", "set", new JSONObject().put("config", "dhcp").put("section", s.section).put("values", set));
        for (String k : del)
            if (s.sec.has(k)) u.call("uci", "delete", new JSONObject().put("config", "dhcp").put("section", s.section).put("option", k));
        commitRestart(u);
        DebugLog.i("Node " + host + ": upstream DNS " + (servers.isEmpty() ? "automatic" : join(servers)) + (fwd != null ? ", ." + fwd + " forwarded" : "") + " (undo saved)");
    }

    /** Puts back what was there. False when nothing was saved. */
    static boolean undo(SharedPreferences p, Ubus u, String host) throws Exception {
        String saved = p.getString(undoKey(host), null);
        if (saved == null) return false;
        State s = read(u);
        JSONObject b = new JSONObject(saved), set = new JSONObject();
        for (String k : KEYS) {
            if (b.has(k)) set.put(k, b.get(k));
            else if (s.sec.has(k)) u.call("uci", "delete", new JSONObject().put("config", "dhcp").put("section", s.section).put("option", k));
        }
        if (set.length() > 0) u.call("uci", "set", new JSONObject().put("config", "dhcp").put("section", s.section).put("values", set));
        commitRestart(u);
        p.edit().remove(undoKey(host)).commit();
        DebugLog.i("Node " + host + ": upstream DNS put back to " + saved);
        return true;
    }

    private static void commitRestart(Ubus u) throws Exception {
        u.call("uci", "commit", new JSONObject().put("config", "dhcp"));
        try {
            u.call("luci", "setInitAction", new JSONObject().put("name", "dnsmasq").put("action", "restart"));
        } catch (Ubus.UbusException e) {
            if (!e.noAnswer()) throw e;
        }
    }

    /** Looks a name up through the node's own DNS (as a mesh phone would). Returns the addresses or the reason. */
    static String test(Ubus u, String name) throws Exception {
        JSONObject r = u.call("file", "exec", new JSONObject().put("command", "/usr/bin/nslookup")
                .put("params", new JSONArray().put(name).put("127.0.0.1")));
        String out = r.optString("stdout", "") + r.optString("stderr", "");
        List<String> addrs = new ArrayList<String>();
        boolean after = false;
        for (String line : out.split("\n")) {
            String l = line.trim();
            if (l.startsWith("Name:")) after = true;
            else if (after && l.startsWith("Address")) addrs.add(l.replaceFirst("^Address(\\s*\\d+)?:\\s*", ""));
        }
        if (!addrs.isEmpty()) return name + " → " + join(addrs);
        if (out.contains("NXDOMAIN")) return name + ": no such name (NXDOMAIN)";
        return name + ": no answer" + (out.trim().length() > 0 ? " (" + out.trim().split("\n")[out.trim().split("\n").length - 1].trim() + ")" : "");
    }
}
