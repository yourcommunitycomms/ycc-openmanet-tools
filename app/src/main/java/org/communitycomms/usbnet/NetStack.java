// SPDX-License-Identifier: Apache-2.0
package org.communitycomms.usbnet;

import java.io.FileOutputStream;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

/**
 * The small network stack on the Ethernet side of the dongle: ARP (answer and cache), a DHCP client, ping, and the
 * bridge between Ethernet frames and the VPN's tun device (IP packets). Everything else (TCP, UDP for apps) is
 * Android's own stack, through the VPN.
 */
public final class NetStack {
    public interface Link {
        boolean send(byte[] frame, int len);
    }

    public static final class Lease {
        public int ip, mask, router, dns, server, leaseSec;
        public long gotAt;

        public String describe() {
            return ipStr(ip) + "/" + prefix(mask) + " via " + ipStr(router) + (dns != 0 ? ", DNS " + ipStr(dns) : "")
                    + ", server " + ipStr(server) + ", lease " + leaseSec + " s";
        }
    }

    private final Link link;
    private final byte[] mac;
    private final Map<Integer, byte[]> arp = new HashMap<Integer, byte[]>();
    private final Random rnd = new Random();
    private volatile Lease lease;
    private volatile FileOutputStream tun;
    private volatile int pingId = rnd.nextInt(0xffff), pingSeq;
    private volatile long pingSentAt;
    private volatile String lastPing = "";
    private final Object pingLock = new Object();
    private int dhcpXid;
    private volatile Lease offer;
    private volatile boolean acked, nak;
    public volatile long rxFrames, txFrames, rxToTun, txFromTun;

    public NetStack(Link link, byte[] mac) {
        this.link = link;
        this.mac = mac;
    }

    public Lease lease() {
        return lease;
    }

    public void setTun(FileOutputStream t) {
        tun = t;
    }

    // ---------------------------------------------------------------- receive

    private int dbgArp, dbgIp, dbgTun;

    public void onFrame(byte[] b, int off, int len) {
        rxFrames++;
        if (len < 14) return;
        int type = u16(b, off + 12);
        if (type == 0x0806) onArp(b, off + 14, len - 14);
        else if (type == 0x0800) onIp(b, off + 14, len - 14);
    }

    private void onArp(byte[] b, int o, int len) {
        if (len < 28 || u16(b, o) != 1 || u16(b, o + 2) != 0x0800) return;
        int op = u16(b, o + 6);
        byte[] sha = new byte[6];
        System.arraycopy(b, o + 8, sha, 0, 6);
        int spa = s32(b, o + 14), tpa = s32(b, o + 24);
        if (spa != 0) synchronized (arp) {
            boolean isNew = !arp.containsKey(spa);
            arp.put(spa, sha);
            if (isNew && op == 2) DebugLog.i("ARP: " + ipStr(spa) + " is at " + ChipDriver.macStr(sha));
        }
        Lease l = lease;
        if (op == 1 && l != null && tpa == l.ip && dbgArp++ < 10)
            DebugLog.i("ARP: " + ipStr(spa) + " asks for us (" + ipStr(tpa) + "), answering");
        if (op == 1 && l != null && tpa == l.ip) {
            byte[] f = new byte[42];
            System.arraycopy(sha, 0, f, 0, 6);
            System.arraycopy(mac, 0, f, 6, 6);
            p16(f, 12, 0x0806);
            p16(f, 14, 1);
            p16(f, 16, 0x0800);
            f[18] = 6;
            f[19] = 4;
            p16(f, 20, 2);
            System.arraycopy(mac, 0, f, 22, 6);
            p32(f, 28, l.ip);
            System.arraycopy(sha, 0, f, 32, 6);
            p32(f, 38, spa);
            send(f, 42);
        }
    }

