// SPDX-License-Identifier: Apache-2.0
package org.communitycomms.usbnet;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Gateway wizard (testing): moves the mesh's gateway off 10.41.0.1 to an address of your choice, step by step, on a
 * page of its own inside Change the mesh (← / Back go back a step or to the node list).
 * 1 Find the gateway and its address. 2 Pick a free address (Test). 3 Apply: backup, write, restart, wait, find it.
 * 4 Advertise it or not (batman gw_mode server). 5 Point the other included nodes' gateway / DNS at it, node by node.
 * Backups are the same as "Use my gateway" (More > Undo Use my gateway puts everything back). Excluded nodes never change.
 */
final class MeshGwWizard {
    private static final int STEPS = 5;
    private final MeshCtlActivity a;
    private final MeshMyGateway g;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final float d;
    private final LinearLayout root, body;
    private final TextView head;
    private final Button back, next;
    private int step = 1;
    private boolean skipped; // Step 1 "already off .1": Steps 2-3 skipped
    private volatile boolean running;
    private final List<MeshCtlActivity.Node> mine = new ArrayList<MeshCtlActivity.Node>();
    private MeshCtlActivity.Node gw;
    private String oldIp, newIp, freeIp;
    private boolean applied; // Step 3 found the gateway at its new address
    private boolean advertising = true;

    MeshGwWizard(MeshCtlActivity a, MeshMyGateway g, List<MeshCtlActivity.Node> nodes) {
        this.a = a;
        this.g = g;
        d = a.getResources().getDisplayMetrics().density;
        for (MeshCtlActivity.Node n : nodes) if (n.ip.length() > 0 && !a.notMine(n)) mine.add(n);
        root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = (int) (12 * d);
        root.setPadding(p, p, p, p);
        head = new TextView(a);
        head.setTextSize(18);
        head.setTypeface(null, Typeface.BOLD);
        root.addView(head);
        TextView t = small("(testing) Changes your own nodes only. Excluded nodes are never changed. Undo: More > Undo Use my gateway.");
        root.addView(t);
        body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(0, (int) (8 * d), 0, (int) (8 * d));
        ScrollView sv = new ScrollView(a);
        sv.addView(body);
        root.addView(sv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        LinearLayout nav = new LinearLayout(a);
        back = new Button(a);
        back.setAllCaps(false);
        next = new Button(a);
        next.setAllCaps(false);
        nav.addView(back, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        nav.addView(next, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        root.addView(nav);
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                goBack();
            }
        });
        show(1);
    }

    View view() {
        return root;
    }

    /** ← / Back: one step back; true when the wizard should close. */
    boolean goBack() {
        if (running) {
            a.toast("Wait for this step to finish");
            return false;
        }
        if (step == 1) {
            a.closePage();
            return true;
        }
        if (step == 4) show(skipped ? 1 : applied ? 1 : 3);
        else show(step - 1);
        return false;
    }

    boolean busy() {
        return running;
    }

    // ---------------------------------------------------------------- steps

    private void show(int s) {
        step = s;
        body.removeAllViews();
        next.setEnabled(true);
        back.setEnabled(true);
        back.setText(s == 1 ? "← Close" : "← Back");
        String[] titles = {"", "Find the gateway", "Pick a free address", "Move it", "Advertise it?", "Point your other nodes at it"};
        head.setText("Gateway wizard · Step " + s + " of " + STEPS + ": " + titles[s]);
        if (s == 1) step1();
        else if (s == 2) step2();
        else if (s == 3) step3();
        else if (s == 4) step4();
        else step5();
    }

