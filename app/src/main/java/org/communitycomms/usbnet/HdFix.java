// SPDX-License-Identifier: Apache-2.0
// From Your Community Communications (org.communitycomms.app.HdMods): the HT-HD01 V2 button / USB fix and the
// Ethernet / USB-C port switch.
package org.communitycomms.usbnet;

import org.json.JSONObject;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * HT-HD01 V2 on OpenMANET 1.8.1: Heltec's button script reads the button on an unused pin and drives the Ethernet/USB
 * switch on a HaLow chip pin, so the button never worked and the USB-C port was power only. The fix (an rc.local
 * block, also run once now through a one-off cron line) corrects the pins (button GPIO14 = 526, switch GPIO15 = 527)
 * and the scripts' log flood. The port switch is Heltec's own setting: system.@system[0].target = usb / eth, applied by
 * restarting checkkey.
 */
final class HdFix {
    private HdFix() {
    }

    static final String RCLOCAL = "/etc/rc.local", CRONTAB = "/etc/crontabs/root", QUIET = "hd01-quiet";

    static final String SLEEP_FIX = "ht-sleepfix", FIX_NOW_TAG = "ycc-htfix-now";
    static final String HT_FILES = "/ht-service/checkkey /ht-service/checkstatus /ht-service/config.sh /ht-service/rgb";
    static final String SLEEP_FIX_BODY = "ch=0\n"
            + "for f in " + HT_FILES + "; do\n"
            + "  [ -f \"$f\" ] || continue\n"
            + "  if grep -q 'sleep 0\\.[0-9]' \"$f\"; then [ -f \"$f.orig\" ] || cp -p \"$f\" \"$f.orig\"; sed -i 's/sleep 0\\.[0-9][0-9]*/sleep 1/g' \"$f\"; ch=1; fi\n"
            + "  if grep -q 'uci get ' \"$f\"; then [ -f \"$f.orig\" ] || cp -p \"$f\" \"$f.orig\"; sed -i 's/uci get /uci -q get /g' \"$f\"; ch=1; fi\n"
            + "done\n"
            + "for o in applied config; do [ -n \"$(uci -q get system.@system[0].$o)\" ] || { uci set system.@system[0].$o=0; uci commit system; ch=1; }; done\n"
            // no target on a clean flash: checkkey then treats it as "usb" and, once the pins are right, moves the Ethernet
            // port to the USB-C chip at every start. Keep the RJ45 socket unless USB was chosen.
            + "[ -n \"$(uci -q get system.@system[0].target)\" ] || { uci set system.@system[0].target=eth; uci commit system; }\n"
            // Pins (kernel 6.6 numbers GPIO n as 512+n): Heltec's OpenMANET checkkey reads the button on 550 (GPIO38, an
            // unused pin that always reads 1, so the button never worked) and drives the Ethernet/USB switch on 551 (GPIO39,
            // the HaLow chip's BUSY line). The stock firmware uses GPIO14 for the button and GPIO15 for the switch: 526 / 527.
            + "f=/ht-service/checkkey\n"
            + "if grep -qi 'ht-hd01-v2' /tmp/sysinfo/board_name 2>/dev/null && [ -f \"$f\" ] && grep -qE '^PIN=550|gpio 551 ' \"$f\"; then\n"
            + "  [ -f \"$f.orig\" ] || cp -p \"$f\" \"$f.orig\"; sed -i -e 's/^PIN=550/PIN=526/' -e 's/gpio 551 /gpio 527 /g' \"$f\"; ch=1; pins=1\n"
            + "fi\n"
            + "if [ \"$ch\" = 1 ]; then\n"
            + "  for p in checkkey:checkkey checkstatus:checkstat; do n=${p%%:*}; pids=$(pgrep -f \"^/bin/sh /ht-service/$n\"); [ -n \"$pids\" ] && { kill $pids; sleep 1; /etc/init.d/${p##*:} restart; }; done\n"
            + "  [ \"$pins\" = 1 ] || logger -t ycc-hd01 \"fixed the Heltec scripts' fractional sleeps (log flood, high load)\"\n"
            + "fi\n"
            // let go of the HaLow chip's BUSY line (only once nothing drives it any more)
            + "grep -q 'gpio 551 ' /ht-service/checkkey 2>/dev/null || { [ -d /sys/class/gpio/gpio551 ] && echo 551 > /sys/class/gpio/unexport; }\n"
            + "[ \"$pins\" = 1 ] && logger -t ycc-hd01 \"fixed the Heltec button script's pins (button GPIO14, Ethernet/USB switch GPIO15)\"";
    static final String SLEEP_UNDO = "for f in " + HT_FILES + "; do [ -f $f.orig ] && cp -p $f.orig $f; done; "
            + "for p in checkkey:checkkey checkstatus:checkstat; do n=${p%%:*}; pids=$(pgrep -f \"^/bin/sh /ht-service/$n\"); [ -n \"$pids\" ] && { kill $pids; sleep 1; /etc/init.d/${p##*:} restart; }; done";

