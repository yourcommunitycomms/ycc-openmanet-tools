// SPDX-License-Identifier: Apache-2.0
package org.communitycomms.usbnet;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;

/**
 * My mesh's node list, split into nodes that are on the mesh now and ones that are not. openmanetd's node list
 * (NodeService/ListNodes) keeps every node it has ever heard of, and the topology lists nodes it has no route to with
 * a hop count of 99, so a flat list mixes live nodes with old ones and bare MACs.
 * Online: this node, a node with a real hop count (1-31), or a direct neighbour heard in the last 5 minutes.
 * Offline / not seen recently: no route (hops 99), only in the node list, or last seen over 5 minutes ago.
 * Forget hides an offline entry on this phone (the node keeps it); it shows again if it comes back online.
 */
final class MeshNodeList {
    static final long STALE_MS = 5 * 60 * 1000L;
    private static final String FORGOT = "meshForgotten";

    static final class Entry {
        String name = "", mac = "", ip = "";
        int hops = -1; // -1 unknown
        boolean self, gateway, noRoute, inTopology, inList, neighbour;
        int signalDbm = Integer.MIN_VALUE, kbps = -1;
        long seenAgoMs = -1; // -1 unknown

        boolean online() {
            if (self) return true;
            if (inTopology && !noRoute && hops > 0) return true; // a route to it now
            if (neighbour) return seenAgoMs < 0 || seenAgoMs < STALE_MS;
            return !noRoute && seenAgoMs >= 0 && seenAgoMs < STALE_MS; // heard of recently
        }

        String key() {
            return mac.length() > 0 ? mac.toLowerCase(Locale.US) : name.toLowerCase(Locale.US);
        }

        String label() {
            if (name.length() > 0) return name;
            return "Unnamed node" + (mac.length() > 0 ? " …" + macTail(mac) : "");
        }

        String line() {
            StringBuilder s = new StringBuilder("• ").append(label());
            List<String> bits = new ArrayList<String>();
            if (self) bits.add("this node");
            else if (hops > 0 && !noRoute) bits.add(hops + (hops == 1 ? " hop" : " hops"));
            if (gateway) bits.add("gateway");
            if (ip.length() > 0) bits.add(ip);
            if (mac.length() > 0 && name.length() > 0) bits.add("…" + macTail(mac));
            if (signalDbm != Integer.MIN_VALUE) bits.add(signalDbm + " dBm");
            if (kbps >= 0) bits.add(String.format(Locale.US, "%.1f Mbit/s", kbps / 1000.0));
            if (!online()) {
                if (seenAgoMs >= 0) bits.add("last seen " + ago(seenAgoMs));
                else if (noRoute) bits.add("no route to it");
                else if (!inTopology) bits.add("only in the node list (old entry)");
            } else if (seenAgoMs >= 0 && !self) bits.add("seen " + ago(seenAgoMs));
            for (int i = 0; i < bits.size(); i++) s.append(i == 0 ? "  " : " · ").append(bits.get(i));
            return s.toString();
        }
    }

    final List<Entry> online = new ArrayList<Entry>(), offline = new ArrayList<Entry>();
    int forgotten; // offline entries hidden by Forget