    private void onIp(byte[] b, int o, int len) {
        if (len < 20 || (b[o] >> 4) != 4) return;
        int ihl = (b[o] & 0x0f) * 4;
        int total = Math.min(u16(b, o + 2), len);
        int proto = b[o + 9] & 0xff;
        int dst = s32(b, o + 16), src = s32(b, o + 12);
        if (proto == 17 && total >= ihl + 8) {
            int dport = u16(b, o + ihl + 2);
            if (dport == 68) {
                onDhcp(b, o + ihl + 8, total - ihl - 8);
                return;
            }
        }
        Lease l = lease;
        if (l == null) return;
        if (dst == l.ip && dbgIp++ < 15)
            DebugLog.i("RX IP to us: proto " + proto + " from " + ipStr(src) + ", " + total + " bytes" + (proto == 1 ? ", ICMP type " + (b[o + ihl] & 0xff) : ""));
        if (proto == 1 && total >= ihl + 8 && dst == l.ip) {
            int t = b[o + ihl] & 0xff;
            if (t == 0 && u16(b, o + ihl + 4) == pingId) { // our own ping's reply
                long ms = System.currentTimeMillis() - pingSentAt;
                synchronized (pingLock) {
                    lastPing = "reply from " + ipStr(src) + " seq " + u16(b, o + ihl + 6) + " in " + ms + " ms";
                    pingLock.notifyAll();
                }
                return;
            }
            if (t == 8 && tun == null) { // answer pings ourselves while there is no VPN
                byte[] f = new byte[14 + total];
                System.arraycopy(b, o, f, 14, total);
                p32(f, 14 + 12, l.ip);
                p32(f, 14 + 16, src);
                f[14 + ihl] = 0;
                p16(f, 14 + ihl + 2, 0);
                p16(f, 14 + ihl + 2, csum(f, 14 + ihl, total - ihl));
                p16(f, 14 + 10, 0);
                p16(f, 14 + 10, csum(f, 14, ihl));
                sendIp(f, 14 + total, src);
                return;
            }
        }
        FileOutputStream t = tun;
        if (t != null && (dst == l.ip || isBroadcastOrMulticast(dst, l))) {
            try {
                t.write(b, o, total);
                rxToTun++;
            } catch (Exception e) {
                DebugLog.i("VPN: write to tun failed: " + e);
            }
        }
    }

    private static boolean isBroadcastOrMulticast(int dst, Lease l) {
        return dst == -1 || (dst | l.mask) == -1 && (dst & l.mask) == (l.ip & l.mask) || (dst >>> 28) == 0xe;
    }

    // ---------------------------------------------------------------- send

    private boolean send(byte[] f, int len) {
        txFrames++;
        return link.send(f, len);
    }

    /** Sends an IPv4 packet that sits at f[14..len), filling in the Ethernet header for the next hop. */
    private boolean sendIp(byte[] f, int len, int dstIp) {
        Lease l = lease;
        byte[] dmac;
        if (dstIp == -1 || l != null && (dstIp | l.mask) == -1) dmac = new byte[]{-1, -1, -1, -1, -1, -1};
        else if ((dstIp >>> 28) == 0xe)
            dmac = new byte[]{1, 0, 0x5e, (byte) ((dstIp >> 16) & 0x7f), (byte) (dstIp >> 8), (byte) dstIp};
        else {
            int hop = l != null && ((dstIp ^ l.ip) & l.mask) != 0 && l.router != 0 ? l.router : dstIp;
            dmac = resolve(hop);
            if (dmac == null) return false;
        }
        System.arraycopy(dmac, 0, f, 0, 6);
        System.arraycopy(mac, 0, f, 6, 6);
        p16(f, 12, 0x0800);
        return send(f, len);
    }

    /** An IP packet from the tun (Android's stack) goes out on Ethernet. */
    public void fromTun(byte[] p, int len) {
        if (len < 20 || (p[0] >> 4) != 4) return;
        byte[] f = new byte[14 + len];
        System.arraycopy(p, 0, f, 14, len);
        boolean ok = sendIp(f, f.length, s32(p, 16));
        if (ok) txFromTun++;
        if (dbgTun++ < 10) DebugLog.i("VPN out: proto " + (p[9] & 0xff) + " to " + ipStr(s32(p, 16)) + ", " + len + " bytes " + (ok ? "sent" : "NOT sent"));
    }

