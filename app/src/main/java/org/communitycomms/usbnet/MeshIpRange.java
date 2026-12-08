// SPDX-License-Identifier: Apache-2.0
package org.communitycomms.usbnet;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.text.InputType;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Change the mesh's IP range (Change the mesh > More). OpenMANET keeps it in each node's own uci
 * network.ahwlan (ipaddr / netmask / dns, e.g. 10.41.12.34/16 with DNS 10.41.0.1); openmanetd has no call for it, so
 * this uses OpenWrt's ubus (as LuCI does) with the same login.
 *
 * Safe order:
 * 1. Read every node (nothing changes).
 * 2. Stage: write the new address on every node (uci set + commit). Nothing takes effect yet, every node still
 *    answers on its old address; a node that fails is retried, skipped or the whole thing stopped (and the nodes
 *    already staged put back).
 * 3. Restart the nodes one by one in the list order (farthest first, the node this phone is on last). Each comes
 *    back on the new range in a minute or two; the HaLow mesh itself (batman, layer 2) doesn't care about the range.
 * 4. Check each node on its new address.
 * Each node keeps its own host part (10.41.12.34 -> 10.42.12.34); the netmask stays as it is. Undo does the same
 * back to the range it had, using the plan saved on this phone.
 */
final class MeshIpRange {
    private final MeshCtlActivity a;

    MeshIpRange(MeshCtlActivity a) {
        this.a = a;
    }

    /** One node's network settings as read (and the plan for it). */
    private static final class Cur {
        MeshCtlActivity.Node node;
        String section = "ahwlan";
        int ip, mask;
        Object dns; // String, JSONArray or null
        int newIp;
        boolean staged, restarted, ok;
    }

    private SharedPreferences sp() {
        return a.getSharedPreferences("meshctl", Context.MODE_PRIVATE);
    }

    // ---- small address helpers ----

    static int ip(String s) {
        String[] p = s.trim().split("\\.");
        if (p.length != 4) throw new IllegalArgumentException("not an IPv4 address: " + s);
        int v = 0;
        for (String x : p) {
            int b = Integer.parseInt(x.trim());
            if (b < 0 || b > 255) throw new IllegalArgumentException("not an IPv4 address: " + s);
            v = (v << 8) | b;
        }
        return v;
    }

    static String str(int v) {
        return ((v >>> 24) & 255) + "." + ((v >>> 16) & 255) + "." + ((v >>> 8) & 255) + "." + (v & 255);
    }

    static int prefix(int mask) {
        return Integer.bitCount(mask);
    }

    static boolean privateNet(int net, int mask) {
        int pre = prefix(mask);
        int a = net >>> 24, b = (net >>> 16) & 255;
        if (a == 10) return pre >= 8;
        if (a == 172 && b >= 16 && b <= 31) return pre >= 12;
        if (a == 192 && b == 168) return pre >= 16;
        return false;
    }

    /** Moves an address from one network into another of the same size (keeps the host part). */
    static int move(int addr, int oldNet, int newNet, int mask) {
        if ((addr & mask) != oldNet) return addr; // not in the mesh range (e.g. an outside DNS): left alone
        return newNet | (addr & ~mask);
    }

    // ---- start ----

    void start(final List<MeshCtlActivity.Node> nodes) {
        begin(nodes, null);
    }

    /** Undo: back to the range saved by the last change. */
    void undo(final List<MeshCtlActivity.Node> nodes) {
        String old = sp().getString("ipUndo", "");
        if (old.length() == 0) {
            a.toast("Nothing to undo: no IP range change was made from this phone");
            return;
        }
        begin(nodes, old);
    }

