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
        usbBox.addView(text("1. Turn on \"Fix Heltec's button scripts\" for the node (above in this section; log in first).\n"
                + "2. Plug the node's USB-C into the phone: the phone powers it. Wait for it to finish booting (a few minutes).\n"
                + "3. Turn on USB Ethernet mode: its switch above, or press the node's button for 1-2 seconds "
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
        LinearLayout net = section(box, "OpenMANET networking", "omnet", true);
        net.addView(head("DHCP"));
        dhcpState = text("Log in to read them.", 14);
        net.addView(dhcpState);
        LinearLayout dr = new LinearLayout(a);
        noNet = btn(dr, DhcpGw.LABEL);
        undo = btn(dr, "Undo");
        net.addView(dr);
        noNet.setEnabled(false);
        undo.setEnabled(false);
        alsoDns = new android.widget.CheckBox(a);
        alsoDns.setText("Also don't give out DNS (option 6), if phones still try to use the node for names");
        alsoDns.setTextSize(13);
        net.addView(alsoDns);
        net.addView(small(DhcpGw.HELP + " Every device that gets an address from this node is affected (its WiFi, Ethernet or USB). "
                + "Undo puts back exactly what was there before."));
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
        // Use a custom gateway: give out another address than the node's (.1) as router (and DNS)
        TextView cgh = text(DhcpGw.CUSTOM_LABEL, 15);
        cgh.setTypeface(null, android.graphics.Typeface.BOLD);
        cgh.setPadding(0, (int) (10 * dp), 0, 0);
        net.addView(cgh);
        LinearLayout cr = new LinearLayout(a);
        cr.setGravity(android.view.Gravity.CENTER_VERTICAL);
        customIp = new android.widget.EditText(a);
        customIp.setSingleLine(true);
        customIp.setInputType(android.text.InputType.TYPE_CLASS_PHONE); // digits and dots on every keyboard
        customIp.setHint("10.41.0.1");
        customIp.setText("10.41.0.1");
        cr.addView(customIp, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        Button cTest = btn(cr, "Test");
        customApply = btn(cr, "Apply");
        customApply.setEnabled(false);
        net.addView(cr);
        customDns = new android.widget.CheckBox(a);
        customDns.setText("Give it out as DNS too (option 6)");
        customDns.setTextSize(13);
        customDns.setChecked(true);
        net.addView(customDns);
        customState = small("Log in to use it.");
        net.addView(customState);
        customBack = new Button(a);
        customBack.setAllCaps(false);
        customBack.setText("Back to default (the node itself)");
        net.addView(customBack);
        customBack.setEnabled(false);
        net.addView(small("For a gateway that is not at the usual .1 (e.g. moved to 10.41.0.22): this node's DHCP tells devices to use "
                + "that address as their router. It replaces \"" + DhcpGw.LABEL + "\" (one or the other). If the node itself has a "
                + "gateway / DNS set, they move too. What was there is saved for Undo. Test checks the address answers first."));
        cTest.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                testCustom();
            }
        });
        customApply.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                applyCustomClicked();
            }
        });
        customBack.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                customBackClicked();
            }
        });

        addDns(net);
        addHd01(box).addView(usbBox); // USB connection lives in the Heltec section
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
        String h = App.ubus != null && App.nodeHost != null ? App.nodeHost : target(); // the connected node, else the picked / found one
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

    private LinearLayout addHd01(LinearLayout box) {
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
        return s;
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

    private final List<android.widget.Spinner> connPick = new ArrayList<android.widget.Spinner>();
    private final List<TextView> connLink = new ArrayList<TextView>();
    private String lastLink = "";

    /** The top line: which WiFi / USB link this phone is on, its address and gateway (for screenshots). */
    void showLink() {
        StringBuilder b = new StringBuilder();
        for (String[] l : NodeNet.links(a)) {
            String addr = (l[2].length() > 0 ? l[2] : "no address") + (l[3].length() > 0 ? ", gw " + l[3] : "");
            if (l[0].equals("wifi")) {
                String ss = NodeNet.wifiSsid(a);
                b.append(b.length() > 0 ? "\n" : "").append("My WiFi: ").append(ss != null ? ss : AttachedNode.hasLocation(a)
                        ? "(name hidden: turn on Location)" : "(name hidden by Android: tap to allow)").append(" (").append(addr).append(')');
            } else if (l[0].equals("eth"))
                b.append(b.length() > 0 ? "\n" : "").append("My link: USB Ethernet ").append(l[1]).append(" (").append(addr).append(')');
            else if (l[0].equals("vpn") && Engine.get().vpnOn)
                b.append(b.length() > 0 ? "\n" : "").append("My link: VPN over USB (HT-HD01)");
        }
        if (b.length() == 0) b.append("My link: no WiFi or USB network (mobile data only, or nothing)");
        String s = b.toString();
        if (s.equals(lastLink)) return;
        lastLink = s;
        for (TextView t : connLink) t.setText(s);
    }
    private final List<String> pickHosts = new ArrayList<String>();
    private boolean filling;

    /**
     * The connection rows. Line 1: status (white; amber while looking or connecting, red on an error) and a ⟳ that looks
     * again. Line 2: the node picker ("Auto: best guess" first, then every node seen) and Connect / Disconnect.
     * A picked node is remembered for this WiFi / USB link and is never switched away from automatically.
     */
    View connRow() {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, (int) (6 * dp), 0, (int) (6 * dp));
        final TextView link = new TextView(a);
        link.setTextSize(13);
        link.setTextColor(0xffb8d8c4);
        link.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (Build.VERSION.SDK_INT >= 23 && !AttachedNode.hasLocation(a))
                    a.requestPermissions(new String[]{android.Manifest.permission.ACCESS_FINE_LOCATION}, MainActivity.REQ_LOCATION);
            }
        });
        box.addView(link);
        connLink.add(link);
        LinearLayout l1 = new LinearLayout(a);
        l1.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView t = new TextView(a);
        t.setTextSize(15);
        t.setTextColor(0xffffffff);
        l1.addView(t, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        TextView ref = new TextView(a);
        ref.setText("⟳");
        ref.setTextSize(24);
        ref.setTextColor(0xffffffff);
        ref.setPadding((int) (12 * dp), 0, (int) (6 * dp), 0);
        ref.setContentDescription("Look again");
        l1.addView(ref);
        box.addView(l1);
        LinearLayout r = new LinearLayout(a);
        r.setGravity(android.view.Gravity.CENTER_VERTICAL);
        final android.widget.Spinner sp = new android.widget.Spinner(a);
        r.addView(sp, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        Button b = new Button(a);
        b.setAllCaps(false);
        r.addView(b);
        box.addView(r);
        connText.add(t);
        connBtn.add(b);
        connPick.add(sp);
        sp.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, View v, int pos, long id) {
                if (!filling) picked(pos);
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> parent) {
            }
        });
        b.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (App.ubus != null) disconnect();
                else if (busyText != null) return;
                else {
                    String h = target();
                    if (App.sharedLogin(a) != null && h.length() > 0) connect(h, App.sharedLogin(a)[0], App.sharedLogin(a)[1]);
                    else loginDialog();
                }
            }
        });
        ref.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                lookAgain();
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
                lookAgain();
            }
        });
        showConn();
        return box;
    }

    /** ⟳ / tapping the status: look for nodes again; while connected, also check which node's WiFi this is. */
    private void lookAgain() {
        if (busyText != null) return;
        lastProbe = 0;
        probeSeen();
        if (App.ubus == null) {
            lastErr = null;
            rescan();
            wantList = true; // the node list is read when you ask (⟳ / tap), not by itself: after this scan
        } else if (App.nodeUser != null && App.nodePass != null) connect(App.nodeHost, App.nodeUser, App.nodePass);
    }

    /** The remembered pick for the link the phone is on now ("" = auto). */
    private String pickKey() {
        String ssid = NodeNet.wifiNodeName(a);
        String v = App.ubus != null ? App.nodeVia : foundVia;
        if (v != null && (v.startsWith("USB") || v.startsWith("VPN"))) return "pick_usb";
        if (ssid != null) return "pick_wifi_" + ssid;
        String srv = NodeNet.wifiDhcpServer(a);
        return "pick_wifi_srv_" + (srv != null ? srv : "");
    }

    private String pickedHost() {
        return p.getString(pickKey(), "");
    }

    /** The node Connect goes to: the picked one, else the best guess, else the last address used. */
    private String target() {
        String h = pickedHost();
        if (h.length() > 0) return h;
        if (found != null) return found;
        return p.getString(App.P_HOST, "");
    }

    private void picked(int pos) {
        String h = pos <= 0 || pos > pickHosts.size() ? "" : pickHosts.get(pos - 1);
        if (h.equals(pickedHost())) return;
        p.edit().putString(pickKey(), h).apply();
        DebugLog.i("Node: picked " + (h.length() == 0 ? "Auto (best guess)" : h) + " for " + pickKey());
        if (busyText != null) return;
        String to = h.length() > 0 ? h : (found != null ? found : null);
        if (App.ubus != null && App.nodeUser != null && App.nodePass != null) {
            if (h.length() > 0 && h.equals(App.nodeHost)) {
                App.nodeOn = null; // now a manual choice
                showConn();
                return;
            }
            // check the picked node first: if it does not answer, stay on the node that works
            final String dest = to != null ? to : App.nodeHost;
            busyText = "Checking " + nameOf(dest) + "…";
            pickErr = null;
            showConn();
            new Thread(new Runnable() {
                @Override
                public void run() {
                    final boolean ok = NodeNet.answers(a, dest) > 0;
                    App.reach.put(dest, ok);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            busyText = null;
                            if (!ok || App.ubus == null) {
                                if (!ok) pickErr = "Couldn't reach " + nameOf(dest) + ": no answer. It may be off or out of range. Still connected to "
                                        + nameOf(App.nodeHost) + ".";
                                DebugLog.i("Node: picked " + dest + " does not answer; staying on " + App.nodeHost);
                                showConn();
                                return;
                            }
                            final Ubus old = App.ubus;
                            new Thread(new Runnable() {
                                @Override
                                public void run() {
                                    try {
                                        old.logout();
                                    } catch (Exception ignored) {
                                    }
                                }
                            }).start();
                            connect(dest, App.nodeUser, App.nodePass);
                        }
                    });
                }
            }, "omt-pick").start();
        } else {
            pickErr = null;
            showConn();
        }
    }

    private volatile String pickErr;

    private volatile long lastProbe, lastQuiet;
    private volatile boolean wantList;

    /**
     * Disconnected but a node was found and a password is saved: read the mesh's node list (names and addresses) from
     * openmanetd for the picker, without connecting. Only on ⟳ / tapping the status.
     */
    private void quietNodeList() {
        final String h = found;
        final String[] login = App.sharedLogin(a) != null ? App.sharedLogin(a) : App.savedLogin(a);
        if (App.ubus != null || h == null || login == null || System.currentTimeMillis() - lastQuiet < 3000) return;
        lastQuiet = System.currentTimeMillis();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    OmApi api = new OmApi(h, 6000);
                    api.login(login[0], login[1]);
                    org.json.JSONArray ln = api.call(OmApi.NODES + "ListNodes", new JSONObject()).optJSONArray("nodes");
                    int n = 0;
                    for (int i = 0; ln != null && i < ln.length(); i++) {
                        JSONObject o = ln.optJSONObject(i);
                        if (o == null || o.optString("ipaddr", "").length() == 0) continue;
                        App.seen(o.optString("ipaddr"), MeshNodeList.clean(o.optString("hostname", "")));
                        n++;
                    }
                    try {
                        JSONObject topo = api.call(OmApi.TOPOLOGY + "GetMeshTopology", new JSONObject()).optJSONObject("topology");
                        org.json.JSONArray tn = topo == null ? null : topo.optJSONArray("nodes");
                        for (int i = 0; tn != null && i < tn.length(); i++)
                            if (tn.optJSONObject(i) != null && tn.optJSONObject(i).optBoolean("isSelf")) App.seen(h, MeshNodeList.clean(tn.optJSONObject(i).optString("hostname", "")));
                    } catch (Exception ignored) {
                    }
                    DebugLog.i("Node picker: read " + n + " node(s) from " + h + " without connecting");
                    lastProbe = 0; // check the new ones once
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            showConn();
                        }
                    });
                } catch (Exception e) {
                    DebugLog.i("Node picker: node list from " + h + ": " + e.getMessage());
                }
            }
        }, "omt-quietlist").start();
    }

    /** Every 20 s at most: which seen nodes answer (any of ports 80, 22, 443, 8080), in the background. */
    private void probeSeen() {
        if (System.currentTimeMillis() - lastProbe < 3000) return;
        lastProbe = System.currentTimeMillis();
        final List<String> hosts;
        synchronized (App.seenNodes) {
            hosts = new ArrayList<String>(App.seenNodes.keySet());
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                final java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(hosts.size());
                final boolean[] changed = {false};
                for (final String h : hosts)
                    new Thread(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                boolean ok = NodeNet.answers(a, h) > 0;
                                Boolean was = App.reach.put(h, ok);
                                if (was == null || was != ok) {
                                    changed[0] = true;
                                    DebugLog.i("Node picker: " + h + (ok ? " answers" : " no answer"));
                                }
                            } finally {
                                done.countDown();
                            }
                        }
                    }, "omt-probe").start();
                try {
                    done.await(10, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                }
                if (changed[0]) ui.post(new Runnable() {
                    @Override
                    public void run() {
                        showConn();
                    }
                });
            }
        }, "omt-probes").start();
    }

    private String nameOf(String h) {
        if (h == null) return "";
        synchronized (App.seenNodes) {
            String n = App.seenNodes.get(h);
            return n != null && n.length() > 0 ? n + " (" + h + ")" : h;
        }
    }

    /** Fills the node pickers: "Auto: best guess", then the nodes seen (connected, found, checked, last used). */
    private void fillPickers() {
        App.loadSeen(a);
        if (App.ubus != null) App.seen(App.nodeHost, App.nodeName);
        for (String[] c : NodeNet.lastCands) if (NodeNet.privateV4(c[0]) && (c[0].equals(found) || c[0].equals(App.nodeHost))) App.seen(c[0], null);
        if (found != null) App.seen(found, null);
        String last = p.getString(App.P_HOST, "");
        if (last.length() > 0) App.seen(last, null);
        String pick = pickedHost();
        if (pick.length() > 0) App.seen(pick, null);
        List<String> labels = new ArrayList<String>();
        pickHosts.clear();
        String guess = App.ubus != null && pick.length() == 0 ? (App.nodeName != null ? App.nodeName : App.nodeHost) : found;
        labels.add("Auto" + (guess != null ? ": " + guess : " (best guess)"));
        List<String[]> rows = new ArrayList<String[]>();
        synchronized (App.seenNodes) {
            for (java.util.Map.Entry<String, String> e : App.seenNodes.entrySet()) rows.add(new String[]{e.getKey(), e.getValue()});
        }
        for (int pass = 0; pass < 3; pass++) // answering first, then not checked yet, then no answer
            for (String[] e : rows) {
                boolean live = App.ubus != null && e[0].equals(App.nodeHost);
                Boolean ok = live ? Boolean.TRUE : App.reach.get(e[0]);
                if ((ok == Boolean.TRUE ? 0 : ok == null ? 1 : 2) != pass) continue;
                pickHosts.add(e[0]);
                String how = live ? via(App.nodeVia) : e[0].equals(found) ? via(foundVia) : " via the mesh";
                if (ok == Boolean.FALSE) how = ": no answer (off or out of range)";
                labels.add((e[1].length() > 0 ? e[1] + " (" + e[0] + ")" : e[0]) + how);
            }
        if (lastProbe == 0) probeSeen(); // once at start; after that only ⟳ (keeps mesh traffic down)
        App.saveSeen(a);
        int sel = pick.length() == 0 ? 0 : pickHosts.indexOf(pick) + 1;
        filling = true;
        for (android.widget.Spinner sp : connPick) {
            android.widget.ArrayAdapter<String> ad = new android.widget.ArrayAdapter<String>(a, android.R.layout.simple_spinner_item, labels);
            ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
            sp.setAdapter(ad);
            sp.setSelection(Math.max(0, sel), false);
            sp.setEnabled(busyText == null);
        }
        ui.post(new Runnable() {
            @Override
            public void run() {
                filling = false;
            }
        });
    }

    /** Fills the DHCP and Heltec sections from the existing login (no new login), e.g. after the screen was rebuilt. */
    void readIfConnected() {
        final Ubus x = App.ubus;
        if (x == null) return;
        nodeInfo.setVisibility(View.VISIBLE);
        if (nodeInfo.getText().length() == 0) nodeInfo.setText("Logged in to " + App.nodeHost + (App.nodeName != null ? "\nName: " + App.nodeName : ""));
        new Thread(new Runnable() {
            @Override
            public void run() {
                readDhcp();
                readHd();
            }
        }, "omt-reread").start();
    }

    /** Runs on the UI thread after every successful connect (My mesh reads the mesh). */
    void whenConnected(Runnable r) {
        onConnect.add(r);
    }

    private void showConn() {
        String s, b;
        if (App.ubus != null && busyText == null) {
            s = "Connected to " + (App.nodeName != null ? App.nodeName + " (" + App.nodeHost + ")" : App.nodeHost) + via(App.nodeVia);
            if (App.nodeVia != null && App.nodeVia.toLowerCase(Locale.US).contains("wifi")) {
                if (App.nodeOn == null) {
                    if (h0(App.nodeHost).equals(pickedHost())) s += " (picked by you)";
                } else if (App.nodeOn.length() == 0) s += ", the node whose WiFi you're on";
                else s += " (" + App.nodeOn + ")";
            }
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
        boolean err = App.ubus == null && busyText == null && lastErr != null;
        if (err) s += "\n" + lastErr;
        if (App.ubus != null && busyText == null && pickErr != null) {
            s += "\n" + pickErr;
            err = true;
        }
        int col = err ? 0xffff5252 : (busyText != null || (scanning && App.ubus == null)) ? 0xffffc107 : 0xffffffff;
        for (TextView t : connText) {
            t.setText(s);
            t.setTextColor(col);
        }
        fillPickers();
        lastLink = "";
        showLink();
        for (Button x : connBtn) {
            x.setText(b);
            x.setEnabled(busyText == null);
        }
    }

    private static String h0(String s) {
        return s == null ? "" : s;
    }

    private static String via(String v) {
        if (v == null || v.length() == 0) return "";
        if (v.startsWith("USB")) return " via USB";
        if (v.startsWith("WiFi")) return " via WiFi";
        return " via " + v;
    }

    /** Called every few seconds while the app is open: only the local status (no network traffic). */
    void tick() {
        showLink();
    }

    /** Page opened, or a USB device plugged in / out: look for the node once (no timer; ⟳ looks again). */
    void lookOnce() {
        showLink();
        if (App.ubus == null && !scanning && busyText == null) rescan();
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
                        if (wantList) {
                            wantList = false;
                            quietNodeList();
                        }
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
        final EditText host = edit("node address", target(), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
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
        busyText = "Connecting to " + nameOf(h) + "…";
        pickErr = null;
        showConn();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String out = doLogin(h, u, pw);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        busyText = null;
                        if (App.ubus == null && out.startsWith("No answer")) {
                            App.reach.put(h, false);
                            String why = out.indexOf('(') > 0 && out.lastIndexOf(')') > out.indexOf('(') ? out.substring(out.indexOf('(') + 1, out.lastIndexOf(')')) : out;
                            if (why.startsWith("No answer (") && why.endsWith(")")) why = why.substring(11, why.length() - 1);
                            lastErr = "Couldn't reach " + nameOf(h) + ": no answer (" + why
                                    + "). It may be off or out of range: pick another node or Auto.";
                        } else lastErr = App.ubus != null ? null : out.split("\n")[0] + " Hold Connect to change the address or password.";
                        if (App.ubus != null) App.reach.put(App.nodeHost, true);
                        nodeInfo.setVisibility(App.ubus != null ? View.VISIBLE : View.GONE);
                        nodeInfo.setText(out);
                        showConn();
                        if (App.ubus != null) for (Runnable r : onConnect) r.run();
                        else if (out.startsWith("Login refused")) loginRefused(out, h);
                        if (App.ubus != null && App.nodeOn != null && App.nodeOn.startsWith("couldn't tell")) askLocation();
                    }
                });
                readDhcp();
                readHd();
            }
        }, "omt-login").start();
    }

    /** Once: offer location permission, which lets Android show the WiFi name (localnet<node>) and BSSID. */
    private void askLocation() {
        if (Build.VERSION.SDK_INT < 23 || AttachedNode.hasLocation(a)) return;
        final android.content.SharedPreferences p = App.prefs(a);
        if (p.getBoolean("askedLocation", false)) return;
        p.edit().putBoolean("askedLocation", true).apply();
        new AlertDialog.Builder(a).setTitle("Which node's WiFi are you on?")
                .setMessage("The app couldn't tell which node's WiFi this phone is on: on a mesh, the address and gateway can come from another node.\n\n"
                        + "Android shows the WiFi name (localnet<node>) to apps only with location permission. Allow it to know which node's WiFi you're on? "
                        + "The app does not use your location for anything else.")
                .setPositiveButton("Allow", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        a.requestPermissions(new String[]{android.Manifest.permission.ACCESS_FINE_LOCATION}, MainActivity.REQ_LOCATION);
                    }
                }).setNegativeButton("Not now", null).show();
    }

    /** After location permission: log in again so the check can use the WiFi name. */
    void locationGranted() {
        lastLink = "";
        showLink();
        if (App.ubus != null && App.nodeHost != null && App.nodeUser != null) connect(App.nodeHost, App.nodeUser, App.nodePass);
    }

    /** A refused login: why, then the saved password again, type one, or cancel. */
    private void loginRefused(String why, final String h) {
        final String[] saved = App.savedLogin(a);
        AlertDialog.Builder b = new AlertDialog.Builder(a).setTitle("Login failed").setMessage(why)
                .setNeutralButton("Enter password", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        loginDialog();
                    }
                }).setNegativeButton("Cancel", null);
        if (saved != null) b.setPositiveButton("Try again with saved password", new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface d, int w) {
                connect(h, saved[0], saved[1]);
            }
        });
        b.show();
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
        App.setSharedLogin(u, pw); // kept for the app session: Disconnect + Connect, Change the mesh, all runs
        DebugLog.i("Node: logged in to " + h + " via " + NodeNet.lastRoute);
        StringBuilder s = new StringBuilder("Logged in to " + h + " (" + NodeNet.lastRoute + ")");
        App.nodeOn = null;
        try {
            App.nodeName = x.call("system", "board", null).optString("hostname", null);
        } catch (Exception ignored) {
        }
        boolean manual = h.equals(pickedHost());
        if (manual) DebugLog.i("Node: " + h + " was picked by hand: no automatic switch");
        if (!manual && App.nodeVia != null && App.nodeVia.toLowerCase(Locale.US).contains("wifi")) {
            // the DHCP server / gateway can be another node (every node's DHCP answers across the mesh): check
            AttachedNode.Result r = AttachedNode.find(a, x, h, App.nodeName, u, pw);
            if (r.ubus != null) {
                String was = App.nodeName != null ? App.nodeName + " (" + h + ")" : h;
                x.logout();
                x = r.ubus;
                App.ubus = x;
                App.nodeHost = r.host;
                App.nodeVia = r.name + "'s WiFi";
                App.nodeOn = "";
                DebugLog.i("Node: switched from " + was + " to " + r.host + " (" + r.name + "), the node whose WiFi this phone is on");
                s = new StringBuilder("Logged in to " + r.host + ": switched from " + was + ", because this phone is on " + r.name + "'s WiFi");
            } else {
                App.nodeOn = r.known && r.note == null ? "" : r.note;
            }
        }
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

    private android.widget.CheckBox alsoDns;
    private volatile DhcpGw.State dhcp;

    // ---------------------------------------------------------------- upstream DNS servers

    private TextView dnsState, dnsTestOut;
    private final EditText[] dnsBox = new EditText[3];
    private EditText dnsTestName;
    private Button dnsApply, dnsBack, dnsTest;
    private volatile String dnsReadFor;

    private void addDns(LinearLayout parent) {
        LinearLayout s = section(parent, "DNS servers (upstream)", "omdns", false);
        dnsState = text("Log in to read them.", 14);
        s.addView(dnsState);
        String[] hint = {"Primary (e.g. your home router)", "Secondary", "Tertiary"};
        for (int i = 0; i < 3; i++) {
            dnsBox[i] = edit(hint[i], "", InputType.TYPE_CLASS_PHONE);
            s.addView(dnsBox[i]);
        }

        LinearLayout r = new LinearLayout(a);
        dnsApply = btn(r, "Apply");
        dnsBack = btn(r, "Back to what it was");
        s.addView(r);
        s.addView(small("Where this node sends names it doesn't know. Normally it asks every server from its uplink at once (a typed "
                + "one like 1.1.1.1 plus the router's), so a public server can answer \"no such name\" for a home name. Apply makes "
                + "these the only ones, asked in order. Leave all three empty and Apply to go back to automatic. What was "
                + "there is saved for Back. Most useful on the gateway. Note: OpenWrt answers .lan names itself and doesn't forward "
                + "them, so a home name like myserver.lan may still say \"no such name\": Test shows it."));
        LinearLayout tr = new LinearLayout(a);
        tr.setGravity(android.view.Gravity.CENTER_VERTICAL);
        dnsTestName = edit("name to look up, e.g. myserver.lan", p.getString("dnsTestName", ""), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        tr.addView(dnsTestName, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        dnsTest = btn(tr, "Test");
        s.addView(tr);
        dnsTestOut = small("Test looks the name up through this node, as a phone on the mesh would.");
        s.addView(dnsTestOut);
        dnsApply.setEnabled(false);
        dnsBack.setEnabled(false);
        dnsTest.setEnabled(false);
        dnsApply.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dnsApplyClicked();
            }
        });
        dnsBack.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dnsBackClicked();
            }
        });
        dnsTest.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dnsTestClicked();
            }
        });
    }

    private void readDns() {
        final Ubus x = App.ubus;
        final String h = App.nodeHost;
        DnsUp.State st = null;
        String err = null;
        if (x != null) try {
            st = DnsUp.read(x);
        } catch (Exception e) {
            err = e.getMessage();
        }
        final DnsUp.State s = st;
        final String why = err;
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (dnsState == null) return;
                boolean on = x != null && s != null;
                dnsApply.setEnabled(on);
                dnsTest.setEnabled(x != null);
                dnsBack.setEnabled(on && p.contains(DnsUp.undoKey(h)));
                if (x == null) {
                    dnsState.setText("Log in to read them.");
                    dnsReadFor = null;
                    return;
                }
                if (s == null) {
                    dnsState.setText("Could not read them: " + why);
                    return;
                }
                dnsState.setText(s.text());
                if (!h.equals(dnsReadFor)) { // fill the boxes once per node, not over what is being typed
                    dnsReadFor = h;
                    List<String> l = new ArrayList<String>(s.servers);
                    if (l.isEmpty()) for (String v : s.learned.split(",\\s*")) if (v.length() > 0) l.add(v);
                    for (int i = 0; i < 3; i++) dnsBox[i].setText(i < l.size() ? l.get(i) : "");

                }
            }
        });
    }

    private void dnsApplyClicked() {
        final Ubus x = App.ubus;
        final String h = App.nodeHost;
        if (x == null) return;
        final List<String> l = new ArrayList<String>();
        for (EditText e : dnsBox) {
            String v = e.getText().toString().trim();
            if (v.length() == 0) continue;
            if (!DnsUp.validIp(v)) {
                dnsState.setText("\"" + v + "\" is not an IP address (names can't be used as DNS servers).");
                return;
            }
            if (!l.contains(v)) l.add(v);
        }
        final String fwd = null; // forwarding a local domain: not offered
        String msg = l.isEmpty() ? "Node " + nameOfNode() + " goes back to the uplink's DNS servers (automatic)."
                : "Node " + nameOfNode() + " will send names it doesn't know to " + DnsUp.join(l) + ", in that order, and stop using the uplink's."
                + (fwd != null ? "\n\nNames ending ." + fwd + " that the node doesn't know go to " + l.get(0) + "." : "");
        new AlertDialog.Builder(a).setTitle("DNS servers")
                .setMessage(msg + "\n\nIts DNS restarts (a second or two). What is there now is saved for Back.")
                .setPositiveButton("Apply", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface di, int w) {
                        dnsState.setText("Applying…");
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                String res;
                                try {
                                    DnsUp.apply(p, x, h, l, fwd);
                                    res = null;
                                } catch (Exception e) {
                                    res = "Not applied: " + e.getMessage();
                                }
                                readDns();
                                if (res != null) {
                                    final String r = res;
                                    ui.post(new Runnable() {
                                        @Override
                                        public void run() {
                                            dnsState.setText(r);
                                        }
                                    });
                                }
                            }
                        }, "omt-dns").start();
                    }
                }).setNegativeButton("Cancel", null).show();
    }

    private String nameOfNode() {
        return App.nodeName != null ? App.nodeName + " (" + App.nodeHost + ")" : String.valueOf(App.nodeHost);
    }

    private void dnsBackClicked() {
        final Ubus x = App.ubus;
        final String h = App.nodeHost;
        if (x == null) return;
        dnsState.setText("Putting it back…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    DnsUp.undo(p, x, h);
                    dnsReadFor = null;
                } catch (final Exception e) {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            dnsState.setText("Not put back: " + e.getMessage());
                        }
                    });
                    return;
                }
                readDns();
            }
        }, "omt-dns-undo").start();
    }

    private void dnsTestClicked() {
        final Ubus x = App.ubus;
        final String n = dnsTestName.getText().toString().trim();
        if (x == null || n.length() == 0) return;
        p.edit().putString("dnsTestName", n).apply();
        dnsTestOut.setText("Looking up " + n + "…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                String r;
                try {
                    r = DnsUp.test(x, n);
                    if (r.contains("NXDOMAIN") && n.toLowerCase(Locale.US).endsWith(".lan"))
                        r += ". The node answers .lan names itself and never asks the DNS servers above for them.";
                } catch (Exception e) {
                    r = "Test failed: " + e.getMessage();
                }
                final String out = r;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        dnsTestOut.setText(out);
                    }
                });
            }
        }, "omt-dns-test").start();
    }

    private void readDhcp() {
        readDns();
        final Ubus x = App.ubus;
        if (x == null) {
            setDhcp("Log in to read them.", false, false);
            return;
        }
        try {
            final DhcpGw.State s = DhcpGw.read(x);
            dhcp = s;
            if (s.section == null) {
                setDhcp("No LAN DHCP section on this node.", false, false);
                return;
            }
            String st = "DHCP (" + s.section + "): " + (s.ignore ? "this node hands out no addresses (another node, usually the gateway, does: log in to that one)"
                    : s.text()) + "\nOptions now: " + (s.opts.length() == 0 ? "none" : s.opts.toString());
            setDhcp(st, !s.ignore, p.contains(DhcpGw.undoKey(App.nodeHost)));
            final boolean canUndo = p.contains(DhcpGw.undoKey(App.nodeHost));
            ui.post(new Runnable() {
                @Override
                public void run() {
                    noNet.setText(s.gwOff() ? "Give out the gateway again" : DhcpGw.LABEL);
                    alsoDns.setChecked(s.dnsOff());
                    String cur = s.customGw();
                    if (!customIp.hasFocus()) customIp.setText(cur != null ? cur
                            : App.nodeHost != null && App.nodeHost.startsWith("10.41.") ? App.nodeHost : "10.41.0.1");
                    customApply.setEnabled(!s.ignore);
                    customBack.setEnabled(cur != null);
                    customBack.setText(cur != null && canUndo ? "Back to default (Undo: puts back what was there)" : "Back to default (the node itself)");
                    customState.setText(s.ignore ? "This node hands out no addresses, so there is nothing to change here."
                            : cur != null ? "Now: devices are told to use " + cur + " as their gateway" + (s.customDns() != null ? ", DNS " + s.customDns() : "") + "."
                            : s.gwOff() ? "Now: no gateway given out (\"" + DhcpGw.LABEL + "\" is on). Apply replaces it."
                            : "Now: the node gives out itself as the gateway (normal).");
                }
            });
        } catch (Exception e) {
            setDhcp("Could not read the DHCP settings: " + e.getMessage(), false, false);
        }
    }

    private void setDhcp(final String text, final boolean canSet, final boolean canUndo) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                dhcpState.setText(text);
                noNet.setEnabled(canSet);
                undo.setEnabled(canUndo);
                if (!canSet) {
                    customApply.setEnabled(false);
                    customBack.setEnabled(false);
                    customState.setText(App.ubus == null ? "Log in to use it." : text);
                }
            }
        });
    }

    // ---------------------------------------------------------------- DHCP: custom gateway

    private android.widget.EditText customIp;
    private Button customApply, customBack;
    private android.widget.CheckBox customDns;
    private TextView customState;
    private volatile String testedIp; // last address Test found answering

    private static boolean meshIp(String ip) {
        return ip.matches("10\\.41\\.\\d{1,3}\\.\\d{1,3}") && Integer.parseInt(ip.split("\\.")[2]) < 256
                && Integer.parseInt(ip.split("\\.")[3]) > 0 && Integer.parseInt(ip.split("\\.")[3]) < 255;
    }

    private void testCustom() {
        final String ip = customIp.getText().toString().trim();
        if (!meshIp(ip)) {
            customState.setText("Type a mesh address, 10.41.x.y (e.g. 10.41.0.22).");
            return;
        }
        customState.setText("Testing " + ip + "…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final int port = NodeNet.answers(a, ip);
                if (port > 0) testedIp = ip;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        customState.setText(port > 0 ? "✓ " + ip + " answers (port " + port + "). Apply sends it out as the gateway."
                                : "✗ " + ip + " does not answer (tried web and SSH). Check the address, or that the gateway is on.");
                    }
                });
            }
        }, "omt-gwtest").start();
    }

    private void applyCustomClicked() {
        final DhcpGw.State s = dhcp;
        final String ip = customIp.getText().toString().trim();
        if (App.ubus == null || s == null || s.section == null) return;
        if (!meshIp(ip)) {
            customState.setText("Type a mesh address, 10.41.x.y (e.g. 10.41.0.22).");
            return;
        }
        final boolean dns = customDns.isChecked();
        final String h = App.nodeHost;
        boolean self = ip.equals(h);
        new AlertDialog.Builder(a).setTitle(DhcpGw.CUSTOM_LABEL + "?")
                .setMessage("Node " + h + "'s DHCP will tell devices to use " + ip + " as their gateway"
                        + (dns ? " and DNS server" : "") + (self ? " (that is this node itself)" : "") + "."
                        + (s.gwOff() ? "\n\n\"" + DhcpGw.LABEL + "\" is on now: this replaces it." : "")
                        + (ip.equals(testedIp) ? "\n\n✓ " + ip + " answered the test." : "\n\n⚠ " + ip + " has not answered a Test yet. Devices lose internet if nothing is there.")
                        + "\n\nIf the node itself has a gateway / DNS set, they move to " + ip + " too (its network reloads, the link may blink). "
                        + "Every device that gets an address from this node picks it up when it renews. The settings as they are now are saved on this phone for Undo.")
                .setPositiveButton("Apply", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        customState.setText("Changing…");
                        final Ubus x = App.ubus;
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                String r;
                                try {
                                    r = "✓ " + DhcpGw.applyCustom(p, x, h, ip, dns);
                                } catch (Exception e) {
                                    r = "✗ Could not change it: " + e.getMessage();
                                }
                                DebugLog.i("Node " + h + ": " + r);
                                readDhcp();
                                final String rr = r;
                                ui.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        customState.setText(rr + "\n" + customState.getText());
                                    }
                                });
                            }
                        }, "omt-gwcustom").start();
                    }
                }).setNegativeButton("Cancel", null).show();
    }

    private void customBackClicked() {
        final DhcpGw.State s = dhcp;
        if (App.ubus == null || s == null || s.customGw() == null) return;
        final String h = App.nodeHost;
        final boolean canUndo = p.contains(DhcpGw.undoKey(h));
        new AlertDialog.Builder(a).setTitle("Back to default?")
                .setMessage(canUndo ? "Put node " + h + "'s DHCP options (and its own gateway / DNS, if they were moved) back to what they were before: "
                        + p.getString(DhcpGw.undoKey(h), "") + "?"
                        : "Node " + h + " stops giving out " + s.customGw() + " and gives out itself as the gateway again (normal)?")
                .setPositiveButton("Back to default", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        final Ubus x = App.ubus;
                        customState.setText("Changing…");
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    if (canUndo) DhcpGw.undo(p, x, h);
                                    else {
                                        java.util.List<String> l = DhcpGw.wanted(s.opts, false, false);
                                        String dn = s.customDns();
                                        if (dn != null && dn.equals(s.customGw())) l.remove("6," + dn);
                                        DhcpGw.write(x, s.section, l);
                                    }
                                } catch (Exception e) {
                                    DebugLog.i("Node " + h + ": back to default failed: " + e.getMessage());
                                }
                                readDhcp();
                            }
                        }, "omt-gwback").start();
                    }
                }).setNegativeButton("Cancel", null).show();
    }

    private void noInternetClicked() {
        final DhcpGw.State s = dhcp;
        if (App.ubus == null || s == null || s.section == null) return;
        final boolean gwOff = !s.gwOff();
        final boolean dnsOff = gwOff && alsoDns.isChecked();
        new AlertDialog.Builder(a).setTitle(gwOff ? DhcpGw.LABEL + "?" : "Give out the gateway again?")
                .setMessage((gwOff ? "Node " + App.nodeHost + " stops telling devices to use it as their router (DHCP option 3)"
                        + (dnsOff ? " and stops giving out a DNS server (option 6)" : "") + ". DHCP stays on."
                        : "Node " + App.nodeHost + " gives out its gateway" + (s.dnsOff() ? " and DNS" : "") + " again (normal).")
                        + "\n\nThis affects every device that gets an address from this node (phones, laptops, its WiFi, "
                        + "Ethernet and USB), once each renews its address. The node's DHCP service restarts. The settings as "
                        + "they are now are saved on this phone for Undo.")
                .setPositiveButton(gwOff ? "Don't give it out" : "Give it out", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        applyDhcp(gwOff, dnsOff);
                    }
                }).setNegativeButton("Cancel", null).show();
    }

    private void applyDhcp(final boolean gwOff, final boolean dnsOff) {
        final Ubus x = App.ubus;
        final String h = App.nodeHost;
        dhcpState.setText("Changing…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    DhcpGw.apply(p, x, h, gwOff, dnsOff);
                } catch (Exception e) {
                    DebugLog.i("Node " + h + ": DHCP change failed: " + e.getMessage());
                }
                readDhcp();
            }
        }, "omt-dhcp").start();
    }

    private void undoDhcp() {
        final Ubus x = App.ubus;
        final String h = App.nodeHost, saved = p.getString(DhcpGw.undoKey(App.nodeHost), null);
        if (x == null || saved == null) return;
        new AlertDialog.Builder(a).setTitle("Undo").setMessage("Put node " + h + "'s DHCP options back to " + saved + "?")
                .setPositiveButton("Undo", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    DhcpGw.undo(p, x, h);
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
