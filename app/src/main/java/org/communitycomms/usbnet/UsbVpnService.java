// SPDX-License-Identifier: Apache-2.0
package org.communitycomms.usbnet;

import android.content.Intent;
import android.net.VpnService;
import android.os.ParcelFileDescriptor;

import java.io.FileInputStream;
import java.io.FileOutputStream;

/**
 * Android's VPN hook: a tun device with our DHCP address that carries ONLY the mesh range. Packets Android sends to
 * that range come out of the tun and go onto the dongle's Ethernet; packets for our address come back in.
 * Limits: one VPN at a time on Android; broadcast / multicast to apps through a tun is not reliable.
 */
public final class UsbVpnService extends VpnService {
    public static final String ACTION_STOP = "org.communitycomms.usbnet.STOP_VPN";
    public static final String EXTRA_ROUTE = "route";
    private static UsbVpnService running;
    private ParcelFileDescriptor tunFd;
    private Thread reader;
    private volatile boolean go;

    private FileOutputStream tunOut;

    /** A new NetStack (Stop then Start while the VPN stayed up): give it the open tun, so replies reach apps. */
    public static void attach(NetStack s) {
        UsbVpnService v = running;
        if (v != null && v.tunOut != null && s != null) {
            s.setTun(v.tunOut);
            DebugLog.i("VPN: re-attached to the new link");
        }
    }

    public static void stopIt() {
        UsbVpnService s = running;
        if (s != null) s.shutdown();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            shutdown();
            return START_NOT_STICKY;
        }
        String route = intent == null ? null : intent.getStringExtra(EXTRA_ROUTE);
        establish(route);
        return START_NOT_STICKY;
    }

    private void establish(String route) {
        Engine e = Engine.get();
        NetStack s = e.stack();
        NetStack.Lease l = s == null ? null : s.lease();
        if (l == null) {
            DebugLog.i("VPN: no DHCP address yet, not starting");
            stopSelf();
            return;
        }
        shutdown();
        try {
            int net = l.ip & l.mask, pre = NetStack.prefix(l.mask);
            if (route != null && route.contains("/")) {
                String[] p = route.trim().split("/");
                pre = Integer.parseInt(p[1]);
                int m = pre == 0 ? 0 : -1 << (32 - pre);
                net = NetStack.parseIp(p[0]) & m;
            }
            Builder b = new Builder();
            b.setSession("YCC OpenMANET Tools");
            b.setMtu(1500);
            b.addAddress(NetStack.ipStr(l.ip), NetStack.prefix(l.mask));
            b.addRoute(NetStack.ipStr(net), pre);
            // Our own app stays inside the VPN too (its tests reach the node through it). No loop: the tun only carries
            // the mesh range and our stack sends it out over USB, not through sockets.
            if (android.os.Build.VERSION.SDK_INT >= 21) b.setBlocking(true);
            if (android.os.Build.VERSION.SDK_INT >= 29) b.setMetered(false);
            tunFd = b.establish();
            if (tunFd == null) {
                DebugLog.i("VPN: not allowed (VPN permission not granted)");
                stopSelf();
                return;
            }
            running = this;
            go = true;
            final FileInputStream in = new FileInputStream(tunFd.getFileDescriptor());
            tunOut = new FileOutputStream(tunFd.getFileDescriptor());
            s.setTun(tunOut);
            DebugLog.i("VPN: up, " + NetStack.ipStr(l.ip) + ", route " + NetStack.ipStr(net) + "/" + pre + " through the dongle");
            e.vpnOn = true;
            e.changed();
            reader = new Thread(new Runnable() {
                @Override
                public void run() {
                    byte[] p = new byte[2048];
                    while (go) {
                        try {
                            int n = in.read(p);
                            if (n > 0) {
                                NetStack st = Engine.get().stack();
                                if (st != null) st.fromTun(p, n);
                            } else if (n < 0) break;
                            else ChipDriver.sleep(5);
                        } catch (Exception ex) {
                            if (go) DebugLog.i("VPN: tun read stopped: " + ex);
                            break;
                        }
                    }
                }
            }, "usbnet-tun");
            reader.start();
        } catch (Exception ex) {
            DebugLog.i("VPN: failed: " + ex);
            shutdown();
            stopSelf();
        }
    }

    private void shutdown() {
        go = false;
        NetStack s = Engine.get().stack();
        if (s != null) s.setTun(null);
        if (tunFd != null) {
            try {
                tunFd.close();
            } catch (Exception ignored) {
            }
            tunFd = null;
            tunOut = null;
            DebugLog.i("VPN: off");
        }
        if (Engine.get().vpnOn) {
            Engine.get().vpnOn = false;
            Engine.get().changed();
        }
        if (running == this) running = null;
    }

    @Override
    public void onRevoke() {
        DebugLog.i("VPN: revoked by Android (another VPN took over, or it was switched off in Settings)");
        shutdown();
        stopSelf();
    }

    @Override
    public void onDestroy() {
        shutdown();
        super.onDestroy();
    }
}