    private void step1() {
        if (mine.isEmpty()) {
            body.addView(text("Scan first (on the node list): no included node with an address was found."));
            next.setEnabled(false);
            return;
        }
        body.addView(text("Which node is the gateway (the one with the internet uplink)?"));
        final Spinner sp = new Spinner(a);
        List<String> names = new ArrayList<String>();
        int gi = -1;
        for (int i = 0; i < mine.size(); i++) {
            MeshCtlActivity.Node n = mine.get(i);
            names.add(n.label() + " · " + n.ip + (n.gateway ? " · gateway" : ""));
            if (gi < 0 && n.gateway) gi = i;
            if (gi < 0 && n.ip.endsWith(".0.1")) gi = i;
        }
        sp.setAdapter(new ArrayAdapter<String>(a, android.R.layout.simple_spinner_dropdown_item, names));
        if (gw != null && mine.indexOf(gw) >= 0) sp.setSelection(mine.indexOf(gw));
        else if (gi >= 0) sp.setSelection(gi);
        body.addView(sp);
        final TextView info = text("");
        body.addView(info);
        final Button skip = button("Skip, it's already off .1");
        body.addView(skip);
        AdapterView.OnItemSelectedListener l = new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                gw = mine.get(pos);
                oldIp = gw.ip;
                boolean onOne = oldIp.endsWith(".1") && oldIp.split("\\.").length == 4;
                info.setText(gw.label() + " is at " + oldIp + (gw.gateway ? " (the mesh layout marks it as the gateway)" : "") + ".\n\n"
                        + (onOne ? "It is on .1: Next moves it to a free address (Steps 2 and 3)."
                        : "It is already off .1. Tap Skip to keep " + oldIp + " and go to Step 4, or Next to move it again."));
                skip.setVisibility(onOne ? View.GONE : View.VISIBLE);
            }

