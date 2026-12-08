// SPDX-License-Identifier: Apache-2.0
package org.communitycomms.usbnet;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * A node that didn't come back after a Change the mesh run: first restart its HaLow radio (wifi down/up on that radio),
 * then, if it still isn't back, reboot it. Each step is confirmed (Send / Skip / Stop) and goes to whichever address of
 * the node still answers (its cable, its own Wi-Fi, USB, or the mesh). Seen 2026-12-08: a node's HaLow got stuck after a
 * channel change (it heard the mesh but every join failed) and only a reboot brought it back. Nothing is changed in the
 * node's settings. Excluded nodes are left alone.
 */
final class MeshRecover {
    private final MeshCtlActivity a;

    MeshRecover(MeshCtlActivity a) {
        this.a = a;
    }

    /** Run thread only. Returns true when the node is back (read OK) at the end. */
    boolean recover(MeshCtlActivity.Node n, int idx, int of) {
        if (a.notMine(n)) return false;
        String head = n.label() + (of > 1 ? " (" + idx + " of " + of + ")" : "");
        int ans = a.ask(head + ": not back", n.label() + " is not answering (or did not come back on the new settings).\n\n"
                        + "Restart its HaLow radio? Its settings stay as they are; the radio goes down and up (about 30 s). "
                        + "This needs a way to reach it: its cable, its own Wi-Fi, USB, or the mesh.",
                "Restart its HaLow", "Skip to Reboot", "Stop");
        if (ans == 2) return false;
        if (ans == 0) {
            a.setStatus(head + ": restarting its HaLow…");
            String r = restartRadio(n);
            if (r != null) a.ask(head + ": not restarted", r, "OK");
            else {
                if (waitBack(n, head, 60)) return true;
            }
        }
        ans = a.ask(head + ": reboot it?", n.label() + " is still not back. Reboot it? It takes 2 to 3 minutes; anything on it "
                + "(its Wi-Fi, cable, USB) drops while it restarts.", "Reboot it", "Skip", "Stop");
        if (ans != 0) return false;
        a.setStatus(head + ": rebooting…");
        String r = reboot(n);
        if (r != null) {
            a.ask(head + ": not rebooted", r, "OK");
            return false;
        }
        return waitBack(n, head, 180);
    }

    /** Waits, then reads the node (4 tries). */
    private boolean waitBack(MeshCtlActivity.Node n, String head, int secs) {
        for (int s = secs; s > 0; s--) {
            a.setStatus(head + ": waiting " + s + " s for it to come back…");
            MeshCtlActivity.sleep(1000);
        }
        for (int i = 0; i < 4; i++) {
            a.setStatus(head + ": checking…");
            if (a.recheck(n)) {
                a.setStatus(head + ": back ✓ (" + n.detail + ")");
                return true;
            }
            MeshCtlActivity.sleep(10000);
        }
        a.setStatus(head + ": still not back. It may need a power cycle.");
        return false;
    }

    /** The node's addresses to try, the known one first. */
    private static List<String> addrs(MeshCtlActivity.Node n) {
        List<String> l = new ArrayList<String>();
        if (n.ip.length() > 0) l.add(n.ip);
        for (String s : n.alts) if (!l.contains(s)) l.add(s);
        if (n.self && App.nodeHost != null && !l.contains(App.nodeHost)) l.add(App.nodeHost);
        return l;
    }

    private Ubus login(MeshCtlActivity.Node n) throws IOException {
        String user = n.pass != null ? n.user : a.user, pw = n.pass != null ? n.pass : a.pass;
        if (pw == null) throw new IOException("No login: tap Scan (or log in) first");
        IOException last = null;
        for (String h : addrs(n)) {
            try {
                Ubus u = new Ubus(h, 6000);
                u.login(user == null || user.length() == 0 ? "root" : user, pw);
                return u;
            } catch (IOException e) {
                last = e;
            }
        }
        throw last != null ? last : new IOException("no address for it");
    }

    /** null = done, else why not. */
    private String restartRadio(MeshCtlActivity.Node n) {
        Ubus u = null;
        try {
            u = login(n);
            String radio = n.radio != null && n.radio.length() > 0 ? n.radio : "radio1";
            try {
                u.call("network.wireless", "down", new JSONObject().put("device", radio));
                MeshCtlActivity.sleep(3000);
                u.call("network.wireless", "up", new JSONObject().put("device", radio));
            } catch (Ubus.UbusException e) {
                if (e.noAnswer()) return null; // the link blinked
                // No access to network.wireless: the wifi script does the same
                u.call("file", "exec", new JSONObject().put("command", "/sbin/wifi").put("params", new JSONArray().put("up").put(radio)));
            }
            DebugLog.i("Recover: " + n.label() + " HaLow (" + radio + ") restarted");
            return null;
        } catch (Exception e) {
            return "Could not reach or restart it: " + e.getMessage();
        } finally {
            if (u != null) u.logout();
        }
    }

    private String reboot(MeshCtlActivity.Node n) {
        Ubus u = null;
        try {
            u = login(n);
            try {
                u.call("system", "reboot", new JSONObject());
            } catch (Ubus.UbusException e) {
                if (!e.noAnswer()) throw e;
            }
            DebugLog.i("Recover: " + n.label() + " rebooting");
            return null;
        } catch (Exception e) {
            return "Could not reach or reboot it: " + e.getMessage();
        } finally {
            if (u != null) u.logout();
        }
    }
}
