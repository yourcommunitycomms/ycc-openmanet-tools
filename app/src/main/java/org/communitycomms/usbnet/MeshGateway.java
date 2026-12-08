// SPDX-License-Identifier: Apache-2.0
package org.communitycomms.usbnet;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Change the mesh: the "gateway option" (DHCP router option 3, see {@link DhcpGw}) on one node or on every node,
 * node by node (Send / Skip / Stop), with Undo from the backups saved on this phone. The same backups as My node, so
 * Undo works from either page. Uses the node's LuCI ubus API (uci + dnsmasq restart); DHCP is never turned off.
 */
final class MeshGateway {
    private final MeshCtlActivity a;

    MeshGateway(MeshCtlActivity a) {
        this.a = a;
    }

    private SharedPreferences sp() {
        return App.prefs(a);
    }

    private Ubus login(MeshCtlActivity.Node n) throws IOException {
        Ubus u = new Ubus(n.ip, 8000);
        String user = n.pass != null ? n.user : a.user;
        String pw = n.pass != null ? n.pass : a.pass;
        if (pw == null) throw new IOException("No login");
        u.login(user == null || user.length() == 0 ? "root" : user, pw);
        return u;
    }

    /** Reads the node's gateway option into n.gw (failures leave a short note: nothing depends on it). */
    void read(MeshCtlActivity.Node n) {
        if (n.ip.length() == 0) return;
        Ubus u = null;
        try {
            u = login(n);
            DhcpGw.State s = DhcpGw.read(u);
            n.gw = s.text() + (sp().contains(DhcpGw.undoKey(n.ip)) ? " (Undo saved)" : "");
            n.gwOff = s.section != null && !s.ignore && s.gwOff();
        } catch (Exception e) {
            n.gw = "not read (" + e.getMessage() + ")";
        } finally {
            if (u != null) u.logout();
        }
    }

