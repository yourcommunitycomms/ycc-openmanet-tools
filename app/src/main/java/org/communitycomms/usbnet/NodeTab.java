// SPDX-License-Identifier: Apache-2.0
package org.communitycomms.usbnet;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * "My node": the node this phone is plugged into. USB connection (native Ethernet first, VPN only if asked for), the
 * node's login, what it is, and node settings such as "this mesh has no internet".
 */
final class NodeTab {
    private final MainActivity a;
    private final SharedPreferences p;
    private final Handler ui = new Handler(Looper.getMainLooper());
    final ScrollView view;
    private final TextView usbStatus, nodeInfo, dhcpState;
    private final CheckBox vpnMode;
    private final Button noNet, undo;
    private final float dp;

    NodeTab(final MainActivity a) {
        this.a = a;
        p = App.prefs(a);
        dp = a.getResources().getDisplayMetrics().density;
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (12 * dp);
        box.setPadding(pad, pad / 2, pad, pad);

        // --- USB connection (added at the bottom)
        LinearLayout usbBox = new LinearLayout(a);
        usbBox.setOrientation(LinearLayout.VERTICAL);
        usbBox.addView(head("USB connection (HT-HD01 V2 on this phone)"));
        usbBox.addView(text("1. Turn on \"Fix Heltec's button scripts\" for the node (Heltec HT-HD01 V2 section above; log in first).\n"
                + "2. Plug the node's USB-C into the phone: the phone powers it. Wait for it to finish booting (a few minutes).\n"
                + "3. Turn on USB Ethernet mode: its switch in that section, or press the node's button for 1-2 seconds "
                + "(a short press only: longer holds do other things).\n"
                + "4. Tap Connect.", 13));
        usbStatus = text("", 14);
        usbBox.addView(usbStatus);
        LinearLayout r = new LinearLayout(a);
        Button connect = btn(r, "Connect");
        Button refresh = btn(r, "Refresh");
        usbBox.addView(r);
        connect.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                a.connectUsb();
            }
        });
        refresh.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                refresh();
            }
        });
        usbBox.addView(small("Mesh has no internet: only the mesh range goes over the cable. The node's gateway and DNS are "
                + "never used for anything else, so the internet stays on WiFi / mobile data. Other apps (browser, ATAK) use "
                + "the cable by themselves when WiFi and mobile data are off; while WiFi is on, Android keeps WiFi for them."));

        vpnMode = check("Use VPN to force 10.41.x.x over USB HT-HD01", P(App.P_VPN_MODE, false));
        usbBox.addView(vpnMode);
        usbBox.addView(small("Off (normal): Android drives the node as wired Ethernet. On: this app drives the chip itself and a "
                + "VPN sends only the mesh range (from the node, or 10.41.0.0/16) through it, so other apps reach the mesh "
                + "even while WiFi or mobile data is on. Needed only for that; it uses Android's one VPN slot."));
        vpnMode.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean on) {
                p.edit().putBoolean(App.P_VPN_MODE, on).apply();
                a.vpnModeChanged(on);
            }
        });
        final CheckBox auto = check("When a node is plugged in, connect without asking", P(App.P_AUTO_ATTACH, false));
        auto.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean on) {
                p.edit().putBoolean(App.P_AUTO_ATTACH, on).apply();
            }
        });
        usbBox.addView(auto);
        final CheckBox boot = check("Also at phone start-up (off by default)", P(App.P_BOOT, false));
        boot.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean on) {
                p.edit().putBoolean(App.P_BOOT, on).apply();
                if (on) new AlertDialog.Builder(a).setTitle("At phone start-up")
                        .setMessage("When the phone starts with a node on its USB-C, this app connects it by itself (native "
                                + "Ethernet; VPN mode needs the app opened). For that the USB permission must stick: the next "
                                + "time Android asks which app opens the HT-HD01, pick this app and tick \"Always\". Without it, "
                                + "the app leaves a notification to tap.")
                        .setPositiveButton("OK", null).show();
            }
        });
        usbBox.addView(boot);

        // --- connection: one status row (the login itself is in a popup)
        box.addView(connRow());
        nodeInfo = text("", 13);
        nodeInfo.setVisibility(View.GONE);
        box.addView(nodeInfo);
        // --- node settings
        LinearLayout om = section(box, "OpenMANET", "om", true);
        LinearLayout lk = new LinearLayout(a);
        Button omPage = btn(lk, "OpenMANET page");
        Button luci = btn(lk, "LuCI page");
        om.addView(lk);
        omPage.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openPage(":8080/");
            }
        });
        luci.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openPage("/cgi-bin/luci/");
            }
        });
        om.addView(head("DHCP"));
        dhcpState = text("Log in to read them.", 14);
        om.addView(dhcpState);
        LinearLayout dr = new LinearLayout(a);
        noNet = btn(dr, "This mesh has no internet");
        undo = btn(dr, "Undo");
        om.addView(dr);
        noNet.setEnabled(false);
        undo.setEnabled(false);
        om.addView(small("\"This mesh has no internet\" stops this node handing out a gateway and DNS server with its "
                + "addresses (DHCP options 3 and 6 sent empty). Every device that gets an address from this node is affected "
                + "(phones and laptops on its WiFi, Ethernet or USB) once it renews its address. Undo puts back exactly what "
                + "was there before."));
        noNet.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                noInternetClicked();
            }
        });
        undo.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                undoDhcp();
            }
        });

        addHd01(box);
        box.addView(usbBox);
        view = new ScrollView(a);
        view.addView(box);
        refresh();
    }

    private boolean P(String k, boolean def) {
        return p.getBoolean(k, def);
    }

    void refresh() {
        String s;
        Engine e = Engine.get();
        if (vpnMode.isChecked()) {
            NetStack st = e.stack();
            NetStack.Lease l = st == null ? null : st.lease();
            s = "VPN mode: " + (e.running() ? e.state : "not started") + (l != null ? "\nAddress " + l.describe() : "")
                    + "\nVPN " + (e.vpnOn ? "ON (mesh range through the node)" : "off");
        } else if (Build.VERSION.SDK_INT < 21) {
            s = "Native Ethernet needs Android 5 or newer: use the VPN option.";
        } else {
            String[] eth = NodeNet.ethInfo(a);
            boolean plugged = Engine.find(a.usb()) != null;
            if (eth != null && eth[1].length() > 0)
                s = "Connected (native Ethernet): " + eth[0] + " " + eth[1] + (eth[2].length() > 0 ? "\nNode " + eth[2] : "");
            else if (eth != null) s = "Wired network up, waiting for an address from the node…";
            else if (plugged) s = "HT-HD01 plugged in, not connected yet. Tap Connect.";
            else s = "No HT-HD01 on the USB port yet (see the steps above).";
        }
        usbStatus.setText(s);
    }

    void setVpnChecked(boolean on) {
        vpnMode.setChecked(on);
    }

    // ---------------------------------------------------------------- collapsible sections (one per system / brand)

    /** A heading that opens / closes the section under it; the state is remembered. Returns the section's box. */
    private LinearLayout section(LinearLayout parent, final String title, final String key, boolean defOpen) {
        final LinearLayout inner = new LinearLayout(a);
        inner.setOrientation(LinearLayout.VERTICAL);
        inner.setPadding((int) (8 * dp), 0, 0, (int) (8 * dp));
        final TextView h = head("");
        h.setBackgroundColor(0xff1f3d2b);
        h.setPadding((int) (8 * dp), (int) (10 * dp), (int) (8 * dp), (int) (10 * dp));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = (int) (12 * dp);
        parent.addView(h, lp);
        parent.addView(inner);
        final Runnable show = new Runnable() {
            @Override
            public void run() {
                boolean open = p.getBoolean("sec_" + key, true);
                inner.setVisibility(open ? View.VISIBLE : View.GONE);
                h.setText((open ? "▾ " : "▸ ") + title);
            }
        };
        if (!p.contains("sec_" + key)) p.edit().putBoolean("sec_" + key, defOpen).apply();
        show.run();
        h.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                p.edit().putBoolean("sec_" + key, !p.getBoolean("sec_" + key, true)).apply();
                show.run();
            }
        });
        sections.put(key, show);
        return inner;
    }

    private final java.util.Map<String, Runnable> sections = new java.util.HashMap<String, Runnable>();

    private void openSection(String key) {
        p.edit().putBoolean("sec_" + key, true).apply();
        Runnable r = sections.get(key);
        if (r != null) r.run();
    }

    private void openPage(String path) {
        String h = App.nodeHost != null ? App.nodeHost : found != null ? found : "";
        if (h.length() == 0) {
            for (TextView t : connText) t.setText("No node yet: connect first.");
            return;
        }
        try {
            a.startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("http://" + h + path)));
        } catch (Exception e) {
            DebugLog.i("No browser: " + e.getMessage());
        }
    }

    // ---------------------------------------------------------------- Heltec HT-HD01 V2 (the mods YCC can apply)

    private TextView hdState;
    private HdFix.State hd;
    private boolean quietSet;
    private final android.widget.Switch[] hdSw = new android.widget.Switch[8];
    private static final String[] HD_WHAT = {"LED and button monitor off", "Time sync (NTP) off", "DNS off", "mDNS off",
            "USB Ethernet mode (USB-C port instead of the Ethernet socket)", "", "Clear a stale openmanetd lock at start-up",
            "Fix Heltec's button scripts (errors, log flood, button and USB pins)"};

    private void addHd01(LinearLayout box) {
        LinearLayout s = section(box, "Heltec HT-HD01 V2", "hd01", false);
        hdState = text("Log in to read it.", 14);
        s.addView(hdState);
        s.addView(head("Fixes (recommended)"));
        hdSw[7] = sw(s, 7, "Fix Heltec's button scripts (errors, log flood, button and USB pins)",
                "On OpenMANET 1.8.1, Heltec's button and LED scripts use part-second sleeps (\"sleep 0.1\") the node's shell "
                        + "rejects: the log fills with \"sleep: invalid number\" about once a second, the load sits at 3-4 and "
                        + "\"Entry not found\" lines add to it. The button script also reads the button on an unused pin (so the "
                        + "button did nothing) and drives the Ethernet/USB switch on a HaLow chip pin. On: sleeps become 1 s, the "
                        + "lookups go quiet, the two missing settings are set, the pins become GPIO14 / GPIO15 as in Heltec's "
                        + "firmware, and the scripts restart. Runs about a minute after turning it on and at every start (so it "
                        + "comes back after a reflash). Originals are kept as .orig; off puts them back.");
        hdSw[6] = sw(s, 6, "Clear a stale openmanetd lock at start-up",
                "If the node loses power mid-write, openmanetd's database lock stays behind and openmanetd will not start "
                        + "(\"database is locked\": no OpenMANET page, apps cannot read the node). On: a start-up step removes a "
                        + "left-over lock before openmanetd starts (only when it is not running).");
        s.addView(head("Port"));
        hdSw[4] = sw(s, 4, "USB Ethernet mode (USB-C port instead of the Ethernet socket)",
                "Heltec's eth/usb setting (the button's short press). On: the node's Ethernet moves from the RJ45 socket to the "
                        + "USB-C port (CoreChips SR9900 USB network chip); the RJ45 socket stops working. Needs the button script fix.");
        s.addView(head("Savings (on = saving on)"));
        hdSw[0] = sw(s, 0, "LED and button monitor off 3 minutes after start-up",
                "Heltec's scripts poll the button and set the LED constantly. On: 3 minutes after each start they stop and the "
                        + "LED goes dark; the button then does nothing until the next restart (no USB switch, setup mode or factory reset).");
        hdSw[2] = sw(s, 2, "DNS on this node off (DHCP stays)",
                "On: the node stops answering name lookups; devices on its WiFi are told to use the gateway for names instead.");
        hdSw[1] = sw(s, 1, "Time sync (NTP) off (not recommended)",
                "NOT RECOMMENDED. On: the NTP client is stopped and not started at boot; the clock drifts and resets on every restart.");
        hdSw[3] = sw(s, 3, "mDNS (NAME.local) off (not recommended)",
                "NOT RECOMMENDED. On: avahi is stopped; the node can no longer be found as NAME.local (this app's search uses it last).");
        for (android.widget.Switch x : hdSw) if (x != null) x.setEnabled(false);
    }

    private android.widget.Switch sw(LinearLayout box, final int k, String title, String help) {
        final android.widget.Switch s = new android.widget.Switch(a);
        s.setText(title);
        s.setPadding(0, (int) (8 * dp), 0, 0);
        box.addView(s);
        box.addView(small(help));
        s.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(final CompoundButton b, final boolean on) {
                if (quietSet) return;
                if (App.ubus == null || hd == null || (k == 4 && on && !hd.pins)) {
                    snap(b, !on);
                    if (k == 4 && hd != null && !hd.pins) hdState.setText("USB Ethernet mode needs the button script fix first.");
                    return;
                }
                String warn = on && (k == 1 || k == 3) ? "Not recommended: this can cause unexpected problems on the node and the mesh.\n\n" : "";
                if (k == 4) warn = "A phone or computer reaching the node over the cable that is switched off loses it; on the node's "
                        + "WiFi or over the mesh it keeps it.\n\n";
                new AlertDialog.Builder(a).setTitle(HD_WHAT[k])
                        .setMessage(warn + (on ? "Turn ON on " : "Turn OFF (back to normal) on ") + App.nodeHost + "?")
                        .setPositiveButton(on ? "Turn on" : "Turn off", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int w) {
                                hdState.setText("Changing…");
                                new Thread(new Runnable() {
                                    @Override
                                    public void run() {
                                        try {
                                            String r = HdFix.apply(App.ubus, k, on);
                                            DebugLog.i("Node " + App.nodeHost + ": " + (on ? "" : "undo: ") + HD_WHAT[k] + (r == null ? " done" : ": " + r));
                                            ChipDriver.sleep(k == 7 ? 70000 : 4000); // the script fix runs from cron within a minute
                                        } catch (Exception e) {
                                            DebugLog.i("Node " + App.nodeHost + ": " + HD_WHAT[k] + " failed: " + e.getMessage());
                                        }
                                        readHd();
                                    }
                                }, "omt-hd").start();
                            }
                        })
                        .setNegativeButton("Cancel", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int w) {
                                snap(b, !on);
                            }
                        })
                        .setOnCancelListener(new DialogInterface.OnCancelListener() {
                            @Override
                            public void onCancel(DialogInterface d) {
                                snap(b, !on);
                            }
                        }).show();
            }
        });
        return s;
    }

    private void snap(CompoundButton b, boolean v) {
        quietSet = true;
        b.setChecked(v);
        quietSet = false;
    }

    private void readHd() {
        final Ubus x = App.ubus;
        String st;
        HdFix.State s = null;
        if (x == null) st = "Log in to read it.";
        else try {
            s = HdFix.state(x);
            if (!s.board.startsWith("heltec,ht-hd01")) st = "The logged-in node is not an HT-HD01 V2 (" + s.board + ").";
            else st = s.info;
        } catch (Exception e) {
            st = "Could not read it: " + e.getMessage();
        }
        final String fst = st;
        final HdFix.State fs = s != null && s.board.startsWith("heltec,ht-hd01") ? s : null;
        ui.post(new Runnable() {
            @Override
            public void run() {
                hd = fs;
                hdState.setText(fst);
                quietSet = true;
                if (fs != null) {
                    openSection("hd01");
                    boolean[] v = {fs.quiet, !fs.ntp, !fs.dns, !fs.mdns, fs.usb, false, fs.omdGuard, fs.fix && !fs.fixOld};
                    for (int k = 0; k < 8; k++)
                        if (hdSw[k] != null) {
                            hdSw[k].setChecked(v[k]);
                            hdSw[k].setEnabled(k != 4 || fs.pins || fs.usb);
                        }
                } else for (android.widget.Switch w : hdSw) if (w != null) w.setEnabled(false);
                quietSet = false;
            }
        });
    }
    // ---------------------------------------------------------------- connection (shared by My node and My mesh)

    private final List<TextView> connText = new ArrayList<TextView>();
    private final List<Button> connBtn = new ArrayList<Button>();
    private final List<Runnable> onConnect = new ArrayList<Runnable>();
    private volatile String found, foundVia, busyText, lastErr;
    private volatile boolean scanning;
    private long lastScan;

    /** A status row: "Disconnected - no OpenMANET network detected" / "found X via WiFi [Connect]" / "Connected to X [Disconnect]". */
    View connRow() {
        LinearLayout r = new LinearLayout(a);
        r.setGravity(android.view.Gravity.CENTER_VERTICAL);
        r.setPadding(0, (int) (6 * dp), 0, (int) (6 * dp));
        TextView t = new TextView(a);
        t.setTextSize(15);
        r.addView(t, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        Button b = new Button(a);
        b.setAllCaps(false);
        r.addView(b);
        connText.add(t);
        connBtn.add(b);
        b.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (App.ubus != null) disconnect();
                else if (busyText != null) return;
                else if (p.getString(App.P_PASS, "").length() > 0 && (found != null || p.getString(App.P_HOST, "").length() > 0))
                    connect(found != null ? found : p.getString(App.P_HOST, ""), p.getString(App.P_USER, "root"), p.getString(App.P_PASS, ""));
                else loginDialog();
            }
        });
        b.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                if (App.ubus == null && busyText == null) loginDialog();
                return true;
            }
        });
        t.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (App.ubus == null && busyText == null) rescan();
            }
        });
        showConn();
        return r;
    }

    /** Runs on the UI thread after every successful connect (My mesh reads the mesh). */
    void whenConnected(Runnable r) {
        onConnect.add(r);
    }

    private void showConn() {
        String s, b;
        if (App.ubus != null) {
            s = "Connected to " + (App.nodeName != null ? App.nodeName + " (" + App.nodeHost + ")" : App.nodeHost) + via(App.nodeVia);
            b = "Disconnect";
        } else if (busyText != null) {
            s = busyText;
            b = "Connect";
        } else if (found != null) {
            s = "Disconnected: found " + found + via(foundVia);
            b = "Connect";
        } else {
            s = scanning ? "Disconnected: looking for an OpenMANET network…" : "Disconnected: no OpenMANET network detected (tap to look again)";
            b = "Connect";
        }
        if (App.ubus == null && busyText == null && lastErr != null) s += "\n" + lastErr;
        for (TextView t : connText) t.setText(s);
        for (Button x : connBtn) {
            x.setText(b);
            x.setEnabled(busyText == null);
        }
    }

    private static String via(String v) {
        if (v == null || v.length() == 0) return "";
        if (v.startsWith("USB")) return " via USB";
        if (v.startsWith("WiFi")) return " via WiFi";
        return " via " + v;
    }

    /** Called every few seconds while the app is open: looks for the node again every 15 s while disconnected. */
    void tick() {
        if (App.ubus == null && !scanning && busyText == null && System.currentTimeMillis() - lastScan > 15000) rescan();
    }

    private void rescan() {
        if (scanning) return;
        scanning = true;
        lastScan = System.currentTimeMillis();
        showConn();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String[] f = NodeNet.detect(a, true);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        scanning = false;
                        lastScan = System.currentTimeMillis();
                        found = f == null ? null : f[0];
                        foundVia = f == null ? null : f[1];
                        showConn();
                    }
                });
            }
        }, "omt-scan").start();
    }

    /** The popup: address, user, password, remember (off by default), forget. */
    private void loginDialog() {
        LinearLayout b = new LinearLayout(a);
        b.setOrientation(LinearLayout.VERTICAL);
        int pd = (int) (20 * dp);
        b.setPadding(pd, pd / 2, pd, 0);
        String saved = p.getString(App.P_PASS, "");
        final EditText host = edit("node address", found != null ? found : p.getString(App.P_HOST, ""), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        final EditText user = edit("user", p.getString(App.P_USER, "root"), InputType.TYPE_CLASS_TEXT);
        final EditText pass = edit("password", saved, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        final CheckBox rem = check("Remember the password on this phone", saved.length() > 0);
        b.addView(small("Address of the OpenMANET node (filled in when one was found). Its LuCI login: usually root."));
        b.addView(host);
        b.addView(user);
        b.addView(pass);
        b.addView(rem);
        AlertDialog.Builder d = new AlertDialog.Builder(a).setTitle("Connect to the node").setView(b)
                .setPositiveButton("Connect", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface di, int w) {
                        String h = host.getText().toString().trim(), u = user.getText().toString().trim(), pw = pass.getText().toString();
                        if (u.length() == 0) u = "root";
                        p.edit().putString(App.P_HOST, h).putString(App.P_USER, u).putBoolean(App.P_REMEMBER, rem.isChecked())
                                .putString(App.P_PASS, rem.isChecked() ? pw : "").apply();
                        if (h.length() == 0) {
                            lastErr = "Type the node's address (none was found on the USB cable or WiFi).";
                            showConn();
                            return;
                        }
                        connect(h, u, pw);
                    }
                })
                .setNegativeButton("Cancel", null);
        if (saved.length() > 0) d.setNeutralButton("Forget password", new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface di, int w) {
                p.edit().putString(App.P_PASS, "").putBoolean(App.P_REMEMBER, false).apply();
                DebugLog.i("Node: saved password forgotten");
            }
        });
        d.show();
    }

    private void connect(final String h, final String u, final String pw) {
        busyText = "Connecting to " + h + "…";
        showConn();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String out = doLogin(h, u, pw);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        busyText = null;
                        lastErr = App.ubus != null ? null : out.split("\n")[0] + " Hold Connect to change the address or password.";
                        nodeInfo.setVisibility(App.ubus != null ? View.VISIBLE : View.GONE);
                        nodeInfo.setText(out);
                        showConn();
                        if (App.ubus != null) for (Runnable r : onConnect) r.run();
                    }
                });
                readDhcp();
                readHd();
            }
        }, "omt-login").start();
    }

    private void disconnect() {
        final Ubus x = App.ubus;
        App.ubus = null;
        App.nodeName = null;
        DebugLog.i("Node: disconnected from " + App.nodeHost);
        App.nodeHost = null;
        App.nodePass = null;
        nodeInfo.setVisibility(View.GONE);
        lastErr = null;
        if (x != null) new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    x.logout();
                } catch (Exception ignored) {
                }
            }
        }).start();
        lastScan = 0;
        showConn();
        new Thread(new Runnable() {
            @Override
            public void run() {
                readDhcp();
                readHd();
            }
        }).start();
    }
    private String doLogin(String h, String u, String pw) {
        Ubus x = new Ubus(h, 8000);
        try {
            x.login(u, pw);
        } catch (Ubus.UbusException e) {
            App.ubus = null;
            if (e.loginFailed()) return "Login refused by " + h + " (wrong user or password).";
            return "No answer from " + h + " (" + e.getMessage() + ").";
        } catch (Exception e) {
            App.ubus = null;
            return "Login failed: " + e.getMessage();
        }
        App.ubus = x;
        App.nodeVia = NodeNet.lastRoute;
        App.nodeHost = h;
        App.nodeUser = u;
        App.nodePass = pw;
        DebugLog.i("Node: logged in to " + h + " via " + NodeNet.lastRoute);
        StringBuilder s = new StringBuilder("Logged in to " + h + " (" + NodeNet.lastRoute + ")");
        try {
            JSONObject b = x.call("system", "board", null);
            JSONObject rel = b.optJSONObject("release");
            App.nodeName = b.optString("hostname", null);
            s.append("\nName: ").append(b.optString("hostname", "?"));
            s.append("\nModel: ").append(b.optString("model", "?"));
            if (rel != null) s.append("\nFirmware: ").append(rel.optString("description", rel.optString("version", "?")));
        } catch (Exception e) {
            s.append("\n(board info: ").append(e.getMessage()).append(')');
        }
        try {
            JSONObject i = x.call("system", "info", null);
            long up = i.optLong("uptime", 0);
            JSONArray load = i.optJSONArray("load");
            s.append(String.format(Locale.US, "\nUp %dd %dh %dm", up / 86400, up / 3600 % 24, up / 60 % 60));
            if (load != null && load.length() > 0) s.append(String.format(Locale.US, ", load %.2f", load.optLong(0) / 65536.0));
            JSONObject mem = i.optJSONObject("memory");
            if (mem != null) s.append(String.format(Locale.US, ", free memory %d MB", mem.optLong("available", mem.optLong("free", 0)) / 1048576));
        } catch (Exception ignored) {
        }
        return s.toString();
    }

    // ---------------------------------------------------------------- DHCP: no internet

    private String dhcpSec;
    private JSONArray curOpts;
    private boolean ignore;

    private void readDhcp() {
        final Ubus x = App.ubus;
        if (x == null) {
            setDhcp("Log in to read them.", false, false);
            return;
        }
        try {
            JSONObject all = x.call("uci", "get", new JSONObject().put("config", "dhcp")).optJSONObject("values");
            dhcpSec = all != null && all.optJSONObject("ahwlan") != null ? "ahwlan" : all != null && all.optJSONObject("lan") != null ? "lan" : null;
            if (dhcpSec == null) {
                setDhcp("No LAN DHCP section on this node.", false, false);
                return;
            }
            JSONObject s = all.optJSONObject(dhcpSec);
            curOpts = s.optJSONArray("dhcp_option");
            if (curOpts == null) curOpts = new JSONArray();
            ignore = "1".equals(s.optString("ignore", "0"));
            boolean on = noInternetOn(curOpts);
            String undoKey = "dhcpUndo_" + App.nodeHost;
            String st = "DHCP (" + dhcpSec + "): " + (ignore ? "this node hands out no addresses (another node, usually the gateway, does: log in to that one)"
                    : on ? "no gateway or DNS handed out (\"no internet\" is on)" : "hands out a gateway and DNS (normal)")
                    + "\nOptions now: " + (curOpts.length() == 0 ? "none" : curOpts.toString());
            setDhcp(st, !ignore, p.contains(undoKey));
            ui.post(new Runnable() {
                @Override
                public void run() {
                    noNet.setText(noInternetOn(curOpts) ? "Hand out gateway + DNS again" : "This mesh has no internet");
                }
            });
        } catch (Exception e) {
            setDhcp("Could not read the DHCP settings: " + e.getMessage(), false, false);
        }
    }

    private static boolean noInternetOn(JSONArray o) {
        boolean g = false, d = false;
        for (int i = 0; o != null && i < o.length(); i++) {
            String v = o.optString(i).trim();
            if (v.equals("3") || v.equals("3,")) g = true;
            if (v.equals("6") || v.equals("6,")) d = true;
        }
        return g && d;
    }

    private void setDhcp(final String text, final boolean canSet, final boolean canUndo) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                dhcpState.setText(text);
                noNet.setEnabled(canSet);
                undo.setEnabled(canUndo);
            }
        });
    }

    private void noInternetClicked() {
        if (App.ubus == null || dhcpSec == null) return;
        final boolean turnOn = !noInternetOn(curOpts);
        new AlertDialog.Builder(a).setTitle(turnOn ? "This mesh has no internet?" : "Hand out a gateway and DNS again?")
                .setMessage((turnOn ? "Node " + App.nodeHost + " will stop handing out a gateway and DNS server with its addresses."
                        : "Node " + App.nodeHost + " will hand out its gateway and DNS server again.")
                        + "\n\nThis affects every device that gets an address from this node (phones, laptops, its WiFi, "
                        + "Ethernet and USB), once each renews its address. The node's DHCP service restarts. Undo puts back "
                        + "the settings as they are now.")
                .setPositiveButton(turnOn ? "Stop gateway + DNS" : "Hand them out", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        applyDhcp(turnOn);
                    }
                }).setNegativeButton("Cancel", null).show();
    }

    private void applyDhcp(final boolean turnOn) {
        final Ubus x = App.ubus;
        final String sec = dhcpSec, h = App.nodeHost;
        final JSONArray before = curOpts;
        dhcpState.setText("Changing…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    p.edit().putString("dhcpUndo_" + h, before.toString()).apply();
                    List<String> keep = new ArrayList<String>();
                    for (int i = 0; i < before.length(); i++) {
                        String v = before.optString(i).trim();
                        if (!v.equals("3") && !v.startsWith("3,") && !v.equals("6") && !v.startsWith("6,")) keep.add(before.optString(i));
                    }
                    if (turnOn) {
                        keep.add("3");
                        keep.add("6");
                    }
                    setOpts(x, sec, keep);
                    DebugLog.i("Node " + h + ": DHCP options " + before + " -> " + keep + " (undo saved)");
                } catch (Exception e) {
                    DebugLog.i("Node " + h + ": DHCP change failed: " + e.getMessage());
                }
                readDhcp();
            }
        }, "omt-dhcp").start();
    }

    private static void setOpts(Ubus x, String sec, List<String> opts) throws Exception {
        if (opts.isEmpty())
            x.call("uci", "delete", new JSONObject().put("config", "dhcp").put("section", sec).put("option", "dhcp_option"));
        else
            x.call("uci", "set", new JSONObject().put("config", "dhcp").put("section", sec).put("values", new JSONObject().put("dhcp_option", new JSONArray(opts))));
        x.call("uci", "commit", new JSONObject().put("config", "dhcp"));
        try {
            x.call("luci", "setInitAction", new JSONObject().put("name", "dnsmasq").put("action", "restart"));
        } catch (Ubus.UbusException e) {
            if (!e.noAnswer()) throw e;
        }
    }

    private void undoDhcp() {
        final Ubus x = App.ubus;
        final String sec = dhcpSec, h = App.nodeHost, saved = p.getString("dhcpUndo_" + App.nodeHost, null);
        if (x == null || sec == null || saved == null) return;
        new AlertDialog.Builder(a).setTitle("Undo").setMessage("Put node " + h + "'s DHCP options back to " + saved + "?")
                .setPositiveButton("Undo", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    JSONArray o = new JSONArray(saved);
                                    List<String> l = new ArrayList<String>();
                                    for (int i = 0; i < o.length(); i++) l.add(o.optString(i));
                                    setOpts(x, sec, l);
                                    p.edit().remove("dhcpUndo_" + h).apply();
                                    DebugLog.i("Node " + h + ": DHCP options put back to " + saved);
                                } catch (Exception e) {
                                    DebugLog.i("Node " + h + ": undo failed: " + e.getMessage());
                                }
                                readDhcp();
                            }
                        }, "omt-undo").start();
                    }
                }).setNegativeButton("Cancel", null).show();
    }

    // ---------------------------------------------------------------- small UI helpers

    private TextView head(String s) {
        TextView t = new TextView(a);
        t.setText(s);
        t.setTextSize(18);
        t.setTypeface(null, android.graphics.Typeface.BOLD);
        t.setPadding(0, (int) (14 * dp), 0, (int) (4 * dp));
        return t;
    }

    private TextView text(String s, int size) {
        TextView t = new TextView(a);
        t.setText(s);
        t.setTextSize(size);
        t.setTextIsSelectable(true);
        return t;
    }

    private TextView small(String s) {
        TextView t = text(s, 12);
        t.setTextColor(0xff9dbba6);
        return t;
    }

    private Button btn(LinearLayout row, String s) {
        Button b = new Button(a);
        b.setAllCaps(false);
        b.setText(s);
        row.addView(b, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        return b;
    }

    private CheckBox check(String s, boolean on) {
        CheckBox c = new CheckBox(a);
        c.setText(s);
        c.setChecked(on);
        return c;
    }

    private EditText edit(String hint, String val, int type) {
        EditText e = new EditText(a);
        e.setSingleLine(true);
        e.setHint(hint);
        e.setText(val);
        e.setInputType(type);
        return e;
    }
}