            @Override
            public void onNothingSelected(AdapterView<?> p) {
            }
        };
        sp.setOnItemSelectedListener(l);
        l.onItemSelected(sp, null, sp.getSelectedItemPosition(), 0);
        skip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                skipped = true;
                newIp = oldIp;
                show(4);
            }
        });
        next.setText("Next →");
        next.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                skipped = false;
                applied = false;
                show(2);
            }
        });
    }

    private void step2() {
        body.addView(text("New address for " + gw.label() + " (now " + oldIp + "). It must be in the mesh range and not used by anything."));
        final EditText ip = new EditText(a);
        ip.setSingleLine(true);
        ip.setInputType(InputType.TYPE_CLASS_PHONE);
        ip.setText(newIp != null && !newIp.equals(oldIp) ? newIp : App.prefs(a).getString("wizNewIp", "10.41.0.22"));
        body.addView(ip);
        final Button test = button("Test (is it free?)");
        body.addView(test);
        final TextView res = text("Tap Test: nothing may answer at the address.");
        body.addView(res);
        body.addView(small("Test tries the address on web and SSH and checks it against the scanned nodes. Apps can't send a real ping, "
                + "so a silent device (a phone that answers nothing) could still be there: pick one outside the DHCP range (e.g. .2 to .99)."));
        next.setText("Next →");
        next.setEnabled(freeIp != null && freeIp.equals(ip.getText().toString().trim()));
        ip.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int st, int c, int af) {
            }

            @Override
            public void onTextChanged(CharSequence s, int st, int b, int c) {
            }

            @Override
            public void afterTextChanged(android.text.Editable e) {
                next.setEnabled(freeIp != null && freeIp.equals(e.toString().trim()));
            }
        });
        test.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final String t = ip.getText().toString().trim();
                String bad = check(t);
                if (bad != null) {
                    res.setText("✗ " + bad);
                    return;
                }
                res.setText("Testing " + t + "…");
                test.setEnabled(false);
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        final int port = NodeNet.answers(a, t);
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                test.setEnabled(true);
                                if (port == 0) {
                                    freeIp = t;
                                    res.setText("✓ " + t + " is free (nothing answered). Next →");
                                } else {
                                    freeIp = null;
                                    res.setText("✗ Something answers at " + t + " (port " + port + "). Pick another address.");
                                }
                                next.setEnabled(freeIp != null && freeIp.equals(ip.getText().toString().trim()));
                            }
                        });
                    }
                }, "omt-wiz-test").start();
            }
        });
        next.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                newIp = freeIp;
                App.prefs(a).edit().putString("wizNewIp", newIp).apply();
                show(3);
            }
        });
    }

    /** Why the address can't be used, or null. */
    private String check(String t) {
        int ip;
        try {
            ip = MeshIpRange.ip(t);
        } catch (RuntimeException e) {
            return "That is not an address like 10.41.0.22.";
        }
        String[] o = t.split("\\."), p = oldIp.split("\\.");
        if (!o[0].equals(p[0]) || !o[1].equals(p[1])) return "Keep it in the mesh range " + p[0] + "." + p[1] + ".x.y.";
        int last = ip & 0xff;
        if (last == 0 || last == 255) return "The last number can't be 0 or 255.";
        if (t.equals(oldIp)) return "That is where it is now.";
        for (MeshCtlActivity.Node n : a.nodeList()) if (t.equals(n.ip)) return t + " is " + n.label() + "'s address.";
        return null;
    }

    private TextView log;
    private Button retry, connect;
    private int failedAt; // 0 none, 1 before the restart, 2 the search after it

    private void step3() {
        body.addView(text(gw.label() + ": " + oldIp + " → " + newIp + "\n\n1. Save its settings on this phone (for Undo)\n2. Write the new address\n"
                + "3. Restart it\n4. Wait " + MeshCtlActivity.SETTLE_S + " s for it and the mesh to settle\n5. Find it at " + newIp + "\n\n"
                + "⚠ If this phone reaches the mesh through " + gw.label() + " (its Wi-Fi or USB), the link drops while it restarts: "
                + "reconnect, then tap Connect."));
        final Button start = button("Start");
        body.addView(start);
        log = text("");
        body.addView(log);
        LinearLayout r = new LinearLayout(a);
        retry = button("Retry");
        connect = button("Connect");
        r.addView(retry, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        r.addView(connect, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        body.addView(r);
        retry.setVisibility(View.GONE);
        connect.setVisibility(View.GONE);
        next.setText("Next →");
        next.setEnabled(applied);
        start.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                new AlertDialog.Builder(a).setTitle("Move the gateway?")
                        .setMessage(gw.label() + " gets " + newIp + " and restarts. Devices that use " + oldIp + " lose the internet until "
                                + "they follow (Steps 4 and 5).\n\nOnly do this on a gateway you run.")
                        .setPositiveButton("Move it", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface di, int w) {
                                start.setEnabled(false);
                                apply(true);
                            }
                        }).setNegativeButton("Cancel", null).show();
            }
        });
        retry.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                apply(failedAt == 1);
            }
        });
        connect.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                apply(false);
            }
        });
        next.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                show(4);
            }
        });
    }

    private void line(final String s) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (log == null) return;
                CharSequence c = log.getText();
                log.setText(c.length() == 0 ? s : c + "\n" + s);
            }
        });
    }

    /** Replaces the last line (for a countdown). */
    private void lastLine(final String s) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (log == null) return;
                String c = log.getText().toString();
                int i = c.lastIndexOf('\n');
                log.setText(i < 0 ? s : c.substring(0, i + 1) + s);
            }
        });
    }

    private void setRun(final boolean r) {
        running = r;
        a.setBusy(r);
        ui.post(new Runnable() {
            @Override
            public void run() {
                back.setEnabled(!r);
                if (r) {
                    retry.setVisibility(View.GONE);
                    connect.setVisibility(View.GONE);
                }
            }
        });
    }

    /** whole: backup + write + restart + wait + find; else only the search at the new address (Connect / Retry). */
    private void apply(final boolean whole) {
        setRun(true);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (whole) {
                        failedAt = 1;
                        Ubus u = null;
                        try {
                            u = g.login(gw, oldIp);
                            JSONObject net = MeshMyGateway.uciNetwork(u);
                            String bat = MeshMyGateway.batSection(net);
                            JSONObject ah = net.optJSONObject("ahwlan"), bs = bat == null ? null : net.optJSONObject(bat);
                            JSONObject b = new JSONObject().put("host", newIp).put("ipaddr", MeshMyGateway.opt(ah, "ipaddr"))
                                    .put("bat", bat == null ? JSONObject.NULL : bat).put("gw_mode", MeshMyGateway.opt(bs, "gw_mode"));
                            if (!g.sp().contains(MeshMyGateway.KEY_A)) g.sp().edit().putString(MeshMyGateway.KEY_A, b.toString()).commit();
                            else { // an earlier move: Undo goes back to the original address, now reached at the new one
                                JSONObject old = new JSONObject(g.sp().getString(MeshMyGateway.KEY_A, "{}"));
                                g.sp().edit().putString(MeshMyGateway.KEY_A, old.put("host", newIp).toString()).commit();
                            }
                            line("✓ 1. Settings saved on this phone (was " + ah.optString("ipaddr") + ", gateway mode " + (bs == null ? "?" : bs.optString("gw_mode", "?")) + ")");
                            MeshMyGateway.put(u, "ahwlan", "ipaddr", newIp);
                            String readBack = MeshMyGateway.uciNetwork(u).optJSONObject("ahwlan").optString("ipaddr");
                            if (!newIp.equals(readBack)) throw new Exception("the address reads back as " + readBack);
                            u.call("uci", "commit", new JSONObject().put("config", "network"));
                            line("✓ 2. New address " + newIp + " written");
                            try {
                                u.call("system", "reboot", new JSONObject());
                            } catch (Ubus.UbusException e) {
                                if (!e.noAnswer()) throw e;
                            }
                            line("✓ 3. Restart sent");
                            DebugLog.i("Gateway wizard: " + gw.label() + " " + oldIp + " -> " + newIp + ", restarting (backup saved)");
                        } catch (Exception e) {
                            line("✗ Not changed: " + e.getMessage());
                            fail(1, false);
                            return;
                        } finally {
                            if (u != null) u.logout();
                        }
                        line("4. Waiting…");
                        for (int s = MeshCtlActivity.SETTLE_S; s > 0; s--) {
                            lastLine("✱ 4. Waiting for it to restart and the mesh to settle: " + s + " s");
                            MeshCtlActivity.sleep(1000);
                        }
                        lastLine("✓ 4. Waited " + MeshCtlActivity.SETTLE_S + " s");
                    }
                    failedAt = 2;
                    line("5. Looking…");
                    long end = System.currentTimeMillis() + (whole ? 180000 : 30000);
                    boolean up = false;
                    int tries = 0;
                    while (!up && System.currentTimeMillis() < end) {
                        tries++;
                        lastLine("✱ 5. Looking for it at " + newIp + " (try " + tries + ")…");
                        up = OmApi.answers(newIp, 3000) || NodeNet.reach(a, newIp, 80, 3000);
                        if (!up) MeshCtlActivity.sleep(4000);
                    }
                    if (!up) {
                        lastLine("✗ 5. Nothing at " + newIp + " yet");
                        fail(2, true);
                        return;
                    }
                    lastLine("✓ 5. Found at " + newIp);
                    found();
                } finally {
                    setRun(false);
                }
            }
        }, "omt-wiz-apply").start();
    }

    private void fail(final int at, final boolean dropped) {
        failedAt = at;
        ui.post(new Runnable() {
            @Override
            public void run() {
                retry.setVisibility(View.VISIBLE);
                connect.setVisibility(at == 2 ? View.VISIBLE : View.GONE);
                if (dropped) new AlertDialog.Builder(a).setTitle("Connection to the node dropped")
                        .setMessage("Your connection to the node dropped. Reconnect to the mesh Wi-Fi (or replug USB), then tap Connect.\n\n"
                                + "A restart can take 2 to 3 minutes. Retry keeps looking for it at " + newIp + ".")
                        .setPositiveButton("OK", null).show();
            }
        });
    }

    private void found() {
        applied = true;
        gw.ip = newIp;
        a.saveNodes();
        if (oldIp.equals(App.nodeHost)) { // My node was this gateway: follow it
            App.nodeHost = newIp;
            App.ubus = null;
            App.prefs(a).edit().putString(App.P_HOST, newIp).apply();
            line("My node now uses " + newIp + " (log in again there if it asks).");
        }
        ui.post(new Runnable() {
            @Override
            public void run() {
                next.setEnabled(true);
                a.refresh();
            }
        });
    }

    // ---- Step 4

    private void step4() {
        final TextView st = text((skipped ? "Gateway stays at " : "Gateway is now at ") + newIp + " ✓\n\nReading its settings…");
        body.addView(st);
        final Button adv = button("Advertise it (recommended)");
        final Button noAdv = button("Don't advertise it");
        body.addView(adv);
        body.addView(noAdv);
        body.addView(small("Advertise (batman gw_mode server): openmanetd on every node that follows the mesh's gateway sets its route and DNS "
                + "to " + newIp + " by itself, within a minute or so. Recommended on your own mesh.\n"
                + "Don't advertise (gw_mode off): other people's nodes never pick it; your nodes then need Step 5."));
        final TextView dh = text("");
        body.addView(dh);
        final Button dhFix = button("Give out itself as the gateway (normal)");
        dhFix.setVisibility(View.GONE);
        body.addView(dhFix);
        adv.setEnabled(false);
        noAdv.setEnabled(false);
        next.setText("Next →");
        next.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                show(5);
            }
        });
        new Thread(new Runnable() {
            @Override
            public void run() {
                Ubus u = null;
                String mode = "?", dhcp;
                boolean fixable = false;
                try {
                    u = g.login(gw, newIp);
                    JSONObject net = MeshMyGateway.uciNetwork(u);
                    String bat = MeshMyGateway.batSection(net);
                    JSONObject bs = bat == null ? null : net.optJSONObject(bat);
                    mode = bs == null ? "none" : bs.optString("gw_mode", "off");
                    DhcpGw.State s = DhcpGw.read(u);
                    fixable = s.section != null && !s.ignore && (s.gwOff() || s.customGw() != null);
                    dhcp = "Its DHCP: " + s.text() + (fixable ? ". Recommended: give out itself, so devices on it use it." : ".");
                } catch (Exception e) {
                    dhcp = "Could not read it at " + newIp + ": " + e.getMessage();
                } finally {
                    if (u != null) u.logout();
                }
                final String m = mode, dt = dhcp;
                final boolean fx = fixable;
                advertising = "server".equals(m);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        st.setText((skipped ? "Gateway stays at " : "Gateway is now at ") + newIp + " ✓\nBatman gateway mode now: " + m
                                + ("server".equals(m) ? " (advertised)" : " (not advertised)"));
                        adv.setEnabled(!"server".equals(m));
                        noAdv.setEnabled("server".equals(m));
                        dh.setText(dt);
                        dhFix.setVisibility(fx ? View.VISIBLE : View.GONE);
                    }
                });
            }
        }, "omt-wiz-read").start();
        View.OnClickListener set = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final boolean on = v == adv;
                adv.setEnabled(false);
                noAdv.setEnabled(false);
                st.setText("Changing…");
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        Ubus u = null;
                        String r;
                        try {
                            u = g.login(gw, newIp);
                            JSONObject net = MeshMyGateway.uciNetwork(u);
                            String bat = MeshMyGateway.batSection(net);
                            if (bat == null) throw new Exception("no batman interface on it");
                            if (!g.sp().contains(MeshMyGateway.KEY_A)) {
                                JSONObject bs = net.optJSONObject(bat), ah = net.optJSONObject("ahwlan");
                                g.sp().edit().putString(MeshMyGateway.KEY_A, new JSONObject().put("host", newIp).put("ipaddr", MeshMyGateway.opt(ah, "ipaddr"))
                                        .put("bat", bat).put("gw_mode", MeshMyGateway.opt(bs, "gw_mode")).toString()).commit();
                            }
                            MeshMyGateway.put(u, bat, "gw_mode", on ? "server" : "off");
                            MeshMyGateway.commitReload(u);
                            advertising = on;
                            r = (on ? "Advertised" : "Not advertised") + " now (gw_mode " + (on ? "server" : "off") + ") ✓";
                            DebugLog.i("Gateway wizard: " + gw.label() + " gw_mode " + (on ? "server" : "off"));
                        } catch (Exception e) {
                            r = "✗ Not changed: " + e.getMessage();
                        } finally {
                            if (u != null) u.logout();
                        }
                        final String rr = r;
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                st.setText("Gateway at " + newIp + " ✓\n" + rr);
                                adv.setEnabled(!advertising);
                                noAdv.setEnabled(advertising);
                            }
                        });
                    }
                }, "omt-wiz-adv").start();
            }
        };
        adv.setOnClickListener(set);
        noAdv.setOnClickListener(set);
        dhFix.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dhFix.setEnabled(false);
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        Ubus u = null;
                        String r;
                        try {
                            u = g.login(gw, newIp);
                            DhcpGw.State s = DhcpGw.read(u);
                            DhcpGw.backup(App.prefs(a), newIp, s);
                            DhcpGw.write(u, s.section, DhcpGw.wanted(s.opts, false, false));
                            r = "Its DHCP: " + DhcpGw.read(u).text() + " ✓ (Undo: My node > DHCP > Undo, while connected to it)";
                        } catch (Exception e) {
                            r = "✗ DHCP not changed: " + e.getMessage();
                        } finally {
                            if (u != null) u.logout();
                        }
                        final String rr = r;
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                dh.setText(rr);
                                dhFix.setVisibility(View.GONE);
                            }
                        });
                    }
                }, "omt-wiz-dhcp").start();
            }
        });
    }

    // ---- Step 5

    private void step5() {
        final List<MeshCtlActivity.Node> others = new ArrayList<MeshCtlActivity.Node>();
        for (MeshCtlActivity.Node n : mine) if (n != gw) others.add(n);
        body.addView(text("Set the gateway and DNS of these nodes to " + newIp + " (" + gw.label() + " itself is left out). "
                + "You confirm each one: Send / Skip / Stop."));
        final List<CheckBox> ticks = new ArrayList<CheckBox>();
        for (MeshCtlActivity.Node n : others) {
            CheckBox c = new CheckBox(a);
            c.setText(n.label() + " · " + n.ip);
            c.setChecked(n.selected);
            ticks.add(c);
            body.addView(c);
        }
        if (others.isEmpty()) body.addView(small("No other included nodes with an address. Scan on the node list to add them."));
        final CheckBox off = new CheckBox(a);
        off.setText("Also turn off batman's gateway choice on them (gw_mode off), so openmanetd doesn't change it back");
        off.setChecked(!advertising);
        body.addView(off);
        body.addView(small(advertising ? "The gateway is advertised: leave this off and openmanetd keeps them on it by itself; Send just moves them now."
                : "The gateway is not advertised: tick this, or openmanetd may point them at another gateway."));
        final Button send = button("Send…");
        body.addView(send);
        log = text("");
        body.addView(log);
        final Button undo = button("Undo all (puts back every node and the gateway)");
        body.addView(undo);
        next.setText("Done");
        next.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (running) return;
                a.closePage();
            }
        });
        send.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final List<MeshCtlActivity.Node> todo = new ArrayList<MeshCtlActivity.Node>();
                for (int i = 0; i < others.size(); i++) if (ticks.get(i).isChecked()) todo.add(others.get(i));
                if (todo.isEmpty()) {
                    a.toast("Tick at least one node");
                    return;
                }
                final boolean gwOff = off.isChecked();
                running = true;
                a.setBusy(true);
                back.setEnabled(false);
                send.setEnabled(false);
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        int done = 0;
                        try {
                            for (int i = 0; i < todo.size(); i++) {
                                MeshCtlActivity.Node n = todo.get(i);
                                int ans = a.ask(n.label() + " (" + (i + 1) + " of " + todo.size() + ")", "Set " + n.label() + " (" + n.ip + ") gateway and DNS to "
                                        + newIp + (gwOff ? ", gw_mode off" : "") + "? Its network reloads (its links blink).", "Send", "Skip it", "Stop here");
                                if (ans == 1) {
                                    line("– " + n.label() + ": skipped");
                                    continue;
                                }
                                if (ans == 2) {
                                    line("Stopped.");
                                    break;
                                }
                                while (true) {
                                    try {
                                        g.pointAt(n, newIp, gwOff);
                                        line("✓ " + n.label() + " → " + newIp);
                                        done++;
                                        break;
                                    } catch (Exception e) {
                                        int r = a.ask(n.label() + ": not changed", e.getMessage(), "Retry", "Skip it", "Stop here");
                                        if (r == 0) continue;
                                        line("✗ " + n.label() + ": " + e.getMessage());
                                        if (r == 2) i = todo.size();
                                        break;
                                    }
                                }
                            }
                            line(done + " node(s) now use " + newIp + ".");
                        } finally {
                            running = false;
                            a.setBusy(false);
                            ui.post(new Runnable() {
                                @Override
                                public void run() {
                                    back.setEnabled(true);
                                    send.setEnabled(true);
                                }
                            });
                        }
                    }
                }, "omt-wiz-point").start();
            }
        });
        undo.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (running) return;
                g.undo(a.nodeList());
            }
        });
    }

    // ---------------------------------------------------------------- UI helpers

    private TextView text(String s) {
        TextView t = new TextView(a);
        t.setText(s);
        t.setTextSize(15);
        t.setPadding(0, (int) (4 * d), 0, (int) (4 * d));
        return t;
    }

    private TextView small(String s) {
        TextView t = new TextView(a);
        t.setText(s);
        t.setTextSize(12);
        t.setTextColor(0xff9dbba6);
        return t;
    }

    private Button button(String s) {
        Button b = new Button(a);
        b.setAllCaps(false);
        b.setText(s);
        return b;
    }
}