    /** Builds the list from the node's topology, node list and neighbours (any of them may be null). */
    static MeshNodeList build(JSONObject topo, JSONArray listNodes, JSONArray neighbours, SharedPreferences p) {
        Map<String, Entry> all = new LinkedHashMap<String, Entry>();
        JSONArray tn = topo == null ? null : topo.optJSONArray("nodes");
        for (int i = 0; tn != null && i < tn.length(); i++) {
            JSONObject o = tn.optJSONObject(i);
            if (o == null) continue;
            Entry e = get(all, clean(o.optString("hostname", "")), o.optString("mac", ""));
            e.inTopology = true;
            int h = o.optInt("hopsFromSelf", -1);
            if (h >= 32) e.noRoute = true; // "no route" (seen: 99), never a real hop count
            else e.hops = h;
            e.self = o.optBoolean("isSelf", false) || o.optBoolean("is_self", false);
            if (e.self) e.hops = 0;
            e.gateway = o.optBoolean("isGateway", false);
            long seen = seenAgo(o);
            if (seen >= 0) e.seenAgoMs = seen;
        }
        for (int i = 0; listNodes != null && i < listNodes.length(); i++) {
            JSONObject o = listNodes.optJSONObject(i);
            if (o == null) continue;
            Entry e = get(all, clean(o.optString("hostname", "")), o.optString("mac", ""));
            e.inList = true;
            String ip = o.optString("ipaddr", "");
            if (ip.length() > 0) e.ip = ip;
            long seen = seenAgo(o);
            if (seen >= 0 && (e.seenAgoMs < 0 || seen < e.seenAgoMs)) e.seenAgoMs = seen;
        }
        for (int i = 0; neighbours != null && i < neighbours.length(); i++) {
            JSONObject o = neighbours.optJSONObject(i);
            if (o == null) continue;
            String nm = clean(first(o, "neighbor", "hostname", "name", "nodeName"));
            String mac = first(o, "hardwareAddress", "macAddress", "mac");
            Entry e = get(all, nm, mac);
            e.neighbour = true;
            if (!e.self && (e.hops < 0 || e.noRoute)) e.hops = 1;
            e.noRoute = false;
            int sig = firstInt(o, Integer.MIN_VALUE, "signalDbm", "signalStrength", "signalAverage", "signal", "rssi");
            if (sig != Integer.MIN_VALUE) e.signalDbm = sig;
            if (o.has("throughput")) {
                long bps = (long) o.optDouble("throughput", -1); // bits per second
                if (bps >= 0) e.kbps = (int) (bps / 1000);
            }
            long seen = firstInt(o, -1, "lastSeenMsecs", "lastSeenMs", "lastSeen");
            if (seen >= 0) e.seenAgoMs = seen;
        }
        Set<String> forgot = p == null ? new HashSet<String>() : new HashSet<String>(p.getStringSet(FORGOT, new HashSet<String>()));
        MeshNodeList l = new MeshNodeList();
        // The map holds each entry under its MAC key AND its name key: walk each entry once
        Set<Entry> seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Entry, Boolean>());
        for (Entry e : all.values()) {
            if (!seen.add(e)) continue;
            if (e.online()) l.online.add(e);
            else if (forgot.contains(e.key())) l.forgotten++;
            else l.offline.add(e);
        }
        Comparator<Entry> byHops = new Comparator<Entry>() {
            @Override
            public int compare(Entry x, Entry y) {
                int hx = x.self ? -1 : x.hops < 0 ? 99 : x.hops, hy = y.self ? -1 : y.hops < 0 ? 99 : y.hops;
                if (hx != hy) return hx < hy ? -1 : 1;
                return x.label().compareToIgnoreCase(y.label());
            }
        };
        Collections.sort(l.online, byHops);
        Collections.sort(l.offline, new Comparator<Entry>() {
            @Override
            public int compare(Entry x, Entry y) {
                long a = x.seenAgoMs < 0 ? Long.MAX_VALUE : x.seenAgoMs, b = y.seenAgoMs < 0 ? Long.MAX_VALUE : y.seenAgoMs;
                if (a != b) return a < b ? -1 : 1;
                return x.label().compareToIgnoreCase(y.label());
            }
        });
        return l;
    }

    /** Forget: hide these offline entries on this phone. */
    static void forget(SharedPreferences p, List<Entry> l) {
        Set<String> s = new HashSet<String>(p.getStringSet(FORGOT, new HashSet<String>()));
        for (Entry e : l) s.add(e.key());
        p.edit().putStringSet(FORGOT, s).apply();
    }

    static void unforgetAll(SharedPreferences p) {
        p.edit().remove(FORGOT).apply();
    }

    String onlineText() {
        if (online.isEmpty()) return "No node is on the mesh right now (as this node sees it).";
        StringBuilder b = new StringBuilder("On the mesh now (" + online.size() + "):\n");
        for (Entry e : online) b.append(e.line()).append('\n');
        return b.toString().trim();
    }

    String offlineText() {
        StringBuilder b = new StringBuilder();
        for (Entry e : offline) b.append(e.line()).append('\n');
        return b.toString().trim();
    }

    // ---- helpers ----

    private static Entry get(Map<String, Entry> all, String name, String mac) {
        Entry e = null;
        if (mac.length() > 0) e = all.get("m:" + mac.toLowerCase(Locale.US));
        if (e == null && name.length() > 0) e = all.get("n:" + name.toLowerCase(Locale.US));
        if (e == null) {
            e = new Entry();
            all.put(mac.length() > 0 ? "m:" + mac.toLowerCase(Locale.US) : "n:" + name.toLowerCase(Locale.US), e);
        }
        if (name.length() > 0 && e.name.length() == 0) {
            e.name = name;
            all.put("n:" + name.toLowerCase(Locale.US), e);
        }
        if (mac.length() > 0 && e.mac.length() == 0) {
            e.mac = mac;
            all.put("m:" + mac.toLowerCase(Locale.US), e);
        }
        return e;
    }

    static String clean(String n) {
        n = n == null ? "" : n.trim();
        if (n.endsWith(".local")) n = n.substring(0, n.length() - 6);
        if (n.endsWith(".lan")) n = n.substring(0, n.length() - 4);
        // The mesh layout names a node by its interface ("Node4_wlh0", "Gateway_bat0"): one node, one entry
        return n.replaceAll("_(wlh\\d+|wlan\\d+|bat\\d+|br-[a-z0-9]+|eth\\d+|phy\\d+-ap\\d+|mesh\\d+)$", "");
    }

    static String macTail(String mac) {
        return mac.length() > 5 ? mac.substring(mac.length() - 5) : mac;
    }

    private static String first(JSONObject o, String... keys) {
        for (String k : keys) {
            String v = o.optString(k, "");
            if (v.length() > 0) return v;
        }
        return "";
    }

    private static int firstInt(JSONObject o, int def, String... keys) {
        for (String k : keys) if (o.has(k)) {
            try {
                return (int) Double.parseDouble(o.get(k).toString());
            } catch (Exception ignored) {
            }
        }
        return def;
    }

    /** Milliseconds since the entry was last seen, from any "seen"/"updated" field it has, or -1. */
    private static long seenAgo(JSONObject o) {
        long now = System.currentTimeMillis();
        for (Iterator<String> it = o.keys(); it.hasNext(); ) {
            String k = it.next(), kl = k.toLowerCase(Locale.US);
            if (!kl.contains("seen") && !kl.contains("updated") && !kl.contains("lastheard")) continue;
            Object v = o.opt(k);
            if (v instanceof JSONObject) { // protobuf Timestamp {seconds, nanos}
                long s = ((JSONObject) v).optLong("seconds", 0);
                if (s > 0) return Math.max(0, now - s * 1000);
                continue;
            }
            String sv = String.valueOf(v);
            try {
                double d = Double.parseDouble(sv);
                if (d > 1e12) return Math.max(0, now - (long) d); // epoch ms
                if (d > 1e9) return Math.max(0, now - (long) (d * 1000)); // epoch s
                if (kl.contains("ms") || kl.contains("msec")) return (long) d; // ms ago
                return (long) (d * 1000); // seconds ago
            } catch (NumberFormatException ignored) {
            }
            try { // ISO time, e.g. 2026-12-08T10:00:00Z
                SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US);
                f.setTimeZone(TimeZone.getTimeZone("UTC"));
                return Math.max(0, now - f.parse(sv.length() >= 19 ? sv.substring(0, 19) : sv).getTime());
            } catch (Exception ignored) {
            }
        }
        return -1;
    }

    static String ago(long ms) {
        long s = ms / 1000;
        if (s < 60) return s + " s ago";
        if (s < 3600) return s / 60 + " min ago";
        if (s < 86400) return s / 3600 + " h ago";
        return s / 86400 + " days ago";
    }
}
