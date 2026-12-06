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
    private final EditText host, user, pass;
    private final CheckBox remember, vpnMode;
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

        // --- USB connection
        box.addView(head("USB connection"));
        usbStatus = text("", 14);
        box.addView(usbStatus);
        LinearLayout r = new LinearLayout(a);
        Button connect = btn(r, "Connect");
        Button refresh = btn(r, "Refresh");
        box.addView(r);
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
        box.addView(small("Mesh has no internet: only the mesh range goes over the cable. The node's gateway and DNS are "
                + "never used for anything else, so the internet stays on WiFi / mobile data. Other apps (browser, ATAK) use "
                + "the cable by themselves when WiFi and mobile data are off; while WiFi is on, Android keeps WiFi for them."));

        vpnMode = check("Use VPN to force 10.41.x.x over USB HT-HD01", P(App.P_VPN_MODE, false));
        box.addView(vpnMode);
        box.addView(small("Off (normal): Android drives the node as wired Ethernet. On: this app drives the chip itself and a "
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
        box.addView(auto);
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
        box.addView(boot);

        // --- login
        box.addView(head("Node login"));
        host = edit("node address (blank = the one on USB)", p.getString(App.P_HOST, ""), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        user = edit("user", p.getString(App.P_USER, "root"), InputType.TYPE_CLASS_TEXT);
        pass = edit("password", p.getString(App.P_PASS, ""), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        box.addView(host);
        box.addView(user);
        box.addView(pass);
        remember = check("Remember the password on this phone", P(App.P_REMEMBER, true));
        box.addView(remember);
        LinearLayout lr = new LinearLayout(a);
        Button login = btn(lr, "Log in and read");
        box.addView(lr);
        nodeInfo = text("Not logged in.", 14);
        box.addView(nodeInfo);
        login.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                login();
            }
        });

        // --- node settings
        box.addView(head("This node's settings"));
        dhcpState = text("Log in to read them.", 14);
        box.addView(dhcpState);
        LinearLayout dr = new LinearLayout(a);
        noNet = btn(dr, "This mesh has no internet");
        undo = btn(dr, "Undo");
        box.addView(dr);
        noNet.setEnabled(false);
        undo.setEnabled(false);
        box.addView(small("\"This mesh has no internet\" stops this node handing out a gateway and DNS server with its "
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
            else s = "No HT-HD01 on the USB port. Put the node in USB mode (hold its button about 2 s) and plug it in.";
        }
        usbStatus.setText(s);
    }

    void setVpnChecked(boolean on) {
        vpnMode.setChecked(on);
    }

    // ---------------------------------------------------------------- login

    private String hostOrAuto() {
        String h = host.getText().toString().trim();
        if (h.length() > 0) return h;
        String n = NodeNet.nodeAddress(a);
        return n != null ? n : "10.41.0.1";
    }

    private void login() {
        final String h = hostOrAuto(), u = user.getText().toString().trim(), pw = pass.getText().toString();
        SharedPreferences.Editor ed = p.edit().putString(App.P_HOST, host.getText().toString().trim()).putString(App.P_USER, u)
                .putBoolean(App.P_REMEMBER, remember.isChecked());
        ed.putString(App.P_PASS, remember.isChecked() ? pw : "");
        ed.apply();
        nodeInfo.setText("Logging in to " + h + "…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String out = doLogin(h, u, pw);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        nodeInfo.setText(out);
                    }
                });
                readDhcp();
            }
        }, "omt-login").start();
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
        App.nodeHost = h;
        App.nodeUser = u;
        App.nodePass = pw;
        DebugLog.i("Node: logged in to " + h + " via " + NodeNet.lastRoute);
        StringBuilder s = new StringBuilder("Logged in to " + h + " (" + NodeNet.lastRoute + ")");
        try {
            JSONObject b = x.call("system", "board", null);
            JSONObject rel = b.optJSONObject("release");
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
        t.setTextColor(0xffb0bec5);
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