    /** The per-node toggle from the node's menu. */
    void toggle(final MeshCtlActivity.Node n) {
        if (a.busy || n.ip.length() == 0 || a.notMine(n)) return;
        final boolean off = !n.gwOff;
        final CheckBox dns = new CheckBox(a);
        dns.setText("Also don't give out DNS (option 6)");
        TextView t = new TextView(a);
        t.setText((off ? n.label() + " stops telling phones to use it as their router (option 3). DHCP stays on.\n\n" + DhcpGw.HELP
                : n.label() + " gives out its gateway (and DNS) again (normal).")
                + "\n\nIts DHCP service restarts. The settings as they are now are saved on this phone for Undo.");
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = (int) (20 * a.getResources().getDisplayMetrics().density);
        box.setPadding(p, p / 2, p, 0);
        box.addView(t);
        if (off) box.addView(dns);
        ScrollView sv = new ScrollView(a);
        sv.addView(box);
        new AlertDialog.Builder(a).setTitle(off ? DhcpGw.LABEL + "?" : "Give out the gateway again?").setView(sv)
                .setPositiveButton(off ? "Don't give it out" : "Give it out", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        final boolean dnsOff = off && dns.isChecked();
                        a.setBusy(true);
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    applyOne(n, off, dnsOff);
                                    a.setStatus(n.label() + ": " + n.gw);
                                } catch (Exception e) {
                                    a.setStatus(n.label() + ": not changed (" + e.getMessage() + ")");
                                } finally {
                                    a.setBusy(false);
                                    a.refresh();
                                }
                            }
                        }, "omt-gw").start();
                    }
                })
                .setNeutralButton(sp().contains(DhcpGw.undoKey(n.ip)) ? "Undo" : null, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        runUndo(java.util.Collections.singletonList(n), false);
                    }
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void applyOne(MeshCtlActivity.Node n, boolean off, boolean dnsOff) throws Exception {
        Ubus u = login(n);
        try {
            DhcpGw.State s = DhcpGw.apply(sp(), u, n.ip, off, dnsOff);
            n.gw = s.text() + " (Undo saved)";
            n.gwOff = s.gwOff();
        } finally {
            u.logout();
        }
    }

    /** More > Gateway option on all nodes. */
    void all(final List<MeshCtlActivity.Node> nodes) {
        if (a.busy) return;
        final List<MeshCtlActivity.Node> todo = todo(nodes);
        if (todo.isEmpty()) {
            a.toast("Scan first: no nodes with an address");
            return;
        }
        float d = a.getResources().getDisplayMetrics().density;
        int p = (int) (20 * d);
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(p, p / 2, p, 0);
        TextView t = new TextView(a);
        t.setText(DhcpGw.HELP + "\n\nNodes, in order (left-out nodes are skipped):\n" + names(todo));
        box.addView(t);
        final RadioGroup g = new RadioGroup(a);
        final RadioButton off = new RadioButton(a);
        off.setText(DhcpGw.LABEL);
        off.setId(1);
        final RadioButton on = new RadioButton(a);
        on.setText("Give out the gateway (normal)");
        on.setId(2);
        g.addView(off);
        g.addView(on);
        g.check(1);
        box.addView(g);
        final CheckBox dns = new CheckBox(a);
        dns.setText("Also don't give out DNS (option 6)");
        box.addView(dns);
        final CheckBox each = new CheckBox(a);
        each.setText("Ask me before each node");
        each.setChecked(true);
        box.addView(each);
        TextView w = new TextView(a);
        w.setText("Each node's settings are saved on this phone first (Undo on all nodes puts them back). Each node's DHCP service "
                + "restarts; phones pick the change up when they renew their address.");
        w.setTextSize(13);
        box.addView(w);
        ScrollView sv = new ScrollView(a);
        sv.addView(box);
        new AlertDialog.Builder(a).setTitle("Gateway option on all nodes").setView(sv)
                .setPositiveButton("Start", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface di, int which) {
                        final boolean gwOff = g.getCheckedRadioButtonId() == 1;
                        final boolean dnsOff = gwOff && dns.isChecked();
                        final boolean ask = each.isChecked();
                        a.setBusy(true);
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    runAll(todo, gwOff, dnsOff, ask);
                                } finally {
                                    a.setBusy(false);
                                    a.refresh();
                                }
                            }
                        }, "omt-gw-all").start();
                    }
                }).setNegativeButton("Cancel", null).show();
    }

    private void runAll(List<MeshCtlActivity.Node> todo, boolean gwOff, boolean dnsOff, boolean ask) {
        int done = 0, skipped = 0, failed = 0;
        String what = gwOff ? "stop giving out the gateway" + (dnsOff ? " and DNS" : "") : "give out the gateway again";
        for (int i = 0; i < todo.size(); i++) {
            MeshCtlActivity.Node n = todo.get(i);
            if (ask) {
                int ans = a.ask(n.label() + " (" + (i + 1) + " of " + todo.size() + ")", n.label() + " will " + what + "."
                        + (n.gw.length() > 0 ? "\n\nNow: " + n.gw : "") + "\n\n" + done + " node(s) changed so far.", "Send", "Skip it", "Stop here");
                if (ans == 1) {
                    skipped++;
                    continue;
                }
                if (ans == 2) break;
            }
            while (true) {
                a.setStatus("Gateway option: " + n.label() + " (" + (i + 1) + " of " + todo.size() + ")…");
                try {
                    applyOne(n, gwOff, dnsOff);
                    done++;
                    break;
                } catch (Exception e) {
                    int ans = a.ask(n.label() + ": not changed", e.getMessage(), "Retry", "Skip it", "Stop here");
                    if (ans == 0) continue;
                    failed++;
                    if (ans == 2) i = todo.size();
                    break;
                }
            }
            a.refresh();
        }
        a.setStatus("Gateway option: " + done + " node(s) changed, " + skipped + " skipped, " + failed + " not changed."
                + (done > 0 ? " Undo: More > Undo the gateway option." : ""));
    }

    /** More > Undo the gateway option (every node with a backup on this phone). */
    void undoAll(List<MeshCtlActivity.Node> nodes) {
        if (a.busy) return;
        List<MeshCtlActivity.Node> todo = new ArrayList<MeshCtlActivity.Node>();
        for (MeshCtlActivity.Node n : nodes) if (n.ip.length() > 0 && !a.notMine(n) && sp().contains(DhcpGw.undoKey(n.ip))) todo.add(n);
        if (todo.isEmpty()) {
            a.toast("Nothing to undo: no gateway option backups on this phone for these nodes");
            return;
        }
        runUndo(todo, true);
    }

    private void runUndo(final List<MeshCtlActivity.Node> todo, final boolean ask) {
        a.setBusy(true);
        new Thread(new Runnable() {
            @Override
            public void run() {
                int done = 0;
                try {
                    for (int i = 0; i < todo.size(); i++) {
                        MeshCtlActivity.Node n = todo.get(i);
                        if (ask) {
                            int ans = a.ask("Undo on " + n.label() + "?", "Put " + n.label() + "'s DHCP options back to "
                                    + sp().getString(DhcpGw.undoKey(n.ip), "") + "?", "Send", "Skip it", "Stop here");
                            if (ans == 1) continue;
                            if (ans == 2) break;
                        }
                        a.setStatus("Undo gateway option: " + n.label() + "…");
                        Ubus u = null;
                        try {
                            u = login(n);
                            DhcpGw.undo(sp(), u, n.ip);
                            done++;
                        } catch (Exception e) {
                            a.ask(n.label() + ": not put back", e.getMessage() + "\n\nIts backup is kept on this phone.", "OK");
                        } finally {
                            if (u != null) u.logout();
                        }
                        read(n);
                        a.refresh();
                    }
                    a.setStatus("Gateway option put back on " + done + " node(s).");
                } finally {
                    a.setBusy(false);
                    a.refresh();
                }
            }
        }, "omt-gw-undo").start();
    }

    private List<MeshCtlActivity.Node> todo(List<MeshCtlActivity.Node> nodes) {
        List<MeshCtlActivity.Node> l = new ArrayList<MeshCtlActivity.Node>();
        for (MeshCtlActivity.Node n : nodes) if (n.selected && n.ip.length() > 0 && !a.notMine(n)) l.add(n);
        return l;
    }

    private static String names(List<MeshCtlActivity.Node> l) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < l.size(); i++)
            s.append(i + 1).append(". ").append(l.get(i).label()).append(l.get(i).gw.length() > 0 ? " – " + l.get(i).gw : "").append('\n');
        return s.toString();
    }
}
