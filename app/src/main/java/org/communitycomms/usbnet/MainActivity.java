// SPDX-License-Identifier: Apache-2.0
package org.communitycomms.usbnet;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.net.Uri;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.util.List;

/** One screen: status, Start / Stop, Ping node, VPN on / off, share the debug log. */
public final class MainActivity extends Activity implements Engine.StatusListener, DebugLog.Listener {
    private static final String ACTION_PERM = "org.communitycomms.usbnet.USB_PERMISSION";
    private static final int REQ_VPN = 7;
    private UsbManager um;
    private TextView status, log;
    private ScrollView logScroll;
    private EditText route, updUrl;
    private TextView updNote;
    private String[] updFound;
    private CheckBox autoVpn, promisc, vendor, devAuto;
    private Button start, vpn;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;

    private final BroadcastReceiver usbRx = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            String a = i.getAction();
            UsbDevice d = i.getParcelableExtra(UsbManager.EXTRA_DEVICE);
            if (ACTION_PERM.equals(a)) {
                boolean ok = i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
                DebugLog.i("USB permission " + (ok ? "granted" : "refused"));
                if (ok && d != null) {
                    if (vpnMode()) startEngine(d);
                    else goNative(d);
                }
                refresh();
            } else if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(a)) {
                DebugLog.i(d == null ? "USB device plugged in" : String.format("USB device plugged in: %04x:%04x", d.getVendorId(), d.getProductId()));
                refresh();
                if (nodeTab != null) {
                    nodeTab.lookOnce();
                    // the node's wired link and address take a while after plugging in: two one-off looks, no timer
                    for (int ms : new int[]{10000, 25000})
                        ui.postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                nodeTab.lookOnce();
                            }
                        }, ms);
                }
                if (Engine.isOurs(d) && !Engine.get().running()) plugged();
            } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(a) && Engine.isOurs(d)) {
                DebugLog.i("USB device unplugged");
                if (nodeTab != null) ui.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        nodeTab.lookOnce();
                    }
                }, 1500);
                UsbVpnService.stopIt();
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        Engine.get().stop();
                    }
                }).start();
            }
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        App.init(this);
        um = (UsbManager) getSystemService(USB_SERVICE);
        prefs = getSharedPreferences("usbnet", MODE_PRIVATE);
        float dp = getResources().getDisplayMetrics().density;
        int pad = (int) (12 * dp);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        TextView about = new TextView(this);
        about.setText("Advanced: the app's own USB driver for the HT-HD01 V2's CoreChips SR9900 (used by VPN mode), tests, "
                + "log and updates. Normal use needs nothing here: My node > Connect.");
        about.setTextSize(13);
        root.addView(about);

        status = new TextView(this);
        status.setTextSize(15);
        status.setPadding(0, pad / 2, 0, pad / 2);
        root.addView(status);

        LinearLayout r1 = new LinearLayout(this);
        start = button(r1, "Start");
        Button ping = button(r1, "Ping node");
        vpn = button(r1, "VPN on");
        root.addView(r1);

        LinearLayout r2 = new LinearLayout(this);
        TextView rl = new TextView(this);
        rl.setText("Mesh range: ");
        r2.addView(rl);
        route = new EditText(this);
        route.setSingleLine(true);
        route.setInputType(InputType.TYPE_CLASS_TEXT);
        route.setHint("from DHCP, e.g. 10.41.0.0/16");
        route.setText(prefs.getString("route", ""));
        r2.addView(route, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        root.addView(r2);

        autoVpn = new CheckBox(this);
        autoVpn.setText("Turn the VPN on by itself once the node gives an address");
        if (!prefs.getBoolean("vpnPrefsReset1", false)) // the old helper defaulted to VPN on by itself: off once on upgrade
            prefs.edit().putBoolean("autoVpn", false).putBoolean(App.P_VPN_MODE, false).putBoolean("vpnPrefsReset1", true).apply();
        autoVpn.setChecked(prefs.getBoolean("autoVpn", false));
        root.addView(autoVpn);
        promisc = new CheckBox(this);
        promisc.setText("Debug: receive every frame on the cable (promiscuous)");
        promisc.setChecked(prefs.getBoolean("promisc", false));
        root.addView(promisc);
        vendor = new CheckBox(this);
        vendor.setText("Debug: SR9900 vendor mode instead of standard CDC-ECM (Stop, then Start)");
        vendor.setChecked(prefs.getBoolean("vendorMode", false));
        root.addView(vendor);

        LinearLayout r4 = new LinearLayout(this);
        TextView ul = new TextView(this);
        ul.setText("Updates from: ");
        r4.addView(ul);
        updUrl = new EditText(this);
        updUrl.setSingleLine(true);
        updUrl.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        updUrl.setHint("http://SERVER:8647/YCC/Updates/usbeth/");
        updUrl.setText(prefs.getString("updateUrl", BuildConfig.UPDATE_URL));
        r4.addView(updUrl, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        Button upd = new Button(this);
        upd.setText("Check for updates");
        upd.setAllCaps(false);
        r4.addView(upd);
        root.addView(r4);
        updNote = new TextView(this);
        updNote.setTextColor(0xfff0c75e);
        updNote.setTextSize(15);
        updNote.setVisibility(View.GONE);
        root.addView(updNote);
        upd.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                save();
                checkUpdate(true);
            }
        });
        updNote.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (updFound == null) return;
                Updater.download(MainActivity.this, updUrl.getText().toString(), updFound[1]);
            }
        });

        LinearLayout r3 = new LinearLayout(this);
        LinearLayout r5 = new LinearLayout(this);
        Button runAll = button(r5, "Run all tests");
        Button nativeT = button(r5, "Native Ethernet test");
        root.addView(r5);
        devAuto = new CheckBox(this);
        devAuto.setText("Run all tests the first time a new version opens");
        devAuto.setChecked(prefs.getBoolean("devAuto", BuildConfig.DEV_AUTO));
        root.addView(devAuto);
        runAll.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                save();
                if (TestService.busy()) DebugLog.i("Tests: already running");
                else TestService.start(MainActivity.this, "button");
            }
        });
        nativeT.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                save();
                final UsbDevice d = Engine.find(um);
                if (d == null || !um.hasPermission(d) || Build.VERSION.SDK_INT < 21) {
                    DebugLog.i("Native test: needs the node plugged in and allowed (tap Start once), Android 5+");
                    return;
                }
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        NativeTest.run(MainActivity.this, um, d, null);
                    }
                }, "usbnet-native").start();
            }
        });

        Button share = button(r3, "Share log");
        Button help = button(r3, "Help");
        Button clear = button(r3, "Clear log");
        root.addView(r3);

        logScroll = new ScrollView(this);
        log = new TextView(this);
        log.setTextSize(11);
        log.setTypeface(android.graphics.Typeface.MONOSPACE);
        log.setTextIsSelectable(true);
        logScroll.addView(log);
        root.addView(logScroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        // Tabs: My node, My mesh, Advanced (the screen above)
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        LinearLayout tabs = new LinearLayout(this);
        final Button[] tb = {button(tabs, "My node"), button(tabs, "My mesh"), button(tabs, "Advanced")};
        outer.addView(tabs);
        root.removeView(updNote);
        updNote.setPadding(pad, 0, pad, 0);
        outer.addView(updNote);
        final android.widget.FrameLayout content = new android.widget.FrameLayout(this);
        outer.addView(content, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        nodeTab = new NodeTab(this);
        meshTab = new MeshTab(this);
        nodeTab.readIfConnected(); // the screen was rebuilt (rotation, app reopened) while still logged in
        final View[] pages = {nodeTab.view, meshTab.view, root};
        for (View pg : pages) content.addView(pg);
        for (int k = 0; k < 3; k++) {
            final int idx = k;
            tb[k].setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showTab(tb, pages, idx);
                }
            });
        }
        showTab(tb, pages, prefs.getInt("tab", 0));
        setContentView(outer);
        if (Build.VERSION.SDK_INT >= 11 && getActionBar() != null) { // the logo in the title bar, as YCC
            getActionBar().setDisplayShowHomeEnabled(true);
            getActionBar().setIcon(R.drawable.ic_launcher);
        }

        start.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                save();
                if (Engine.get().running()) {
                    UsbVpnService.stopIt();
                    new Thread(new Runnable() {
                        @Override
                        public void run() {
                            Engine.get().stop();
                        }
                    }).start();
                } else connect();
            }
        });
        ping.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final NetStack s = Engine.get().stack();
                if (s == null || s.lease() == null) {
                    DebugLog.i("ping: no address yet");
                    return;
                }
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        NetStack.Lease l = s.lease();
                        DebugLog.i(s.ping(l.router != 0 ? l.router : l.server));
                    }
                }).start();
            }
        });
        vpn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                save();
                if (Engine.get().vpnOn) UsbVpnService.stopIt();
                else askVpn();
            }
        });
        share.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                shareLog();
            }
        });
        clear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                log.setText("");
            }
        });
        help.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                new AlertDialog.Builder(MainActivity.this).setTitle("Help").setMessage(
                        "1. Put the HT-HD01 in USB mode (hold its button about 2 s; in YCC: HT-HD01 v2 mods > USB-C port).\n"
                                + "2. Plug its USB-C into this phone (the phone powers the node).\n"
                                + "3. Tap Start and Allow. The app reads the chip, waits for the cable link, gets an address "
                                + "from the node (DHCP) and pings it.\n"
                                + "4. VPN on: only the mesh range (from the node, or what you type) goes through the node; the "
                                + "internet stays on WiFi / mobile data.\n\n"
                                + "Limits: Android allows one VPN at a time (another VPN app turns this off). Broadcast and "
                                + "multicast to apps through a VPN are not reliable, so apps that only find each other by "
                                + "broadcast may not see the mesh. The phone's USB port must power the node.\n\n"
                                + "Share log sends the debug log by any app (email, chat, files). The log shows each step the "
                                + "chip answered, so a failure can be fixed.\n\n"
                                + "Updates: the address is the folder holding version.txt and the APK (GitHub releases by default, or a YCC files server: .../YCC/Updates/usbeth/). "
                                + "It checks once each time the app opens; a red line appears when a newer version is there.\n\n"
                                + "Open source (Apache-2.0), part of Your Community Communications. Version 0.1." + BuildConfig.VERSION_CODE + ".")
                        .setPositiveButton("OK", null).show();
            }
        });

        IntentFilter f = new IntentFilter(ACTION_PERM);
        f.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        f.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(usbRx, f, Context.RECEIVER_EXPORTED);
        else registerReceiver(usbRx, f);
        for (String l : DebugLog.all()) log.append(l + "\n");
        DebugLog.add(this);
        Engine.get().addListener(this);
        refresh();
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 9);
        if (devAuto.isChecked() && prefs.getInt("testedVersion", 0) != BuildConfig.VERSION_CODE && !TestService.busy()) {
            prefs.edit().putInt("testedVersion", BuildConfig.VERSION_CODE).apply();
            TestService.start(this, "first open of this version");
        } else {
            handleAttach(getIntent());
            checkUpdate(false);
        }
    }

    /** Looks for a newer version (by itself once per start; loud = also say when there is none). */
    private void checkUpdate(final boolean loud) {
        final String base = updUrl.getText().toString().trim();
        if (base.length() == 0) {
            if (loud) DebugLog.i("Update: type the update address first (the folder with version.txt)");
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String[] v = Updater.check(base);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (v == null) return;
                        long have = BuildConfig.VERSION_CODE, got = Long.parseLong(v[0]);
                        if (got > have) {
                            updFound = v;
                            updNote.setText("Update available: 0.1." + got + " (you have 0.1." + have + "). Tap here to install.");
                            updNote.setVisibility(View.VISIBLE);
                            DebugLog.i("Update: 0.1." + got + " available (" + v[1] + ")");
                        } else {
                            updFound = null;
                            updNote.setVisibility(View.GONE);
                            if (loud) DebugLog.i("Update: up to date (0.1." + have + ")");
                        }
                    }
                });
            }
        }, "usbnet-update").start();
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        handleAttach(i);
    }

    private void handleAttach(Intent i) {
        if (i != null && UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(i.getAction())) {
            UsbDevice d = i.getParcelableExtra(UsbManager.EXTRA_DEVICE);
            if (Engine.isOurs(d) && !Engine.get().running()) {
                DebugLog.i("HT-HD01 plugged in");
                plugged();
            }
        } else if (i != null && i.getBooleanExtra("connect", false)) { // start-up notification
            i.removeExtra("connect");
            connectUsb();
        }
    }

    static final int REQ_LOCATION = 12;

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (code == REQ_LOCATION && res.length > 0 && res[0] == android.content.pm.PackageManager.PERMISSION_GRANTED && nodeTab != null) nodeTab.locationGranted();
    }

    private NodeTab nodeTab;
    private MeshTab meshTab;
    private boolean askShown;

    NodeTab nodeTab() {
        return nodeTab;
    }

    UsbManager usb() {
        return um;
    }

    boolean vpnMode() {
        return prefs.getBoolean(App.P_VPN_MODE, false);
    }

    private void showTab(Button[] tb, View[] pages, int idx) {
        if (idx < 0 || idx > 2) idx = 0;
        for (int k = 0; k < 3; k++) {
            pages[k].setVisibility(k == idx ? View.VISIBLE : View.GONE);
            tb[k].setTypeface(null, k == idx ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
            tb[k].setAlpha(k == idx ? 1f : 0.6f);
            tb[k].setTextColor(k == idx ? 0xfff0c75e : 0xffcfe3d4);
        }
        prefs.edit().putInt("tab", idx).apply();
    }

    /** A node was plugged in: connect at once ("without asking"), or ask. */
    private void plugged() {
        if (vpnMode() || prefs.getBoolean(App.P_AUTO_ATTACH, false)) {
            connectUsb();
            return;
        }
        if (askShown) return;
        askShown = true;
        new AlertDialog.Builder(this).setTitle("HT-HD01 plugged in")
                .setMessage("Connect to the node over the cable (wired Ethernet)? The internet stays on WiFi / mobile data.")
                .setPositiveButton("Connect", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        connectUsb();
                    }
                })
                .setNeutralButton("Always", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        prefs.edit().putBoolean(App.P_AUTO_ATTACH, true).apply();
                        connectUsb();
                    }
                })
                .setNegativeButton("Not now", null)
                .setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
                    @Override
                    public void onDismiss(android.content.DialogInterface d) {
                        askShown = false;
                    }
                }).show();
    }

    /** My node > Connect: native Ethernet, or the app's own driver + VPN when VPN mode is on. */
    void connectUsb() {
        if (vpnMode()) {
            connect();
            return;
        }
        UsbDevice d = Engine.find(um);
        if (d == null) {
            connect(); // logs what was found
            return;
        }
        if (um.hasPermission(d)) goNative(d);
        else {
            DebugLog.i("Asking for USB permission");
            Intent pi = new Intent(ACTION_PERM).setPackage(getPackageName());
            int fl = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
            um.requestPermission(d, PendingIntent.getBroadcast(this, 0, pi, fl | PendingIntent.FLAG_UPDATE_CURRENT));
        }
    }

    private void goNative(final UsbDevice d) {
        DebugLog.i("Connecting the node as wired Ethernet");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String r = NodeNet.goNative(MainActivity.this, um, d);
                DebugLog.i("Ethernet: " + r);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        android.widget.Toast.makeText(MainActivity.this, r, android.widget.Toast.LENGTH_LONG).show();
                        refresh();
                    }
                });
            }
        }, "omt-native").start();
    }

    /** The VPN option was ticked / unticked: hand the chip over to the other mode. */
    void vpnModeChanged(final boolean on) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                if (!on && Engine.get().running()) {
                    UsbVpnService.stopIt();
                    Engine.get().stop();
                    ChipDriver.sleep(800);
                }
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        autoVpnDone = false;
                        if (Engine.find(um) != null) connectUsb();
                        refresh();
                    }
                });
            }
        }, "omt-mode").start();
    }

    @Override
    protected void onDestroy() {
        DebugLog.remove(this);
        Engine.get().removeListener(this);
        try {
            unregisterReceiver(usbRx);
        } catch (Exception ignored) {
        }
        super.onDestroy();
    }

    private Button button(LinearLayout row, String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        row.addView(b, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        return b;
    }

    private void save() {
        prefs.edit().putString("updateUrl", updUrl.getText().toString().trim()).putString("route", route.getText().toString().trim()).putBoolean("autoVpn", autoVpn.isChecked())
                .putBoolean("promisc", promisc.isChecked()).putBoolean("vendorMode", vendor.isChecked())
                .putBoolean("devAuto", devAuto.isChecked()).apply();
    }

    private void connect() {
        UsbDevice d = Engine.find(um);
        if (d == null) {
            DebugLog.i("No HT-HD01 / CoreChips USB network chip found. Is the node in USB mode and plugged in? Devices seen:");
            for (UsbDevice x : um.getDeviceList().values())
                DebugLog.i(String.format("  %04x:%04x %s", x.getVendorId(), x.getProductId(), x.getDeviceName()));
            if (um.getDeviceList().isEmpty()) DebugLog.i("  (none: this phone may not do USB host / OTG, or the cable is charge-only)");
            refresh();
            return;
        }
        if (um.hasPermission(d)) startEngine(d);
        else {
            DebugLog.i("Asking for USB permission");
            Intent pi = new Intent(ACTION_PERM).setPackage(getPackageName());
            int fl = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
            um.requestPermission(d, PendingIntent.getBroadcast(this, 0, pi, fl | PendingIntent.FLAG_UPDATE_CURRENT));
        }
    }

    private void startEngine(final UsbDevice d) {
        Engine.get().promiscuous = promisc.isChecked();
        Engine.get().vendorMode = vendor.isChecked();
        new Thread(new Runnable() {
            @Override
            public void run() {
                Engine.get().start(um, d);
            }
        }, "usbnet-start").start();
    }

    private void askVpn() {
        NetStack s = Engine.get().stack();
        if (s == null || s.lease() == null) {
            DebugLog.i("VPN: wait for the node's address first (Start)");
            return;
        }
        Intent i = VpnService.prepare(this);
        if (i != null) startActivityForResult(i, REQ_VPN);
        else onActivityResult(REQ_VPN, RESULT_OK, null);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        if (req == REQ_VPN) {
            if (res == RESULT_OK) {
                Intent i = new Intent(this, UsbVpnService.class).putExtra(UsbVpnService.EXTRA_ROUTE, route.getText().toString().trim());
                startService(i);
            } else DebugLog.i("VPN: permission refused");
        }
    }

    private boolean autoVpnDone;

    @Override
    public void onStatus() {
        ui.post(new Runnable() {
            @Override
            public void run() {
                refresh();
                Engine e = Engine.get();
                NetStack s = e.stack();
                if (!e.running()) autoVpnDone = false;
                if ((autoVpn.isChecked() || vpnMode()) && !autoVpnDone && !e.vpnOn && s != null && s.lease() != null) {
                    autoVpnDone = true;
                    askVpn();
                }
            }
        });
    }

    @Override
    public void onLine(final String line) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                log.append(line + "\n");
                if (log.getLineCount() > 3000) log.setText("");
                logScroll.post(new Runnable() {
                    @Override
                    public void run() {
                        logScroll.fullScroll(View.FOCUS_DOWN);
                    }
                });
            }
        });
    }

    private void refresh() {
        Engine e = Engine.get();
        UsbDevice d = Engine.find(um);
        ChipDriver drv = e.driver();
        NetStack s = e.stack();
        NetStack.Lease l = s == null ? null : s.lease();
        StringBuilder b = new StringBuilder();
        b.append("USB: ").append(d == null ? "no HT-HD01 found" : String.format("found %04x:%04x", d.getVendorId(), d.getProductId())
                + (um.hasPermission(d) ? " (allowed)" : " (not allowed yet)")).append('\n');
        b.append("State: ").append(e.state).append('\n');
        if (drv != null) b.append("Chip MAC: ").append(ChipDriver.macStr(drv.mac())).append(" · link ").append(e.link ? "UP" : "down").append('\n');
        if (l != null) b.append("Address: ").append(l.describe()).append('\n');
        if (s != null) b.append("Frames in/out: ").append(s.rxFrames).append(" / ").append(s.txFrames)
                .append(" · VPN in/out: ").append(s.rxToTun).append(" / ").append(s.txFromTun).append('\n');
        b.append("VPN: ").append(e.vpnOn ? "ON" : "off");
        status.setText(b.toString());
        start.setText(e.running() ? "Stop" : "Start");
        vpn.setText(e.vpnOn ? "VPN off" : "VPN on");
        if (nodeTab != null) {
            nodeTab.refresh();
            nodeTab.tick();
        }
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            refresh();
            ui.postDelayed(this, 3000);
        }
    };

    @Override
    protected void onPause() {
        ui.removeCallbacks(tick);
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();  // a node plugged in while the app was in the background
        if (nodeTab != null) nodeTab.lookOnce(); // page load: look for the node once
        ui.removeCallbacks(tick);
        ui.postDelayed(tick, 3000);
    }

    private void shareLog() {
        try {
            File src = DebugLog.file();
            File out = new File(getExternalCacheDir() != null ? getExternalCacheDir() : getCacheDir(), "ycc-usbnet-log.txt");
            FileOutputStream o = new FileOutputStream(out);
            List<String> lines = DebugLog.all();
            for (String l : lines) o.write((l + "\n").getBytes("UTF-8"));
            o.close();
            Intent i = new Intent(Intent.ACTION_SEND).setType("text/plain");
            StringBuilder text = new StringBuilder();
            int from = Math.max(0, lines.size() - 400);
            for (int k = from; k < lines.size(); k++) text.append(lines.get(k)).append('\n');
            i.putExtra(Intent.EXTRA_SUBJECT, "YCC OpenMANET Tools log");
            i.putExtra(Intent.EXTRA_TEXT, text.toString());
            if (Build.VERSION.SDK_INT < 24) i.putExtra(Intent.EXTRA_STREAM, Uri.fromFile(out));
            startActivity(Intent.createChooser(i, "Share log"));
            DebugLog.i("log shared (" + lines.size() + " lines; file " + (src != null ? src.getAbsolutePath() : out.getAbsolutePath()) + ")");
        } catch (Exception ex) {
            DebugLog.i("share failed: " + ex);
        }
    }
    // ---------------------------------------------------------------- About (title bar menu)

    @Override
    public boolean onCreateOptionsMenu(android.view.Menu m) {
        m.add(0, 1, 0, "About");
        m.add(0, 2, 1, "Check for updates");
        return true;
    }

    static final String GITHUB_UPDATES = "https://github.com/yourcommunitycomms/ycc-openmanet-tools/releases/latest/download/";

    /** ⋮ Check for updates: the Advanced page's update server when one is set and answers, else GitHub's latest release. */
    private void menuUpdate() {
        save();
        final String adv = updUrl.getText().toString().trim();
        final boolean hasAdv = adv.length() > 0 && !Updater.folder(adv).equals(GITHUB_UPDATES);
        final AlertDialog wait = new AlertDialog.Builder(this).setTitle("Check for updates")
                .setMessage(hasAdv ? "Asking the update server…" : "Asking GitHub…").setNegativeButton("Close", null).show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                String note = "";
                String base = null;
                String[] v = null;
                if (hasAdv) {
                    v = Updater.check(adv);
                    if (v != null) base = adv;
                    else note = "The update server (" + Updater.folder(adv) + ") did not answer, so GitHub was asked instead.\n\n";
                }
                if (v == null) {
                    v = Updater.check(GITHUB_UPDATES);
                    if (v != null) base = GITHUB_UPDATES;
                }
                final String[] got = v;
                final String from = base == null ? null : base.equals(GITHUB_UPDATES) ? "GitHub (latest release)" : "your update server";
                final String fromBase = base;
                final String pre = note;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing()) return;
                        wait.dismiss();
                        long have = BuildConfig.VERSION_CODE;
                        AlertDialog.Builder b = new AlertDialog.Builder(MainActivity.this).setTitle("Check for updates");
                        if (got == null) {
                            b.setMessage(pre + "Could not reach " + (hasAdv ? "the update server or GitHub" : "GitHub")
                                    + ". Check the phone has internet (or is on the network with the update server) and try again.")
                                    .setPositiveButton("OK", null).show();
                            return;
                        }
                        final long n = Long.parseLong(got[0]);
                        if (n <= have) {
                            b.setMessage(pre + "Up to date: you have 0.1." + have + ".\nChecked: " + from
                                    + (n < have ? " (it has 0.1." + n + ")" : "") + ".").setPositiveButton("OK", null).show();
                            DebugLog.i("Update: up to date (0.1." + have + ") from " + from);
                            return;
                        }
                        b.setMessage(pre + "0.1." + n + " is available from " + from + " (you have 0.1." + have + ").\n\n"
                                + "Download it and open Android's installer? You tap Install there.")
                                .setNegativeButton("Not now", null)
                                .setPositiveButton("Download", new DialogInterface.OnClickListener() {
                                    @Override
                                    public void onClick(DialogInterface d, int w) {
                                        DebugLog.i("Update: downloading 0.1." + n + " from " + from);
                                        Updater.download(MainActivity.this, fromBase, got[1]);
                                    }
                                }).show();
                    }
                });
            }
        }, "usbnet-update-menu").start();
    }

    @Override
    public boolean onOptionsItemSelected(android.view.MenuItem it) {
        if (it.getItemId() == 2) {
            menuUpdate();
            return true;
        }
        if (it.getItemId() != 1) return super.onOptionsItemSelected(it);
        float dp = getResources().getDisplayMetrics().density;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
        int p = (int) (16 * dp);
        box.setPadding(p, p, p, 0);
        android.widget.ImageView logo = new android.widget.ImageView(this);
        logo.setImageResource(R.drawable.ic_launcher);
        box.addView(logo, new LinearLayout.LayoutParams((int) (96 * dp), (int) (96 * dp)));
        TextView t = new TextView(this);
        t.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
        t.setPadding(0, p / 2, 0, 0);
        t.setTextIsSelectable(true);
        t.setText(getString(R.string.app_name) + "\nVersion " + BuildConfig.VERSION_NAME
                + "\n\nA companion to YCC (Your Community Communications) for OpenMANET nodes and meshes: "
                + "the HT-HD01 V2 on a phone's USB-C, node fixes and mesh settings.\n\nOpen source, Apache-2.0\n"
                + "github.com/yourcommunitycomms/ycc-openmanet-tools");
        box.addView(t);
        new AlertDialog.Builder(this).setView(box).setPositiveButton("OK", null).show();
        return true;
    }
}