    /** Turns the Heltec script fix on (rc.local block + run it now) or off (block removed, original scripts put back now). */
    static void sleepFix(Ubus u, boolean on) throws Exception {
        String rc = read(u, RCLOCAL);
        if (rc == null) rc = "#!/bin/sh\nexit 0\n";
        u.call("file", "write", new JSONObject().put("path", RCLOCAL).put("data", on ? withBlock(rc, SLEEP_FIX, SLEEP_FIX_BODY) : withoutBlock(rc, SLEEP_FIX)));
        // HT-HD01 lets LuCI's login run nothing but /sbin/wifi, so "now" is a one-off cron line (fixed minute, hour, day
        // and month, so it cannot repeat) that deletes itself.
        long nodeLocal = u.call("system", "info", null).optLong("localtime", 0);
        if (nodeLocal <= 0) throw new Exception("could not read the node's clock: the fix runs at the next restart instead");
        long target = nodeLocal + 60;
        if (target % 60 != 0) target += 60 - target % 60;
        java.util.Calendar c = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"));
        c.setTimeInMillis(target * 1000L); // the node's local wall clock counted as if it were UTC
        // No '#' in the command: BusyBox crond cuts a crontab line at the first '#', so '/^# >>> ...' never ran.
        String cmd = on ? "sed -n '/>>> YCC " + SLEEP_FIX + "/,/<<< YCC " + SLEEP_FIX + "/p' " + RCLOCAL + " | sh" : SLEEP_UNDO;
        String line = c.get(java.util.Calendar.MINUTE) + " " + c.get(java.util.Calendar.HOUR_OF_DAY) + " " + c.get(java.util.Calendar.DAY_OF_MONTH)
                + " " + (c.get(java.util.Calendar.MONTH) + 1) + " * " + cmd + "; sed -i '/" + FIX_NOW_TAG + "/d' " + CRONTAB
                + " # " + FIX_NOW_TAG + " (YCC: Heltec script fix " + (on ? "now" : "undo") + ", one-off)";
        String ct = read(u, CRONTAB);
        if (ct == null) ct = "";
        StringBuilder b = new StringBuilder();
        for (String l : ct.split("\n", -1)) if (!l.contains(FIX_NOW_TAG) && l.length() > 0) b.append(l).append('\n');
        b.append(line).append('\n');
        u.call("file", "write", new JSONObject().put("path", CRONTAB).put("data", b.toString()));
        initAction(u, "cron", "enable");
        initAction(u, "cron", "restart");
    }

    static String start(String name) {
        return "# >>> YCC " + name;
    }

    static String end(String name) {
        return "# <<< YCC " + name;
    }

    static String withoutBlock(String rc, String name) {
        int a = rc.indexOf(start(name));
        if (a < 0) return rc;
        int b = rc.indexOf(end(name), a);
        int e = b < 0 ? rc.length() : rc.indexOf('\n', b) < 0 ? rc.length() : rc.indexOf('\n', b) + 1;
        return rc.substring(0, a) + rc.substring(e);
    }

    static String withBlock(String rc, String name, String body) {
        rc = withoutBlock(rc, name);
        String blk = start(name) + " (set by YCC, HT-HD01 v2 mods)\n" + body + (body.endsWith("\n") ? "" : "\n") + end(name) + "\n";
        int ex = rc.lastIndexOf("\nexit 0");
        return ex >= 0 ? rc.substring(0, ex + 1) + blk + rc.substring(ex + 1) : rc + (rc.endsWith("\n") ? "" : "\n") + blk;
    }

