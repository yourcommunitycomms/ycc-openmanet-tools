// SPDX-License-Identifier: Apache-2.0
package org.communitycomms.usbnet;

import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * "My mesh": the mesh as seen from the node on USB (openmanetd's own API on port 8080, the node's login from My node).
 * This first version reads: the HaLow settings (channel, mesh name, country, security) and every node with its address.
 * Changing them for the whole mesh, node by node (YCC's Mesh controller), comes next.
 */
final class MeshTab {
    private final MainActivity a;
    private final Handler ui = new Handler(Looper.getMainLooper());
    final ScrollView view;
    private final TextView radio, nodes, offHead, offline;
    private final android.widget.CheckBox hideOff;
    private final Button forgetB, unforgetB;
    private volatile MeshNodeList last;

    /** Shows the last read node list: online nodes, then the offline ones (folded away while Hide offline is on). */
    private void showList() {
        MeshNodeList l = last;
        if (l == null) return;
        nodes.setText(l.onlineText());
        boolean any = !l.offline.isEmpty();
        boolean hide = hideOff.isChecked();
        offHead.setVisibility(any ? View.VISIBLE : View.GONE);
        hideOff.setVisibility(any ? View.VISIBLE : View.GONE);
        offHead.setText((hide ? "▸ " : "▾ ") + "Offline / not seen recently (" + l.offline.size() + ")"
                + (hide ? "  – tap to show" : ""));
        offline.setVisibility(any && !hide ? View.VISIBLE : View.GONE);
        offline.setText(l.offlineText() + "\n\nOld entries the mesh still remembers (no route, or not heard from for over 5 minutes). "
                + "Change the mesh leaves them out.");
        forgetB.setVisibility(any && !hide ? View.VISIBLE : View.GONE);
        unforgetB.setVisibility(l.forgotten > 0 ? View.VISIBLE : View.GONE);
        unforgetB.setText("Show forgotten (" + l.forgotten + ")");
    }

    MeshTab(MainActivity a) {
        this.a = a;
        float dp = a.getResources().getDisplayMetrics().density;
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (12 * dp);
        box.setPadding(pad, pad / 2, pad, pad);
        box.addView(a.nodeTab().connRow()); // the same connection as My node
        Button read = new Button(a);
        read.setAllCaps(false);
        read.setText("Read the mesh again");
        box.addView(read);        box.addView(head("HaLow radio (this node)", dp));
        radio = new TextView(a);
        radio.setTextSize(14);
        radio.setTextIsSelectable(true);
        radio.setText("Connect to a node to read its mesh.");
        box.addView(radio);
        box.addView(head("Nodes", dp));
        nodes = new TextView(a);
        nodes.setTextSize(14);
        nodes.setTextIsSelectable(true);
        box.addView(nodes);
        offHead = new TextView(a);
        offHead.setTextSize(15);
        offHead.setPadding(0, (int) (10 * dp), 0, (int) (2 * dp));
        offHead.setVisibility(View.GONE);
        box.addView(offHead);
        hideOff = new android.widget.CheckBox(a);
        hideOff.setText("Hide offline nodes");
        hideOff.setChecked(App.prefs(a).getBoolean("meshHideOffline", true));
        hideOff.setVisibility(View.GONE);
        box.addView(hideOff);
        offline = new TextView(a);
        offline.setTextSize(13);
        offline.setTextColor(0xffa0a0a0);
        offline.setTextIsSelectable(true);
        box.addView(offline);
        LinearLayout fr = new LinearLayout(a);
        forgetB = new Button(a);
        forgetB.setAllCaps(false);
        forgetB.setText("Forget these offline nodes");
        unforgetB = new Button(a);
        unforgetB.setAllCaps(false);
        fr.addView(forgetB);
        fr.addView(unforgetB);
        box.addView(fr);
        forgetB.setVisibility(View.GONE);
        unforgetB.setVisibility(View.GONE);
        hideOff.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                App.prefs(MeshTab.this.a).edit().putBoolean("meshHideOffline", on).apply();
                showList();
            }
        });
        offHead.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideOff.setChecked(!hideOff.isChecked());
            }
        });
        forgetB.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final MeshNodeList l = last;
                if (l == null || l.offline.isEmpty()) return;
                new android.app.AlertDialog.Builder(MeshTab.this.a).setTitle("Forget " + l.offline.size() + " offline node(s)?")
                        .setMessage("They are hidden on this phone only (the mesh keeps its own list). A forgotten node shows "
                                + "again as soon as it is back on the mesh.\n\n" + l.offlineText())
                        .setPositiveButton("Forget", new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface d, int w) {
                                MeshNodeList.forget(App.prefs(MeshTab.this.a), l.offline);
                                read();
                            }
                        }).setNegativeButton("Cancel", null).show();
            }
        });
        unforgetB.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                MeshNodeList.unforgetAll(App.prefs(MeshTab.this.a));
                read();
            }
        });
        Button change = new Button(a);
        change.setAllCaps(false);
        change.setText("Change the mesh (every node, one by one)…");
        change.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                MeshTab.this.a.startActivity(new android.content.Intent(MeshTab.this.a, MeshCtlActivity.class));
            }
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.topMargin = pad;
        box.addView(change, clp);
        TextView next = new TextView(a);
        next.setTextSize(12);
        next.setTextColor(0xff9dbba6);
        next.setText("Every node green / red, then change the channel and width, country, mesh name, mesh password or the "
                + "mesh's IP range on all of them, one node at a time (farthest first, this node last), with a check before each "
                + "node, Retry / Skip / Stop, and Undo. It uses the login from My node; nothing is saved.");
        box.addView(next);
        read.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                read();
            }
        });
        a.nodeTab().whenConnected(new Runnable() {
            @Override
            public void run() {
                read();
            }
        });
        view = new ScrollView(a);
        view.addView(box);
    }

    private static TextView head(String s, float dp) {
        TextView t = new TextView(App.ctx);
        t.setText(s);
        t.setTextSize(18);
        t.setTypeface(null, android.graphics.Typeface.BOLD);
        t.setPadding(0, (int) (14 * dp), 0, (int) (4 * dp));
        return t;
    }

    private void set(final TextView t, final String s) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                t.setText(s);
            }
        });
    }

    void read() {
        final String h = App.nodeHost, u = App.nodeUser, pw = App.nodePass;
        if (h == null) {
            radio.setText("Not connected: tap Connect above.");
            return;
        }
        radio.setText("Reading " + h + "…");
        nodes.setText("");
        new Thread(new Runnable() {
            @Override
            public void run() {
                OmApi api = new OmApi(h, 6000);
                try {
                    api.login(u, pw);
                } catch (OmApi.ApiException e) {
                    set(radio, e.loginFailed() ? "openmanetd refused the login on " + h + "." : "openmanetd on " + h + ":8080: " + e.getMessage());
                    return;
                } catch (Exception e) {
                    set(radio, "Login failed: " + e.getMessage());
                    return;
                }
                try {
                    String name = api.radioName("WIFI_BAND_S1G");
                    if (name == null) set(radio, "No HaLow radio on this node.");
                    else {
                        JSONObject s = api.radioSettings(name).optJSONObject("settings");
                        if (s == null) s = new JSONObject();
                        StringBuilder b = new StringBuilder();
                        b.append("Radio ").append(name);
                        b.append("\nChannel ").append(s.optString("channel", "?"));
                        b.append("\nMesh name ").append(s.optString("meshId", "?"));
                        b.append("\nCountry ").append(s.optString("country", "?"));
                        b.append("\nSecurity ").append(s.optString("encryption", "?").replace("WIFI_ENCRYPTION_", ""));
                        try {
                            JSONObject st = api.radioStatus(name);
                            if (st != null) {
                                int f = st.optInt("frequency", 0);
                                b.append("\n").append(st.optBoolean("active", true) ? "Radio up" : "Radio DOWN");
                                if (f > 0) b.append(", ").append(f).append(" MHz");
                                b.append(", ").append(st.optInt("meshPeers", 0)).append(" mesh peer(s) heard");
                            }
                        } catch (Exception ignored) {
                        }
                        set(radio, b.toString());
                    }
                } catch (Exception e) {
                    set(radio, "Radio: " + e.getMessage());
                }
                try {
                    JSONObject topo = api.call(OmApi.TOPOLOGY + "GetMeshTopology", new JSONObject()).optJSONObject("topology");
                    JSONArray ln = null, nb = null;
                    try {
                        ln = api.call(OmApi.NODES + "ListNodes", new JSONObject()).optJSONArray("nodes");
                    } catch (Exception ignored) {
                    }
                    try {
                        JSONObject r = api.call("openmanet.service.v1.MeshNeighborService/ListMeshNeighbors", new JSONObject());
                        for (java.util.Iterator<String> it = r.keys(); it.hasNext() && nb == null; ) nb = r.optJSONArray(it.next());
                    } catch (Exception ignored) {
                    }
                    if (ln != null) DebugLog.i("My mesh: ListNodes " + (ln.toString().length() > 400 ? ln.toString().substring(0, 400) + "…" : ln));
                    last = MeshNodeList.build(topo, ln, nb, App.prefs(a));
                    for (MeshNodeList.Entry e : last.online) if (e.ip.length() > 0) App.seen(e.ip, e.name);
                    for (MeshNodeList.Entry e : last.offline) if (e.ip.length() > 0) {
                        App.seen(e.ip, e.name);
                        if (!App.reach.containsKey(e.ip)) App.reach.put(e.ip, false);
                    }
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            showList();
                        }
                    });
                } catch (Exception e) {
                    set(nodes, "Node list: " + e.getMessage());
                }
                api.logout();
            }
        }, "omt-mesh").start();
    }
}
