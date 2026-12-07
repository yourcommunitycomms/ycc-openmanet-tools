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
    private final TextView radio, nodes;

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
        TextView next = new TextView(a);
        next.setTextSize(12);
        next.setTextColor(0xff9dbba6);
        next.setPadding(0, pad, 0, 0);
        next.setText("Coming next: change the channel, width, mesh name and password for the whole mesh, node by node (with "
                + "Retry / Skip / Undo, as in YCC's Mesh controller), and change the mesh's IP range.");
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
                    Map<String, String> list = new LinkedHashMap<String, String>();
                    JSONObject topo = api.call(OmApi.TOPOLOGY + "GetMeshTopology", new JSONObject()).optJSONObject("topology");
                    JSONArray tn = topo == null ? null : topo.optJSONArray("nodes");
                    for (int i = 0; tn != null && i < tn.length(); i++) {
                        JSONObject o = tn.getJSONObject(i);
                        list.put(o.optString("hostname", o.optString("mac", "?")), o.optString("mac", ""));
                    }
                    Map<String, String> ips = new LinkedHashMap<String, String>();
                    try {
                        JSONArray ln = api.call(OmApi.NODES + "ListNodes", new JSONObject()).optJSONArray("nodes");
                        for (int i = 0; ln != null && i < ln.length(); i++) {
                            JSONObject o = ln.getJSONObject(i);
                            ips.put(o.optString("hostname", ""), o.optString("ipaddr", ""));
                            if (!list.containsKey(o.optString("hostname", ""))) list.put(o.optString("hostname", ""), o.optString("mac", ""));
                        }
                    } catch (Exception ignored) {
                    }
                    StringBuilder b = new StringBuilder();
                    for (Map.Entry<String, String> e : list.entrySet()) {
                        String ip = ips.get(e.getKey());
                        b.append("• ").append(e.getKey()).append(ip != null && ip.length() > 0 ? "  " + ip : "")
                                .append(e.getValue().length() > 0 ? "  (" + e.getValue() + ")" : "").append('\n');
                    }
                    set(nodes, list.isEmpty() ? "No nodes reported." : list.size() + " node(s):\n" + b);
                } catch (Exception e) {
                    set(nodes, "Node list: " + e.getMessage());
                }
                api.logout();
            }
        }, "omt-mesh").start();
    }
}