    static String read(Ubus u, String path) throws Exception {
        try {
            return u.call("file", "read", new JSONObject().put("path", path)).optString("data", "");
        } catch (Ubus.UbusException e) {
            if (e.status == 4) return null;
            throw e;
        }
    }

    static void initAction(Ubus u, String name, String action) throws Exception {
        try {
            u.call("luci", "setInitAction", new JSONObject().put("name", name).put("action", action));
        } catch (Ubus.UbusException e) {
            if (!e.noAnswer()) throw e;
        }
    }

    static JSONObject systemSection(Ubus u) throws Exception {
        JSONObject all = u.call("uci", "get", new JSONObject().put("config", "system")).optJSONObject("values");
        if (all == null) return null;
        for (Iterator<String> it = all.keys(); it.hasNext(); ) {
            String k = it.next();
            JSONObject s = all.optJSONObject(k);
            if (s != null && "system".equals(s.optString(".type"))) {
                s.put(".name", k);
                return s;
            }
        }
        return null;
    }

    /** {board, fix installed, pins fixed, port is USB} */
    static final class State {
        String board = "";
        boolean fix, fixOld, pins, usb, quiet, ntp = true, dns = true, mdns = true, omdGuard;
        String info = "";
    }

    static State state(Ubus u) throws Exception {
        State s = new State();
        s.board = u.call("system", "board", null).optString("board_name", "");
        String rc = read(u, RCLOCAL);
        if (rc == null) rc = "";
        s.fix = rc.contains(start(SLEEP_FIX));
        s.fixOld = s.fix && !rc.contains("PIN=526");
        String ck, real = null;
        try {
            ck = real = read(u, "/ht-service/checkkey");
        } catch (Ubus.UbusException e) {
            ck = s.fix && !s.fixOld ? "gpio 527 " : null;
        }
        // installed but not run yet (it runs about a minute after turning it on, and at every start)
        String notRun = s.fix && real != null && (real.contains("sleep 0.") || real.contains("gpio 551 "))
                ? " · NOT applied yet: restart the node, or turn the switch off and on" : "";
        s.pins = ck != null && ck.contains("gpio 527 ") && !ck.contains("gpio 551 ");
        JSONObject sy = systemSection(u);
        s.usb = sy != null && "usb".equals(sy.optString("target"));
        s.quiet = rc.contains(start(QUIET));
        s.omdGuard = rc.contains(start(OMD_LOCK));
        try {
            JSONObject init = u.call("luci", "getInitList", null);
            s.ntp = enabled(init, "sysntpd");
            s.mdns = enabled(init, "avahi-daemon");
        } catch (Exception ignored) {
        }
        try {
            JSONObject dn = dnsmasq(u);
            s.dns = dn == null || !"0".equals(dn.optString("port"));
        } catch (Exception ignored) {
        }
        String load = "";
        try {
            JSONObject sys = u.call("system", "info", null);
            JSONArray ld = sys.optJSONArray("load");
            if (ld != null && ld.length() > 0) load = String.format(java.util.Locale.US, "Load %.2f", ld.optLong(0) / 65536.0);
        } catch (Exception ignored) {
        }
        s.info = (load.length() > 0 ? load + " (about 3-4 = the script error flood; under 1 is normal)\n" : "")
                + "Button script fix: " + (s.fix ? (s.fixOld ? "old version without the pin fix (turn it off and on)" : "on") : "off")
                + (s.pins ? " · pins fixed" : " · pins NOT fixed") + notRun + "\nopenmanetd lock guard: " + (s.omdGuard ? "on" : "off")
                + "\nPort: " + (s.usb ? "USB-C (USB Ethernet mode)" : "RJ45 Ethernet socket")
                + "\nLED/button monitor: " + (s.quiet ? "stops 3 min after start" : "always on") + " · NTP " + (s.ntp ? "on" : "off")
                + " · DNS " + (s.dns ? "on" : "off") + " · mDNS " + (s.mdns ? "on" : "off");
        return s;
    }

