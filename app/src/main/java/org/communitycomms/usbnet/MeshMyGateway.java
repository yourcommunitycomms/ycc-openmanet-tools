// SPDX-License-Identifier: Apache-2.0
package org.communitycomms.usbnet;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.text.InputType;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * "Use my gateway (testing)": join someone else's mesh with your own gateway, without touching theirs.
 *
 * How OpenMANET 1.8.1 (openmanetd 1.4) picks a node's gateway (read from openmanetd's source, internal/mgmt/gateway.go):
 * a gateway node (batman-adv gw_mode server) announces {MAC, mesh IP, name} over alfred. Every other node takes
 * batman-adv's best gateway ("batctl gwj", the one marked best, only chosen in gw_mode client), finds its alfred record
 * and replaces its lowest-metric default route with that gateway's IP, and sets network.ahwlan.dns to it, every tick.
 * So a fixed gateway can't be set beside it: openmanetd would replace it. With gw_mode off batman-adv chooses no best
 * gateway, openmanetd leaves the route and DNS alone, and batman-adv stops redirecting DHCP to a gateway.
 *
 * Step A (optional): give your gateway its own mesh address (e.g. 10.41.0.2), saved then applied by a restart, and
 * (optional, on by default) gw_mode off on it so other people's nodes never pick it.
 * Step B, on each of your nodes: network.ahwlan.gateway and .dns = your gateway, bat0 gw_mode off, then a network
 * reload. Phones on your nodes still get the node as router (DHCP), so they follow. Old values are saved on this phone
 * for Undo. Excluded nodes are never touched.
 */
final class MeshMyGateway {
    static final String KEY_B = "myGwUndo_", KEY_A = "myGwUndoA";
    private final MeshCtlActivity a;

    MeshMyGateway(MeshCtlActivity a) {
        this.a = a;
    }

    SharedPreferences sp() {
        return App.prefs(a);
    }

    Ubus login(MeshCtlActivity.Node n, String host) throws IOException {
        Ubus u = new Ubus(host, 8000);
        String user = n.pass != null ? n.user : a.user;
        String pw = n.pass != null ? n.pass : a.pass;
        if (pw == null) throw new IOException("No login");
        u.login(user == null || user.length() == 0 ? "root" : user, pw);
        return u;
    }

    // ---- set up ----