    private void begin(final List<MeshCtlActivity.Node> nodes, final String target) {
        if (a.busy) return;
        final List<MeshCtlActivity.Node> todo = new ArrayList<MeshCtlActivity.Node>();
        for (MeshCtlActivity.Node n : nodes) if (n.selected && n.ip.length() > 0 && !a.notMine(n)) todo.add(n); // Excluded nodes are never changed
        if (todo.isEmpty()) {
            a.toast("Scan first: no nodes with an address");
            return;
        }
        a.setBusy(true);
        new Thread(new Runnable() {
            @Override
            public void run() {
                final List<Cur> cur = new ArrayList<Cur>();
                final StringBuilder problems = new StringBuilder();
                for (MeshCtlActivity.Node n : todo) {
                    a.setStatus("Reading the network settings of " + n.label() + "…");
                    try {
                        cur.add(read(n));
                    } catch (Exception e) {
                        problems.append("• ").append(n.label()).append(": ").append(e.getMessage()).append('\n');
                    }
                }
                a.setBusy(false);
                a.setStatus(cur.size() + " of " + todo.size() + " node(s) read.");
                a.runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        plan(cur, problems.toString(), target);
                    }
                });
            }
        }, "omt-iprange-read").start();
    }

    private Ubus login(MeshCtlActivity.Node n, String host) throws IOException {
        Ubus u = new Ubus(host, 8000);
        String user = n.pass != null ? n.user : a.user;
        String pw = n.pass != null ? n.pass : a.pass;
        if (pw == null) throw new IOException("No login");
        u.login(user == null || user.length() == 0 ? "root" : user, pw);
        return u;
    }

    private Cur read(MeshCtlActivity.Node n) throws IOException, JSONException {
        Ubus u = login(n, n.ip);
        try {
            JSONObject all = u.call("uci", "get", new JSONObject().put("config", "network")).optJSONObject("values");
            if (all == null) throw new IOException("no network settings");
            Cur c = new Cur();
            c.node = n;
            JSONObject s = all.optJSONObject("ahwlan");
            if (s == null || s.optString("ipaddr", "").length() == 0) { // not the usual name: the static interface holding the node's address
                s = null;
                for (Iterator<String> it = all.keys(); it.hasNext(); ) {
                    String k = it.next();
                    JSONObject o = all.optJSONObject(k);
                    if (o == null || !"interface".equals(o.optString(".type")) || !"static".equals(o.optString("proto"))) continue;
                    String ia = first(o.opt("ipaddr"));
                    if (ia.startsWith(n.ip + "/") || ia.equals(n.ip)) {
                        s = o;
                        c.section = k;
                    }
                }
                if (s == null) throw new IOException("no mesh interface (ahwlan) found");
            }
            String ia = first(s.opt("ipaddr"));
            String nm = s.optString("netmask", "");
            if (ia.contains("/")) { // CIDR form
                int pre = Integer.parseInt(ia.substring(ia.indexOf('/') + 1));
                ia = ia.substring(0, ia.indexOf('/'));
                c.mask = pre == 0 ? 0 : -1 << (32 - pre);
            } else {
                c.mask = ip(nm.length() > 0 ? nm : "255.255.255.0");
            }
            c.ip = ip(ia);
            c.dns = s.opt("dns");
            return c;
        } finally {
            u.logout();
        }
    }

    private static String first(Object v) {
        if (v instanceof JSONArray) return ((JSONArray) v).optString(0, "");
        return v == null ? "" : v.toString();
    }

    // ---- plan and confirm ----

    private void plan(final List<Cur> cur, String problems, String target) {
        if (cur.isEmpty()) {
            new AlertDialog.Builder(a).setTitle("Change the IP range").setMessage("No node could be read:\n" + problems)
                    .setPositiveButton("OK", null).show();
            return;
        }
        final int mask = cur.get(0).mask;
        final int oldNet = cur.get(0).ip & mask;
        StringBuilder odd = new StringBuilder();
        for (Cur c : cur) {
            if (c.mask != mask || (c.ip & mask) != oldNet)
                odd.append("• ").append(c.node.label()).append(" is on ").append(str(c.ip)).append('/').append(prefix(c.mask)).append('\n');
        }
        if (odd.length() > 0) {
            new AlertDialog.Builder(a).setTitle("The nodes are not on one range")
                    .setMessage("The first node is on " + str(oldNet) + "/" + prefix(mask) + ", but:\n" + odd
                            + "\nFix those by hand (LuCI > Network > Interfaces) or leave them out, then try again.")
                    .setPositiveButton("OK", null).show();
            return;
        }
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        float d = a.getResources().getDisplayMetrics().density;
        int p = (int) (20 * d);
        box.setPadding(p, (int) (8 * d), p, 0);
        TextView t = new TextView(a);
        t.setText("Now: " + str(oldNet) + "/" + prefix(mask) + " on " + cur.size() + " node(s)."
                + (problems.length() > 0 ? "\n\n⚠ Not read (they keep the old range and drop off it after the change):\n" + problems : "")
                + "\n\nNew network address (same size, /" + prefix(mask) + "; each node keeps its own last part):");
        box.addView(t);
        final EditText e = new EditText(a);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        String suggest = target != null ? target : str(move(oldNet, oldNet, (oldNet + (prefix(mask) >= 24 ? 256 : 1 << (32 - prefix(mask)))) & mask, mask));
        e.setText(suggest);
        box.addView(e);
        TextView warn = new TextView(a);
        warn.setText("⚠ Read before you go on:\n"
                + "• Each node is restarted (one by one, farthest first, this phone's node last) to take the new range. "
                + "Allow a few minutes per node.\n"
                + "• Anything set to a fixed old address stops working until changed: phones or PCs with a fixed IP, "
                + "port forwards, YCC's extra peers, saved node addresses, bookmarks.\n"
                + "• The node this phone is on goes last; afterwards this phone gets a new address from it (unplug and plug "
                + "the USB cable, or rejoin its WiFi, if it doesn't), then Connect on My node.\n"
                + "• Nodes that are not changed keep the old range: the mesh still links them, but nothing on the new range "
                + "can reach them by IP until they are changed by hand.\n"
                + "• Nothing changes until you confirm, and you can stop at each node.");
        warn.setTextSize(13);
        warn.setPadding(0, (int) (8 * d), 0, 0);
        box.addView(warn);
        final CheckBox each = new CheckBox(a);
        each.setText("Ask me before each node is restarted");
        each.setChecked(true);
        box.addView(each);
        ScrollView sv = new ScrollView(a);
        sv.addView(box);
        final AlertDialog dlg = new AlertDialog.Builder(a).setTitle(target != null ? "Undo the IP range change" : "Change the mesh's IP range")
                .setView(sv).setPositiveButton("Next", null).setNegativeButton("Cancel", null).create();
        dlg.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override
            public void onShow(DialogInterface di) {
                dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new android.view.View.OnClickListener() {
                    @Override
                    public void onClick(android.view.View v) {
                        int nn;
                        try {
                            nn = ip(e.getText().toString());
                        } catch (RuntimeException ex) {
                            a.toast("That is not an address like 10.42.0.0");
                            return;
                        }
                        if ((nn & mask) != nn) {
                            a.toast("Use the network's first address for /" + prefix(mask) + ": " + str(nn & mask));
                            return;
                        }
                        if (!privateNet(nn, mask)) {
                            a.toast("Use a private range: 10.x.x.x, 172.16-31.x.x or 192.168.x.x (and the same size)");
                            return;
                        }
                        if (nn == oldNet) {
                            a.toast("That is the range the mesh is on now");
                            return;
                        }
                        dlg.dismiss();
                        confirm(cur, oldNet, nn, mask, each.isChecked());
                    }
                });
            }
        });
        dlg.show();
    }

    private void confirm(final List<Cur> cur, final int oldNet, final int newNet, final int mask, final boolean askEach) {
        StringBuilder m = new StringBuilder();
        m.append(str(oldNet)).append('/').append(prefix(mask)).append("  →  ").append(str(newNet)).append('/').append(prefix(mask)).append("\n\n");
        m.append("In this order:\n");
        for (int i = 0; i < cur.size(); i++) {
            Cur c = cur.get(i);
            c.newIp = move(c.ip, oldNet, newNet, mask);
            m.append(i + 1).append(". ").append(c.node.label()).append(": ").append(str(c.ip)).append(" → ").append(str(c.newIp));
            String dns = first(c.dns);
            if (dns.length() > 0) {
                try {
                    int dn = ip(dns);
                    if ((dn & mask) == oldNet) m.append(" (DNS ").append(dns).append(" → ").append(str(move(dn, oldNet, newNet, mask))).append(")");
                } catch (RuntimeException ignored) {
                }
            }
            m.append('\n');
        }
        boolean selfLast = cur.get(cur.size() - 1).node.self;
        if (!selfLast) m.append("\n⚠ The node this phone is on is not last in the list: move it to the bottom first, or nodes after it may be out of reach.");
        m.append("\nStep 1 writes the new address on every node (nothing changes yet). Step 2 restarts them one by one.");
        new AlertDialog.Builder(a).setTitle("Change the IP range?").setMessage(m.toString())
                .setPositiveButton("Start", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface di, int w) {
                        run(cur, oldNet, newNet, mask, askEach);
                    }
                }).setNegativeButton("Cancel", null).show();
    }

    // ---- run ----

    private void run(final List<Cur> cur, final int oldNet, final int newNet, final int mask, final boolean askEach) {
        a.setBusy(true);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    doRun(cur, oldNet, newNet, mask, askEach);
                } finally {
                    a.setBusy(false);
                    a.refresh();
                }
            }
        }, "omt-iprange").start();
    }

    private void stage(Cur c, int fromNet, int toNet, int mask, boolean back) throws IOException, JSONException {
        Ubus u = login(c.node, c.node.ip);
        try {
            JSONObject v = new JSONObject();
            int addr = back ? c.ip : c.newIp;
            v.put("ipaddr", str(addr));
            if (c.dns instanceof JSONArray) {
                JSONArray in = (JSONArray) c.dns, out = new JSONArray();
                for (int i = 0; i < in.length(); i++) out.put(mapDns(in.optString(i), fromNet, toNet, mask, back));
                v.put("dns", out);
            } else if (c.dns != null && c.dns.toString().length() > 0) {
                v.put("dns", mapDns(c.dns.toString(), fromNet, toNet, mask, back));
            }
            u.call("uci", "set", new JSONObject().put("config", "network").put("section", c.section).put("values", v));
            u.call("uci", "commit", new JSONObject().put("config", "network"));
            // read back what is now saved
            JSONObject s = u.call("uci", "get", new JSONObject().put("config", "network").put("section", c.section)).optJSONObject("values");
            String got = s == null ? "" : first(s.opt("ipaddr"));
            if (got.contains("/")) got = got.substring(0, got.indexOf('/'));
            if (!str(addr).equals(got)) throw new IOException("saved address reads back as " + got);
        } finally {
            u.logout();
        }
    }

    private static String mapDns(String s, int oldNet, int newNet, int mask, boolean back) {
        try {
            int dn = ip(s);
            return str(back ? move(dn, newNet, oldNet, mask) : move(dn, oldNet, newNet, mask));
        } catch (RuntimeException e) {
            return s; // a name or IPv6: left as it is
        }
    }

    private void restart(Cur c) throws IOException {
        Ubus u = login(c.node, c.node.ip);
        try {
            u.call("system", "reboot", new JSONObject());
        } catch (Ubus.UbusException e) {
            if (!e.noAnswer()) throw e; // no answer: it may already be going down
        } finally {
            u.logout();
        }
    }

    private void doRun(List<Cur> cur, int oldNet, int newNet, int mask, boolean askEach) {
        // 1. Stage on every node: nothing takes effect yet.
        List<Cur> staged = new ArrayList<Cur>();
        for (int i = 0; i < cur.size(); i++) {
            Cur c = cur.get(i);
            while (true) {
                a.setStatus("Step 1: writing the new address on " + c.node.label() + " (" + (i + 1) + " of " + cur.size() + ")…");
                try {
                    stage(c, oldNet, newNet, mask, false);
                    c.staged = true;
                    staged.add(c);
                    break;
                } catch (Exception e) {
                    int ans = a.ask(c.node.label() + ": not written", e.getMessage() + "\n\nNothing has taken effect yet on any node.",
                            "Retry", "Leave it out", "Stop (put the others back)");
                    if (ans == 1) break;
                    if (ans == 2) {
                        unstage(staged, oldNet, newNet, mask);
                        a.setStatus("Stopped in step 1. The nodes written so far were put back; nothing changed.");
                        return;
                    }
                }
            }
        }
        if (staged.isEmpty()) {
            a.setStatus("No node took the new address. Nothing changed.");
            return;
        }
        sp().edit().putString("ipUndo", str(oldNet)).commit(); // for Undo
        // 2. Restart one by one, in order.
        int restarted = 0;
        for (int i = 0; i < staged.size(); i++) {
            Cur c = staged.get(i);
            if (askEach) {
                int ans = a.ask("Step 2: restart " + c.node.label() + "?",
                        c.node.label() + " restarts and comes back as " + str(c.newIp) + " in a minute or two."
                                + (c.node.self ? "\n\nThis is the node this phone is on: the connection drops. Afterwards unplug and plug the USB "
                                + "cable (or rejoin its WiFi) if this phone doesn't get a new address by itself, then Connect on My node." : "")
                                + "\n\n" + restarted + " node(s) restarted so far.",
                        "Restart it", "Skip (put it back)", "Stop (put the rest back)");
                if (ans == 1) {
                    unstage(java.util.Collections.singletonList(c), oldNet, newNet, mask);
                    continue;
                }
                if (ans == 2) {
                    unstage(staged.subList(i, staged.size()), oldNet, newNet, mask);
                    a.setStatus("Stopped. " + restarted + " node(s) restarted on the new range; the rest were put back on the old one.");
                    finish(staged, oldNet, newNet, mask, restarted);
                    return;
                }
            }
            while (true) {
                a.setStatus("Step 2: restarting " + c.node.label() + " (" + (i + 1) + " of " + staged.size() + ")…");
                try {
                    restart(c);
                    c.restarted = true;
                    restarted++;
                    break;
                } catch (Exception e) {
                    int ans = a.ask(c.node.label() + " did not restart", e.getMessage()
                                    + "\n\nIts new address is written: it takes it at its next restart anyway (or power it off and on).",
                            "Retry", "Go on without it", "Stop here");
                    if (ans == 1) break;
                    if (ans == 2) {
                        finish(staged, oldNet, newNet, mask, restarted);
                        return;
                    }
                }
            }
            a.refresh();
            if (i < staged.size() - 1) MeshCtlActivity.sleep(3000);
        }
        finish(staged, oldNet, newNet, mask, restarted);
    }

    private void unstage(List<Cur> l, int oldNet, int newNet, int mask) {
        for (Cur c : l) {
            if (!c.staged) continue;
            for (int attempt = 0; attempt < 3; attempt++) {
                try {
                    stage(c, oldNet, newNet, mask, true);
                    c.staged = false;
                    break;
                } catch (Exception e) {
                    MeshCtlActivity.sleep(1500);
                }
            }
            if (c.staged) a.setStatus("⚠ Could not put " + c.node.label() + " back: it takes the new address at its next restart.");
        }
    }

    /** 3. Wait, then look for each restarted node on its new address. */
    private void finish(List<Cur> staged, int oldNet, int newNet, int mask, int restarted) {
        if (restarted == 0) {
            a.setStatus("No node was restarted.");
            return;
        }
        // A restart takes about two minutes, then the mesh needs its settle minute (as after a radio change).
        for (int s = 120 + MeshCtlActivity.SETTLE_S; s > 0; s--) {
            a.setStatus("Restarted " + restarted + " node(s). Waiting " + s + " s for them to come back and the mesh to settle…");
            MeshCtlActivity.sleep(1000);
        }
        int ok = 0;
        StringBuilder not = new StringBuilder();
        for (Cur c : staged) {
            if (!c.restarted) continue;
            String host = str(c.newIp);
            boolean up = false;
            for (int attempt = 0; attempt < 6 && !up; attempt++) {
                a.setStatus("Looking for " + c.node.label() + " at " + host + "…");
                up = NodeNet.reach(a, host, OmApi.PORT, 3000) || NodeNet.reach(a, host, 80, 3000);
                if (!up) MeshCtlActivity.sleep(10000);
            }
            c.node.ip = host;
            c.node.addrFrom = "new IP range";
            c.node.state = up ? MeshCtlActivity.ST_ANSWERS : MeshCtlActivity.ST_DOWN;
            c.node.detail = up ? "On the new range (" + host + ")" : "Not found at " + host + " yet";
            if (up) ok++;
            else not.append(not.length() > 0 ? ", " : "").append(c.node.label());
            a.refresh();
        }
        a.saveNodes();
        a.setStatus("IP range: " + ok + " of " + restarted + " restarted node(s) answer on " + str(newNet) + "/" + prefix(mask) + "."
                + (not.length() > 0 ? " Not found yet: " + not + " (this phone may still have an old address: unplug and plug the USB "
                + "cable or rejoin the WiFi, Connect on My node, then Scan)." : " Connect on My node again, then Scan."));
    }
}