    /** The node's Ethernet on the USB-C port (on) or the RJ45 socket (off), now and at every start. */
    static void setUsb(Ubus u, boolean on) throws Exception {
        JSONObject sy = systemSection(u);
        if (sy == null) throw new Exception("no system settings found");
        u.call("uci", "set", new JSONObject().put("config", "system").put("section", sy.optString(".name"))
                .put("values", new JSONObject().put("target", on ? "usb" : "eth")));
        u.call("uci", "commit", new JSONObject().put("config", "system"));
        String rc = read(u, RCLOCAL);
        boolean quiet = rc != null && rc.contains(start(QUIET));
        initAction(u, "checkkey", "restart");
        if (quiet) { // YCC's LED/button saving keeps the button script off: run it just long enough to set the pin
            Thread.sleep(4000);
            initAction(u, "checkkey", "stop");
        }
    }

    // ---- the other HT-HD01 v2 mods, as in YCC (k: 0 LED/button monitor off, 1 NTP off, 2 DNS off, 3 mDNS off, 4 USB-C port, 6 openmanetd lock guard, 7 button script fix)

    static final String OMD_LOCK = "omd-lock";
    static final String OMD_LOCK_BODY = "pidof openmanetd >/dev/null || { [ -d /etc/openmanetd/openmanetd.db.lock ] && rmdir "
            + "/etc/openmanetd/openmanetd.db.lock 2>/dev/null && logger -t ycc-hd01 \"cleared a stale openmanetd database lock before it starts\"; }";

    /** Adds (or removes) the start-up step that clears a stale openmanetd lock. */
    static void omdGuard(Ubus u, boolean on) throws Exception {
        String rc = read(u, RCLOCAL);
        if (rc == null) rc = "#!/bin/sh\nexit 0\n";
        u.call("file", "write", new JSONObject().put("path", RCLOCAL).put("data", on ? withBlock(rc, OMD_LOCK, OMD_LOCK_BODY) : withoutBlock(rc, OMD_LOCK)));
    }

    static boolean enabled(JSONObject init, String name) {
        JSONObject o = init == null ? null : init.optJSONObject(name);
        return o != null && o.optBoolean("enabled", false);
    }

    /** The dnsmasq section of /etc/config/dhcp (values with ".name"), or null. */
    static JSONObject dnsmasq(Ubus u) throws Exception {
        JSONObject all = u.call("uci", "get", new JSONObject().put("config", "dhcp")).optJSONObject("values");
        if (all == null) return null;
        for (Iterator<String> it = all.keys(); it.hasNext(); ) {
            String k = it.next();
            JSONObject s = all.optJSONObject(k);
            if (s != null && "dnsmasq".equals(s.optString(".type"))) {
                s.put(".name", k);
                return s;
            }
        }
        return null;
    }