    void start(final List<MeshCtlActivity.Node> nodes) {
        if (a.busy) return;
        final List<MeshCtlActivity.Node> mine = new ArrayList<MeshCtlActivity.Node>();
        for (MeshCtlActivity.Node n : nodes) if (n.ip.length() > 0 && !a.notMine(n)) mine.add(n);
        if (mine.isEmpty()) {
            a.toast("Scan first: no included nodes with an address (Excluded nodes are never changed)");
            return;
        }
        float d = a.getResources().getDisplayMetrics().density;
        int p = (int) (20 * d);
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(p, p / 2, p, 0);
        TextView warn = new TextView(a);
        warn.setText("(testing) Point only your own nodes at your own gateway, so you can join someone else's mesh without "
                + "touching their gateway.\n\n⚠ Don't reconfigure a gateway someone else runs. Mark every node that isn't yours "
                + "Exclude first (Excluded nodes are never changed and aren't listed below).\n\nYour gateway (one of your nodes, "
                + "with the internet uplink):");
        box.addView(warn);
        final Spinner gwSp = new Spinner(a);
        List<String> names = new ArrayList<String>();
        for (MeshCtlActivity.Node n : mine) names.add(n.label() + " · " + n.ip);
        gwSp.setAdapter(new ArrayAdapter<String>(a, android.R.layout.simple_spinner_dropdown_item, names));
        int gi = 0;
        for (int i = 0; i < mine.size(); i++) if (mine.get(i).gateway) gi = i;
        gwSp.setSelection(gi);
        box.addView(gwSp);
        final CheckBox stepA = new CheckBox(a);
        stepA.setText("Step A: give my gateway its own mesh address (restarts it)");
        box.addView(stepA);
        final EditText newIp = new EditText(a);
        newIp.setSingleLine(true);
        newIp.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        newIp.setText("10.41.0.2");
        newIp.setHint("e.g. 10.41.0.2 (not 10.41.0.1, the usual gateway)");
        box.addView(newIp);
        final CheckBox hide = new CheckBox(a);
        hide.setText("Keep other people's nodes off my gateway (batman gw_mode off on it)");
        hide.setChecked(true);
        box.addView(hide);
        TextView t2 = new TextView(a);
        t2.setText("\nStep B: point these nodes at my gateway (gateway + DNS, batman gw_mode off):");
        box.addView(t2);
        final List<CheckBox> ticks = new ArrayList<CheckBox>();
        for (MeshCtlActivity.Node n : mine) {
            CheckBox c = new CheckBox(a);
            c.setText(n.label() + " · " + n.ip);
            c.setChecked(n.selected);
            ticks.add(c);
            box.addView(c);
        }
        final CheckBox each = new CheckBox(a);
        each.setText("Ask me before each node (Send / Skip / Stop)");
        each.setChecked(true);
        box.addView(each);
        TextView t3 = new TextView(a);
        t3.setTextSize(13);
        t3.setText("Each node's old settings are saved on this phone (More > Undo Use my gateway). A node pointed at your gateway "
                + "no longer follows the mesh's own gateway, even if yours goes down.");
        box.addView(t3);
        ScrollView sv = new ScrollView(a);
        sv.addView(box);
        final AlertDialog dlg = new AlertDialog.Builder(a).setTitle("Use my gateway (testing)").setView(sv)
                .setPositiveButton("Next", null).setNegativeButton("Cancel", null).create();
        dlg.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override
            public void onShow(DialogInterface di) {
                dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new android.view.View.OnClickListener() {
                    @Override
                    public void onClick(android.view.View v) {
                        final MeshCtlActivity.Node gw = mine.get(gwSp.getSelectedItemPosition());
                        final String target = stepA.isChecked() ? newIp.getText().toString().trim() : gw.ip;
                        try {
                            int ip = MeshIpRange.ip(target);
                            if (stepA.isChecked() && !MeshIpRange.privateNet(ip, -1)) throw new IllegalArgumentException();
                        } catch (RuntimeException e) {
                            a.toast("That is not an address like 10.41.0.2");
                            return;
                        }
                        final List<MeshCtlActivity.Node> todo = new ArrayList<MeshCtlActivity.Node>();
                        for (int i = 0; i < mine.size(); i++) if (ticks.get(i).isChecked() && mine.get(i) != gw) todo.add(mine.get(i));
                        if (todo.isEmpty() && !stepA.isChecked()) {
                            a.toast("Tick at least one node (other than the gateway)");
                            return;
                        }
                        dlg.dismiss();
                        confirm(gw, stepA.isChecked() ? target : null, hide.isChecked(), target, todo, each.isChecked());
                    }
                });
            }
        });
        dlg.show();
    }

    private void confirm(final MeshCtlActivity.Node gw, final String gwNewIp, final boolean hide, final String target,
                         final List<MeshCtlActivity.Node> todo, final boolean ask) {
        StringBuilder m = new StringBuilder();
        if (gwNewIp != null) m.append("Step A: ").append(gw.label()).append(" ").append(gw.ip).append(" → ").append(gwNewIp)
                .append(hide ? ", gw_mode off" : "").append(", then it restarts (about 3 minutes with the settle wait).\n\n");
        else if (hide) m.append("Step A: ").append(gw.label()).append(" keeps ").append(gw.ip).append("; gw_mode off on it.\n\n");
        m.append("Step B: gateway and DNS ").append(target).append(", gw_mode off, on:\n");
        for (int i = 0; i < todo.size(); i++) m.append(i + 1).append(". ").append(todo.get(i).label()).append('\n');
        m.append("\n⚠ Only nodes you run. Each node's network reloads (its links blink for a few seconds).");
        new AlertDialog.Builder(a).setTitle("Use my gateway?").setMessage(m.toString())
                .setPositiveButton("Start", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface di, int w) {
                        a.setBusy(true);
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    doRun(gw, gwNewIp, hide, target, todo, ask);
                                } finally {
                                    a.setBusy(false);
                                    a.refresh();
                                }
                            }
                        }, "omt-mygw").start();
                    }
                }).setNegativeButton("Cancel", null).show();
    }

    static String batSection(JSONObject net) {
        if (net.optJSONObject("bat0") != null) return "bat0";
        for (Iterator<String> it = net.keys(); it.hasNext(); ) {
            String k = it.next();
            JSONObject o = net.optJSONObject(k);
            if (o != null && "batadv".equals(o.optString("proto"))) return k;
        }
        return null;
    }

    static JSONObject uciNetwork(Ubus u) throws Exception {
        JSONObject v = u.call("uci", "get", new JSONObject().put("config", "network")).optJSONObject("values");
        if (v == null || v.optJSONObject("ahwlan") == null) throw new IOException("no mesh interface (ahwlan) on this node");
        return v;
    }

    static Object opt(JSONObject sec, String k) {
        return sec == null || !sec.has(k) ? JSONObject.NULL : sec.opt(k);
    }

    /** Sets (or, for null, deletes) options, commits network. */
    static void put(Ubus u, String section, String opt, Object val) throws Exception {
        if (val == null || val == JSONObject.NULL) {
            try {
                u.call("uci", "delete", new JSONObject().put("config", "network").put("section", section).put("option", opt));
            } catch (Ubus.UbusException e) {
                if (e.denied() || e.loginFailed()) throw e; // "not found" is fine
            }
        } else {
            u.call("uci", "set", new JSONObject().put("config", "network").put("section", section).put("values", new JSONObject().put(opt, val)));
        }
    }

    static void commitReload(Ubus u) throws Exception {
        u.call("uci", "commit", new JSONObject().put("config", "network"));
        try {
            u.call("network", "reload", new JSONObject());
        } catch (Ubus.UbusException e) {
            if (!e.noAnswer()) throw e; // no answer: the link blinked as it reloaded
        }
    }

    private void doRun(MeshCtlActivity.Node gw, String gwNewIp, boolean hide, String target, List<MeshCtlActivity.Node> todo, boolean ask) {
        // Step B first (the gateway's old address still answers), Step A last.
        int done = 0;
        for (int i = 0; i < todo.size(); i++) {
            MeshCtlActivity.Node n = todo.get(i);
            if (ask) {
                int ans = a.ask(n.label() + " (" + (i + 1) + " of " + todo.size() + ")", "Point " + n.label() + " (" + n.ip + ") at "
                        + target + " (gateway + DNS) and turn its batman gateway selection off?\n\n" + done + " node(s) done so far.",
                        "Send", "Skip it", "Stop here");
                if (ans == 1) continue;
                if (ans == 2) break;
            }
            while (true) {
                a.setStatus("Use my gateway: " + n.label() + "…");
                try {
                    pointAt(n, target);
                    done++;
                    break;
                } catch (Exception e) {
                    int ans = a.ask(n.label() + ": not changed", e.getMessage(), "Retry", "Skip it", "Stop here");
                    if (ans == 0) continue;
                    if (ans == 2) i = todo.size();
                    break;
                }
            }
        }
        String aRes = "";
        if (gwNewIp != null || hide) {
            int ans = ask ? a.ask("Step A: " + gw.label(), (gwNewIp != null ? gw.label() + " gets " + gwNewIp + " and restarts. " : "")
                    + (hide ? "Its batman gateway mode goes off, so other people's nodes don't pick it." : ""), "Send", "Skip it", "Stop here") : 0;
            if (ans == 0) {
                try {
                    aRes = stepA(gw, gwNewIp, hide);
                } catch (Exception e) {
                    aRes = " Step A failed: " + e.getMessage();
                }
            }
        }
        a.setStatus("Use my gateway: " + done + " node(s) pointed at " + target + "." + aRes + " Undo: More > Undo Use my gateway.");
    }

    private void pointAt(MeshCtlActivity.Node n, String target) throws Exception {
        pointAt(n, target, true);
    }

    /** Gateway + DNS of the node's mesh interface = target (backup first); gwOff also turns batman's gateway choice off. */
    void pointAt(MeshCtlActivity.Node n, String target, boolean gwOff) throws Exception {
        Ubus u = login(n, n.ip);
        try {
            JSONObject net = uciNetwork(u);
            String bat = batSection(net);
            JSONObject ah = net.optJSONObject("ahwlan"), bs = bat == null ? null : net.optJSONObject(bat);
            if (!sp().contains(KEY_B + n.ip)) { // keep the first backup (Undo goes back to the original)
                JSONObject b = new JSONObject().put("gateway", opt(ah, "gateway")).put("dns", opt(ah, "dns"))
                        .put("bat", bat == null ? JSONObject.NULL : bat).put("gw_mode", opt(bs, "gw_mode"));
                sp().edit().putString(KEY_B + n.ip, b.toString()).commit();
            }
            put(u, "ahwlan", "gateway", target);
            put(u, "ahwlan", "dns", target);
            if (bat != null && gwOff) put(u, bat, "gw_mode", "off");
            JSONObject back = uciNetwork(u).optJSONObject("ahwlan");
            if (!target.equals(back.optString("gateway"))) throw new IOException("the gateway reads back as " + back.optString("gateway"));
            commitReload(u);
            DebugLog.i("Use my gateway: " + n.label() + " -> " + target + " (backup saved)");
        } finally {
            u.logout();
        }
    }

    private String stepA(MeshCtlActivity.Node gw, String newIp, boolean hide) throws Exception {
        Ubus u = login(gw, gw.ip);
        try {
            JSONObject net = uciNetwork(u);
            String bat = batSection(net);
            JSONObject ah = net.optJSONObject("ahwlan"), bs = bat == null ? null : net.optJSONObject(bat);
            JSONObject b = new JSONObject().put("host", newIp != null ? newIp : gw.ip).put("ipaddr", opt(ah, "ipaddr"))
                    .put("bat", bat == null ? JSONObject.NULL : bat).put("gw_mode", opt(bs, "gw_mode"));
            if (!sp().contains(KEY_A)) sp().edit().putString(KEY_A, b.toString()).commit();
            if (newIp != null) put(u, "ahwlan", "ipaddr", newIp);
            if (hide && bat != null) put(u, bat, "gw_mode", "off");
            u.call("uci", "commit", new JSONObject().put("config", "network"));
            if (newIp == null) {
                commitReload(u);
                return " Step A: gw_mode off on " + gw.label() + ".";
            }
            try {
                u.call("system", "reboot", new JSONObject());
            } catch (Ubus.UbusException e) {
                if (!e.noAnswer()) throw e;
            }
        } finally {
            u.logout();
        }
        for (int s = 120 + MeshCtlActivity.SETTLE_S; s > 0; s--) {
            a.setStatus("Step A: " + gw.label() + " restarting as " + newIp + ". Waiting " + s + " s…");
            MeshCtlActivity.sleep(1000);
        }
        boolean up = OmApi.answers(newIp, 5000);
        gw.ip = newIp;
        a.saveNodes();
        return up ? " Step A: " + gw.label() + " is back at " + newIp + "." : " Step A: " + gw.label() + " not answering at " + newIp + " yet.";
    }

    // ---- undo ----

    void undo(final List<MeshCtlActivity.Node> nodes) {
        if (a.busy) return;
        final List<MeshCtlActivity.Node> todo = new ArrayList<MeshCtlActivity.Node>();
        for (MeshCtlActivity.Node n : nodes) if (n.ip.length() > 0 && !a.notMine(n) && sp().contains(KEY_B + n.ip)) todo.add(n);
        final String aSaved = sp().getString(KEY_A, null);
        if (todo.isEmpty() && aSaved == null) {
            a.toast("Nothing to undo: no Use my gateway backups on this phone");
            return;
        }
        StringBuilder m = new StringBuilder("Put back, node by node (Send / Skip / Stop):\n");
        for (MeshCtlActivity.Node n : todo) m.append("• ").append(n.label()).append('\n');
        if (aSaved != null) m.append("• the gateway's old address / gateway mode (it restarts)\n");
        new AlertDialog.Builder(a).setTitle("Undo Use my gateway").setMessage(m.toString())
                .setPositiveButton("Start", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface di, int w) {
                        a.setBusy(true);
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    doUndo(nodes, todo, aSaved);
                                } finally {
                                    a.setBusy(false);
                                    a.refresh();
                                }
                            }
                        }, "omt-mygw-undo").start();
                    }
                }).setNegativeButton("Cancel", null).show();
    }

    private void doUndo(List<MeshCtlActivity.Node> nodes, List<MeshCtlActivity.Node> todo, String aSaved) {
        int done = 0;
        for (MeshCtlActivity.Node n : todo) {
            int ans = a.ask("Undo on " + n.label() + "?", "Put back " + n.label() + "'s gateway, DNS and gateway mode?", "Send", "Skip it", "Stop here");
            if (ans == 1) continue;
            if (ans == 2) return;
            Ubus u = null;
            try {
                JSONObject b = new JSONObject(sp().getString(KEY_B + n.ip, "{}"));
                u = login(n, n.ip);
                put(u, "ahwlan", "gateway", b.opt("gateway"));
                put(u, "ahwlan", "dns", b.opt("dns"));
                if (b.optString("bat", "").length() > 0 && b.opt("bat") != JSONObject.NULL) put(u, b.getString("bat"), "gw_mode", b.opt("gw_mode"));
                commitReload(u);
                sp().edit().remove(KEY_B + n.ip).commit();
                done++;
            } catch (Exception e) {
                a.ask(n.label() + ": not put back", e.getMessage() + "\n\nIts backup is kept on this phone.", "OK");
            } finally {
                if (u != null) u.logout();
            }
        }
        String aRes = "";
        if (aSaved != null) {
            try {
                JSONObject b = new JSONObject(aSaved);
                String host = b.getString("host");
                int ans = a.ask("Undo Step A?", "Put the gateway at " + host + " back to " + b.opt("ipaddr") + " (gateway mode as before) and restart it?",
                        "Send", "Skip it", "Stop here");
                if (ans == 0) {
                    MeshCtlActivity.Node gw = null;
                    for (MeshCtlActivity.Node n : nodes) if (host.equals(n.ip)) gw = n;
                    if (gw == null) {
                        gw = new MeshCtlActivity.Node();
                        gw.ip = host;
                    }
                    Ubus u = login(gw, host);
                    try {
                        if (b.opt("ipaddr") != JSONObject.NULL) put(u, "ahwlan", "ipaddr", b.opt("ipaddr"));
                        if (b.opt("bat") != JSONObject.NULL) put(u, b.getString("bat"), "gw_mode", b.opt("gw_mode"));
                        u.call("uci", "commit", new JSONObject().put("config", "network"));
                        try {
                            u.call("system", "reboot", new JSONObject());
                        } catch (Ubus.UbusException e) {
                            if (!e.noAnswer()) throw e;
                        }
                    } finally {
                        u.logout();
                    }
                    sp().edit().remove(KEY_A).commit();
                    if (b.opt("ipaddr") != JSONObject.NULL) {
                        gw.ip = b.getString("ipaddr");
                        a.saveNodes();
                    }
                    aRes = " The gateway is restarting at its old address.";
                }
            } catch (Exception e) {
                aRes = " Gateway undo failed: " + e.getMessage();
            }
        }
        a.setStatus("Use my gateway undone on " + done + " node(s)." + aRes);
    }
}