    private byte[] resolve(int ip) {
        synchronized (arp) {
            byte[] m = arp.get(ip);
            if (m != null) return m;
        }
        Lease l = lease;
        for (int attempt = 0; attempt < 3; attempt++) {
            byte[] f = new byte[42];
            for (int i = 0; i < 6; i++) f[i] = -1;
            System.arraycopy(mac, 0, f, 6, 6);
            p16(f, 12, 0x0806);
            p16(f, 14, 1);
            p16(f, 16, 0x0800);
            f[18] = 6;
            f[19] = 4;
            p16(f, 20, 1);
            System.arraycopy(mac, 0, f, 22, 6);
            p32(f, 28, l == null ? 0 : l.ip);
            p32(f, 38, ip);
            send(f, 42);
            for (int i = 0; i < 10; i++) {
                ChipDriver.sleep(30);
                synchronized (arp) {
                    byte[] m = arp.get(ip);
                    if (m != null) return m;
                }
            }
        }
        DebugLog.i("ARP: no answer from " + ipStr(ip));
        return null;
    }

    /** Gratuitous ARP: tells the node (and anyone on the cable) our address is at our MAC. */
    public void announce() {
        Lease l = lease;
        if (l == null) return;
        byte[] f = new byte[42];
        for (int i = 0; i < 6; i++) f[i] = -1;
        System.arraycopy(mac, 0, f, 6, 6);
        p16(f, 12, 0x0806);
        p16(f, 14, 1);
        p16(f, 16, 0x0800);
        f[18] = 6;
        f[19] = 4;
        p16(f, 20, 1);
        System.arraycopy(mac, 0, f, 22, 6);
        p32(f, 28, l.ip);
        p32(f, 38, l.ip);
        send(f, 42);
    }

    // ---------------------------------------------------------------- ping

    /** Pings ip once (waits up to 2 s); returns a line for the log / screen. */
    public String ping(int ip) {
        Lease l = lease;
        if (l == null) return "no address yet (DHCP)";
        int seq;
        synchronized (pingLock) {
            seq = ++pingSeq;
            lastPing = "";
        }
        byte[] f = new byte[14 + 20 + 8 + 32];
        int o = 14;
        f[o] = 0x45;
        p16(f, o + 2, 20 + 8 + 32);
        p16(f, o + 4, rnd.nextInt(0xffff));
        f[o + 8] = 64;
        f[o + 9] = 1;
        p32(f, o + 12, l.ip);
        p32(f, o + 16, ip);
        p16(f, o + 10, csum(f, o, 20));
        int ic = o + 20;
        f[ic] = 8;
        p16(f, ic + 4, pingId);
        p16(f, ic + 6, seq);
        for (int i = 0; i < 32; i++) f[ic + 8 + i] = (byte) ('a' + i % 26);
        p16(f, ic + 2, csum(f, ic, 8 + 32));
        pingSentAt = System.currentTimeMillis();
        if (!sendIp(f, f.length, ip)) return "ping " + ipStr(ip) + ": no ARP answer (node not reachable on the cable)";
        synchronized (pingLock) {
            long until = System.currentTimeMillis() + 2000;
            while (lastPing.length() == 0 && System.currentTimeMillis() < until) {
                try {
                    pingLock.wait(until - System.currentTimeMillis());
                } catch (InterruptedException ignored) {
                }
            }
            return lastPing.length() > 0 ? "ping " + lastPing : "ping " + ipStr(ip) + " seq " + seq + ": no reply in 2 s";
        }
    }

    // ---------------------------------------------------------------- DHCP client