    /** k: 0 LED/button monitor, 1 NTP, 2 DNS, 3 mDNS (on = saving on), 4 USB port instead of Ethernet. */
    static String apply(Ubus u, int k, boolean on) throws Exception {
        if (k == 6) {
            omdGuard(u, on);
            return null;
        }
        if (k == 7) {
            sleepFix(u, on);
            return null;
        }
        if (k == 4) {
            // What Heltec's button does: system.@system[0].target = usb / eth; checkkey sets the switch pin (GPIO15, sysfs 527
            // once "Fix Heltec's button scripts" has corrected Heltec's 551) from
            // it when it starts, so restarting checkkey applies it now and every boot applies it again.
            JSONObject sy = systemSection(u);
            if (sy == null) return "no system settings found";
            u.call("uci", "set", new JSONObject().put("config", "system").put("section", sy.optString(".name"))
                    .put("values", new JSONObject().put("target", on ? "usb" : "eth")));
            u.call("uci", "commit", new JSONObject().put("config", "system"));
            String rc = read(u, RCLOCAL);
            boolean quiet = rc != null && rc.contains(start(QUIET));
            initAction(u, "checkkey", "restart");
            if (quiet) { // the LED/button saving keeps the button script off: start it just long enough to set the pin
                Thread.sleep(4000);
                initAction(u, "checkkey", "stop");
            }
            return null;
        }
        if (k == 0) {
            String rc = read(u, RCLOCAL);
            if (rc == null) rc = "#!/bin/sh\nexit 0\n";
            String body = "( sleep 180; /etc/init.d/checkkey stop; /etc/init.d/checkstat stop; sleep 2; /ht-service/rgb n; "
                    + "logger -t ycc-hd01 \"LED and button monitor stopped, LED off (until the next restart)\" ) >/dev/null 2>&1 &";
            u.call("file", "write", new JSONObject().put("path", RCLOCAL).put("data", on ? withBlock(rc, QUIET, body) : withoutBlock(rc, QUIET)));
            // now too: stop (on) or start again (off) the two Heltec services; the LED goes dark at the next restart
            initAction(u, "checkkey", on ? "stop" : "start");
            initAction(u, "checkstat", on ? "stop" : "start");
            return null;
        }
        if (k == 1) {
            initAction(u, "sysntpd", on ? "stop" : "enable");
            initAction(u, "sysntpd", on ? "disable" : "start");
            return null;
        }
        if (k == 3) {
            initAction(u, "avahi-daemon", on ? "stop" : "enable");
            initAction(u, "avahi-daemon", on ? "disable" : "start");
            return null;
        }
        // DNS: port 0 turns dnsmasq's DNS off and keeps DHCP; tell DHCP clients to use the gateway for names instead
        JSONObject dn = dnsmasq(u);
        if (dn == null) return "no dnsmasq settings on this node";
        String sec = dn.optString(".name");
        JSONObject dh = u.call("uci", "get", new JSONObject().put("config", "dhcp")).optJSONObject("values");
        String lanSec = dh != null && dh.optJSONObject("ahwlan") != null ? "ahwlan" : "lan";
        JSONObject lan = dh == null ? null : dh.optJSONObject(lanSec);
        JSONArray opts = lan == null ? null : lan.optJSONArray("dhcp_option");
        List<String> keep = new ArrayList<String>();
        if (opts != null) for (int i = 0; i < opts.length(); i++) if (!opts.optString(i).startsWith("6,")) keep.add(opts.optString(i));
        if (on) {
            String gw = gateway(u);
            u.call("uci", "set", new JSONObject().put("config", "dhcp").put("section", sec).put("values", new JSONObject().put("port", "0")));
            if (gw != null && lan != null) {
                keep.add("6," + gw);
                u.call("uci", "set", new JSONObject().put("config", "dhcp").put("section", lanSec)
                        .put("values", new JSONObject().put("dhcp_option", new JSONArray(keep)).put("ycc_dns", gw)));
            }
        } else {
            u.call("uci", "delete", new JSONObject().put("config", "dhcp").put("section", sec).put("option", "port"));
            if (lan != null && lan.has("ycc_dns")) {
                if (keep.isEmpty())
                    u.call("uci", "delete", new JSONObject().put("config", "dhcp").put("section", lanSec).put("option", "dhcp_option"));
                else
                    u.call("uci", "set", new JSONObject().put("config", "dhcp").put("section", lanSec).put("values", new JSONObject().put("dhcp_option", new JSONArray(keep))));
                u.call("uci", "delete", new JSONObject().put("config", "dhcp").put("section", lanSec).put("option", "ycc_dns"));
            }
        }
        u.call("uci", "commit", new JSONObject().put("config", "dhcp"));
        initAction(u, "dnsmasq", "restart");
        return null;
    }

    /** The node's default gateway (from its interface status), or null. */
    static String gateway(Ubus u) {
        try {
            JSONArray ifs = u.call("network.interface", "dump", null).optJSONArray("interface");
            for (int i = 0; ifs != null && i < ifs.length(); i++) {
                JSONArray routes = ifs.optJSONObject(i).optJSONArray("route");
                for (int j = 0; routes != null && j < routes.length(); j++) {
                    JSONObject rt = routes.optJSONObject(j);
                    if ("0.0.0.0".equals(rt.optString("target")) && rt.optInt("mask") == 0 && rt.optString("nexthop").length() > 0)
                        return rt.optString("nexthop");
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }
}