    /** Runs DISCOVER / OFFER / REQUEST / ACK (retrying for up to timeoutMs). Returns the lease or null. */
    public Lease dhcp(long timeoutMs) {
        long until = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < until) {
            dhcpXid = rnd.nextInt();
            offer = null;
            acked = false;
            nak = false;
            DebugLog.i("DHCP: DISCOVER (xid " + Integer.toHexString(dhcpXid) + ")");
            sendDhcp(1, 0, 0);
            if (!waitFor(true, 4000)) continue;
            Lease o = offer;
            DebugLog.i("DHCP: OFFER " + ipStr(o.ip) + " from " + ipStr(o.server));
            sendDhcp(3, o.ip, o.server);
            DebugLog.i("DHCP: REQUEST " + ipStr(o.ip));
            if (!waitFor(false, 4000)) continue;
            if (nak) {
                DebugLog.i("DHCP: NAK, starting again");
                continue;
            }
            o.gotAt = System.currentTimeMillis();
            lease = o;
            DebugLog.i("DHCP: ACK " + o.describe());
            return o;
        }
        DebugLog.i("DHCP: no lease after " + timeoutMs / 1000 + " s");
        return null;
    }

    /** Renews the current lease (REQUEST to the same server). */
    public boolean renew() {
        Lease l = lease;
        if (l == null) return false;
        dhcpXid = rnd.nextInt();
        acked = false;
        nak = false;
        offer = l;
        sendDhcp(3, l.ip, l.server);
        if (waitFor(false, 4000) && !nak) {
            l.gotAt = System.currentTimeMillis();
            DebugLog.i("DHCP: renewed " + ipStr(l.ip));
            return true;
        }
        DebugLog.i("DHCP: renew failed" + (nak ? " (NAK)" : ""));
        return false;
    }

    private boolean waitFor(boolean wantOffer, long ms) {
        long until = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < until) {
            if (wantOffer ? offer != null : acked || nak) return true;
            ChipDriver.sleep(50);
        }
        return false;
    }

    private void sendDhcp(int msgType, int reqIp, int server) {
        byte[] opts = new byte[64];
        int n = 0;
        opts[n++] = 53;
        opts[n++] = 1;
        opts[n++] = (byte) msgType;
        opts[n++] = 61; // client id = MAC
        opts[n++] = 7;
        opts[n++] = 1;
        System.arraycopy(mac, 0, opts, n, 6);
        n += 6;
        if (reqIp != 0) {
            opts[n++] = 50;
            opts[n++] = 4;
            p32(opts, n, reqIp);
            n += 4;
        }
        if (server != 0) {
            opts[n++] = 54;
            opts[n++] = 4;
            p32(opts, n, server);
            n += 4;
        }
        opts[n++] = 12; // host name
        byte[] hn = "ycc-usbnet".getBytes();
        opts[n++] = (byte) hn.length;
        System.arraycopy(hn, 0, opts, n, hn.length);
        n += hn.length;
        opts[n++] = 55; // parameter request: mask, router, DNS, lease, server
        opts[n++] = 4;
        opts[n++] = 1;
        opts[n++] = 3;
        opts[n++] = 6;
        opts[n++] = 51;
        opts[n++] = (byte) 255;
        int bootp = 236 + 4 + n;
        int udpLen = 8 + bootp, ipLen = 20 + udpLen;
        byte[] f = new byte[14 + ipLen];
        int o = 14;
        f[o] = 0x45;
        p16(f, o + 2, ipLen);
        f[o + 8] = 64;
        f[o + 9] = 17;
        p32(f, o + 12, 0);
        p32(f, o + 16, -1);
        p16(f, o + 10, csum(f, o, 20));
        int u = o + 20;
        p16(f, u, 68);
        p16(f, u + 2, 67);
        p16(f, u + 4, udpLen);
        int d = u + 8;
        f[d] = 1; // BOOTREQUEST
        f[d + 1] = 1;
        f[d + 2] = 6;
        p32(f, d + 4, dhcpXid);
        p16(f, d + 10, 0x8000); // broadcast flag: answer by broadcast (we have no address yet)
        System.arraycopy(mac, 0, f, d + 28, 6);
        p32(f, d + 236, 0x63825363);
        System.arraycopy(opts, 0, f, d + 240, n);
        // UDP checksum 0 = none (allowed for IPv4)
        for (int i = 0; i < 6; i++) f[i] = -1;
        System.arraycopy(mac, 0, f, 6, 6);
        p16(f, 12, 0x0800);
        send(f, f.length);
    }

    private void onDhcp(byte[] b, int d, int len) {
        if (len < 240 || b[d] != 2 || s32(b, d + 4) != dhcpXid || s32(b, d + 236) != 0x63825363) return;
        Lease l = new Lease();
        l.ip = s32(b, d + 16);
        int type = 0;
        int p = d + 240, end = d + len;
        while (p < end) {
            int c = b[p] & 0xff;
            if (c == 255) break;
            if (c == 0) {
                p++;
                continue;
            }
            if (p + 1 >= end) break;
            int ol = b[p + 1] & 0xff, v = p + 2;
            if (v + ol > end) break;
            if (c == 53 && ol >= 1) type = b[v] & 0xff;
            else if (c == 1 && ol >= 4) l.mask = s32(b, v);
            else if (c == 3 && ol >= 4) l.router = s32(b, v);
            else if (c == 6 && ol >= 4) l.dns = s32(b, v);
            else if (c == 51 && ol >= 4) l.leaseSec = s32(b, v);
            else if (c == 54 && ol >= 4) l.server = s32(b, v);
            p = v + ol;
        }
        if (l.mask == 0) l.mask = 0xffffff00;
        if (type == 2 && offer == null) offer = l;
        else if (type == 5) {
            Lease o = offer;
            if (o != null) {
                o.mask = l.mask;
                o.router = l.router;
                o.dns = l.dns;
                o.leaseSec = l.leaseSec;
                if (l.server != 0) o.server = l.server;
                o.ip = l.ip;
            }
            acked = true;
        } else if (type == 6) nak = true;
    }

    // ---------------------------------------------------------------- helpers

    static int u16(byte[] b, int o) {
        return ((b[o] & 0xff) << 8) | (b[o + 1] & 0xff);
    }

    static int s32(byte[] b, int o) {
        return ((b[o] & 0xff) << 24) | ((b[o + 1] & 0xff) << 16) | ((b[o + 2] & 0xff) << 8) | (b[o + 3] & 0xff);
    }

    static void p16(byte[] b, int o, int v) {
        b[o] = (byte) (v >> 8);
        b[o + 1] = (byte) v;
    }

    static void p32(byte[] b, int o, int v) {
        b[o] = (byte) (v >> 24);
        b[o + 1] = (byte) (v >> 16);
        b[o + 2] = (byte) (v >> 8);
        b[o + 3] = (byte) v;
    }

    static int csum(byte[] b, int o, int len) {
        long s = 0;
        for (int i = 0; i + 1 < len; i += 2) s += ((b[o + i] & 0xff) << 8) | (b[o + i + 1] & 0xff);
        if ((len & 1) != 0) s += (b[o + len - 1] & 0xff) << 8;
        while ((s >> 16) != 0) s = (s & 0xffff) + (s >> 16);
        return (int) (~s & 0xffff);
    }

    public static String ipStr(int ip) {
        return String.format(Locale.US, "%d.%d.%d.%d", (ip >>> 24) & 0xff, (ip >>> 16) & 0xff, (ip >>> 8) & 0xff, ip & 0xff);
    }

    public static int parseIp(String s) {
        String[] p = s.trim().split("\\.");
        if (p.length != 4) throw new IllegalArgumentException("not an IPv4 address: " + s);
        int v = 0;
        for (String x : p) {
            int n = Integer.parseInt(x);
            if (n < 0 || n > 255) throw new IllegalArgumentException("not an IPv4 address: " + s);
            v = (v << 8) | n;
        }
        return v;
    }

    public static int prefix(int mask) {
        return Integer.bitCount(mask);
    }
}
