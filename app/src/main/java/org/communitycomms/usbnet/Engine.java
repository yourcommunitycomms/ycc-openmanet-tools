// SPDX-License-Identifier: Apache-2.0
package org.communitycomms.usbnet;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Owns the dongle: opens it, picks the driver that answers, runs the receive loop, gets a DHCP lease and keeps it
 * renewed. One per process; the screen and the VPN service both use it.
 */
public final class Engine {
    public interface StatusListener {
        void onStatus();
    }

    public static final int VID_CORECHIPS = 0x0fe6;
    private static Engine instance;

    public static synchronized Engine get() {
        if (instance == null) instance = new Engine();
        return instance;
    }

    private UsbDeviceConnection conn;
    private UsbInterface intf, claimed2;
    /** Debug setting: use the SR9900's vendor (RTL8152-style) mode instead of its CDC-ECM configuration. */
    public volatile boolean vendorMode;
    private volatile ChipDriver driver;
    private volatile NetStack stack;
    private volatile boolean running;
    private Thread rxThread, dhcpThread;
    public volatile String device = "", state = "Stopped";
    public volatile boolean link, vpnOn;
    private final List<StatusListener> listeners = new ArrayList<StatusListener>();
    public volatile boolean promiscuous;

    private Engine() {
    }

    public static boolean isOurs(UsbDevice d) {
        return d != null && d.getVendorId() == VID_CORECHIPS
                && (d.getProductId() == 0x9900 || d.getProductId() == 0x9800 || d.getProductId() == 0x9700);
    }

    public static UsbDevice find(UsbManager um) {
        for (UsbDevice d : um.getDeviceList().values()) if (isOurs(d)) return d;
        return null;
    }

    public boolean running() {
        return running;
    }

    public NetStack stack() {
        return stack;
    }

    public ChipDriver driver() {
        return driver;
    }

    public synchronized void addListener(StatusListener l) {
        listeners.add(l);
    }

    public synchronized void removeListener(StatusListener l) {
        listeners.remove(l);
    }

    void changed() {
        List<StatusListener> ls;
        synchronized (this) {
            ls = new ArrayList<StatusListener>(listeners);
        }
        for (StatusListener l : ls) l.onStatus();
    }

    private void setState(String s) {
        state = s;
        DebugLog.i("== " + s);
        changed();
    }

    /** Opens the dongle and starts everything (call off the UI thread; USB permission must already be granted). */
    public synchronized void start(UsbManager um, UsbDevice d) {
        if (running) return;
        running = true;
        device = String.format(Locale.US, "%04x:%04x %s", d.getVendorId(), d.getProductId(),
                android.os.Build.VERSION.SDK_INT >= 21 && d.getProductName() != null ? d.getProductName() : d.getDeviceName());
        DebugLog.i("USB device " + device + ", " + d.getInterfaceCount() + " interface(s), Android " + android.os.Build.VERSION.RELEASE
                + " (API " + android.os.Build.VERSION.SDK_INT + "), " + android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL);
        try {
            if (!vendorMode && android.os.Build.VERSION.SDK_INT >= 21 && startEcm(um, d)) return;
            UsbEndpoint in = null, out = null, irq = null;
            if (android.os.Build.VERSION.SDK_INT >= 21) DebugLog.i("  configurations: " + d.getConfigurationCount());
            for (int i = 0; i < d.getInterfaceCount(); i++) {
                UsbInterface f = d.getInterface(i);
                DebugLog.i(String.format(Locale.US, "  interface %d: class %d/%d/%d, %d endpoints", f.getId(), f.getInterfaceClass(),
                        f.getInterfaceSubclass(), f.getInterfaceProtocol(), f.getEndpointCount()));
                UsbEndpoint bi = null, bo = null, ii = null;
                for (int e = 0; e < f.getEndpointCount(); e++) {
                    UsbEndpoint ep = f.getEndpoint(e);
                    DebugLog.i(String.format(Locale.US, "    endpoint 0x%02x type %d max packet %d interval %d", ep.getAddress(), ep.getType(),
                            ep.getMaxPacketSize(), ep.getInterval()));
                    if (ep.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                        if (ep.getDirection() == UsbConstants.USB_DIR_IN) bi = ep;
                        else bo = ep;
                    } else if (ep.getType() == UsbConstants.USB_ENDPOINT_XFER_INT) ii = ep;
                }
                if (bi != null && bo != null && in == null) {
                    intf = f;
                    in = bi;
                    out = bo;
                    irq = ii;
                }
            }
            if (intf == null) throw new Exception("no interface with bulk IN and OUT endpoints");
            conn = um.openDevice(d);
            if (conn == null) throw new Exception("could not open the USB device (permission?)");
            if (android.os.Build.VERSION.SDK_INT >= 21 && d.getConfigurationCount() > 1) {
                // back to the first (vendor) configuration, in case an earlier Start switched to CDC-ECM
                int want = d.getConfiguration(0).getId();
                if (activeConfig() != want) {
                    DebugLog.i("vendor mode: configuration " + want + " -> " + conn.setConfiguration(d.getConfiguration(0)));
                    if (activeConfig() != want)
                        throw new Exception("the device is in its CDC-ECM configuration " + activeConfig() + "; vendor mode needs configuration " + want
                                + " (untick vendor mode, or unplug and replug the node)");
                }
            }
            if (!conn.claimInterface(intf, true)) throw new Exception("could not claim the USB interface");
            DebugLog.i("USB opened, interface " + intf.getId() + " claimed");
            byte[] raw = conn.getRawDescriptors();
            if (raw != null) for (int o = 0; o < raw.length; o += 32)
                DebugLog.i((o == 0 ? "descriptors: " : "             ") + DebugLog.hex(raw, o, Math.min(32, raw.length - o)));
            String serial = null;
            try {
                if (android.os.Build.VERSION.SDK_INT >= 18) serial = conn.getSerial();
            } catch (Exception ignored) {
            }
            DebugLog.i("USB serial number: " + serial);

            ChipDriver chosen = null;
            if (d.getProductId() == 0x9900) {
                Sr9900Driver c = new Sr9900Driver(conn, intf, in, out, irq, serial);
                c.promiscuous = promiscuous;
                chosen = c;
            } else {
                // older CoreChips chips: pick the command set that returns a MAC address
                Sr9800Driver a = new Sr9800Driver(conn, intf, in, out, irq);
                a.promiscuous = promiscuous;
                Sr9700Driver b = new Sr9700Driver(conn, intf, in, out, irq);
                b.promiscuous = promiscuous;
                if (a.probeMac() != null) chosen = a;
                else if (b.probeMac() != null) chosen = b;
                if (chosen == null) {
                    DebugLog.i("neither command set returned a MAC address; trying SR9800-style set-up anyway");
                    chosen = a;
                }
            }
            run(chosen);
        } catch (Exception e) {
            DebugLog.i("START FAILED: " + e.getMessage());
            setState("Failed: " + e.getMessage());
            stopInternal();
        }
    }

    /** Set-up done by the caller's driver choice: init, then the receive and DHCP threads. */
    private void run(ChipDriver chosen) throws Exception {
        DebugLog.i("driver: " + chosen.name());
        setState("Setting up the chip");
        chosen.init();
        driver = chosen;
        final ChipDriver drv = chosen;
        stack = new NetStack(new NetStack.Link() {
            int logged = 0;

            @Override
            public boolean send(byte[] frame, int len) {
                boolean ok = drv.send(frame, len);
                if (logged < 5) {
                    logged++;
                    DebugLog.i("TX frame " + len + " bytes " + (ok ? "sent" : "FAILED") + ": " + DebugLog.hex(frame, 0, Math.min(16, len)));
                }
                return ok;
            }
        }, chosen.mac());
        UsbVpnService.attach(stack);
        link = chosen.linkUp();
        rxThread = new Thread(new Runnable() {
            @Override
            public void run() {
                rxLoop();
            }
        }, "usbnet-rx");
        rxThread.start();
        dhcpThread = new Thread(new Runnable() {
            @Override
            public void run() {
                dhcpLoop();
            }
        }, "usbnet-dhcp");
        dhcpThread.start();
    }

    /** bConfigurationValue the device is in now (standard GET_CONFIGURATION), or -1. */
    private int activeConfig() {
        byte[] b = new byte[1];
        int r = conn.controlTransfer(0x80, 0x08, 0, 0, b, 1, 1000);
        return r == 1 ? b[0] & 0xff : -1;
    }

    /** The SR9900's standard CDC-ECM configuration, if the device has one. False = not there or it failed (logged). */
    @android.annotation.TargetApi(21)
    private boolean startEcm(UsbManager um, UsbDevice d) {
        for (int c = 0; c < d.getConfigurationCount(); c++) {
            android.hardware.usb.UsbConfiguration cfg = d.getConfiguration(c);
            UsbInterface ctl = null, data = null;
            for (int i = 0; i < cfg.getInterfaceCount(); i++) {
                UsbInterface f = cfg.getInterface(i);
                if (f.getInterfaceClass() == 2 && f.getInterfaceSubclass() == 6) ctl = f;
                if (f.getInterfaceClass() == 10 && f.getEndpointCount() >= 2) data = f;
            }
            if (ctl == null || data == null) continue;
            DebugLog.i("CDC-ECM found in configuration " + cfg.getId() + " (interfaces " + ctl.getId() + " + " + data.getId() + " alt "
                    + data.getAlternateSetting() + ")");
            UsbEndpoint in = null, out = null, irq = null;
            for (int e = 0; e < data.getEndpointCount(); e++) {
                UsbEndpoint ep = data.getEndpoint(e);
                if (ep.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                    if (ep.getDirection() == UsbConstants.USB_DIR_IN) in = ep;
                    else out = ep;
                }
            }
            for (int e = 0; e < ctl.getEndpointCount(); e++)
                if (ctl.getEndpoint(e).getType() == UsbConstants.USB_ENDPOINT_XFER_INT) irq = ctl.getEndpoint(e);
            if (in == null || out == null) continue;
            try {
                conn = um.openDevice(d);
                if (conn == null) throw new Exception("could not open the USB device (permission?)");
                byte[] raw = conn.getRawDescriptors();
                if (raw != null) for (int o = 0; o < raw.length; o += 32)
                    DebugLog.i((o == 0 ? "descriptors: " : "             ") + DebugLog.hex(raw, o, Math.min(32, raw.length - o)));
                int cur = activeConfig();
                DebugLog.i("ECM: active configuration now " + cur);
                if (cur != cfg.getId()) {
                    boolean sc = conn.setConfiguration(cfg);
                    DebugLog.i("ECM: switch to configuration " + cfg.getId() + " -> " + sc + ", active now " + activeConfig());
                }
                // force = take the interfaces from any kernel driver that bound to them after an earlier Stop
                if (!conn.claimInterface(ctl, true)) throw new Exception("could not claim the CDC control interface");
                if (!conn.claimInterface(data, true)) throw new Exception("could not claim the CDC data interface");
                claimed2 = ctl;
                intf = data;
                cur = activeConfig();
                if (cur != cfg.getId()) throw new Exception("the device stayed in configuration " + cur);
                for (int i = 0; i < ctl.getId() + 2; i++) { // alt 0 first (resets the data pipes), then alt 1
                    UsbInterface alt0 = null;
                    for (int k = 0; k < cfg.getInterfaceCount(); k++) {
                        UsbInterface f = cfg.getInterface(k);
                        if (f.getId() == data.getId() && f.getAlternateSetting() == 0) alt0 = f;
                    }
                    if (alt0 != null) DebugLog.i("ECM: data interface alt 0 -> " + conn.setInterface(alt0));
                    break;
                }
                boolean si = conn.setInterface(data);
                DebugLog.i("ECM: data interface alt " + data.getAlternateSetting() + " -> " + si);
                String serial = conn.getSerial();
                DebugLog.i("USB serial number (= MAC): " + serial);
                byte[] mac = null;
                if (serial != null && serial.matches("[0-9A-Fa-f]{12}")) {
                    mac = new byte[6];
                    for (int i = 0; i < 6; i++) mac[i] = (byte) Integer.parseInt(serial.substring(i * 2, i * 2 + 2), 16);
                }
                CdcEcmDriver drv = new CdcEcmDriver(conn, ctl, data, in, out, irq, mac);
                drv.promiscuous = promiscuous;
                run(drv);
                return true;
            } catch (Exception e) {
                DebugLog.i("ECM failed: " + e.getMessage() + "; trying the vendor (RTL8152-style) mode");
                if (conn != null) {
                    try {
                        if (claimed2 != null) conn.releaseInterface(claimed2);
                        if (intf != null) conn.releaseInterface(intf);
                    } catch (Exception ignored) {
                    }
                    conn.close();
                }
                conn = null;
                intf = null;
                claimed2 = null;
                return false;
            }
        }
        DebugLog.i("no CDC-ECM configuration: using the vendor mode");
        return false;
    }

    private void rxLoop() {
        ChipDriver d = driver;
        byte[] buf = new byte[d.rxBufferSize()];
        long lastLinkCheck = 0;
        int errors = 0, rawLogged = 0;
        long lastRx = System.currentTimeMillis(), lastQuiet = 0, lastCount = System.currentTimeMillis();
        int counts = 0;
        final NetStack s = stack;
        ChipDriver.FrameSink sink = new ChipDriver.FrameSink() {
            @Override
            public void onFrame(byte[] b, int off, int len) {
                s.onFrame(b, off, len);
            }
        };
        while (running) {
            int n = conn.bulkTransfer(d.in, buf, buf.length, 500);
            if (n > 0) {
                errors = 0;
                if (rawLogged < 5) { // the first few transfers, raw, so the receive format can be checked
                    rawLogged++;
                    DebugLog.i("RX transfer " + n + " bytes: " + DebugLog.hex(buf, 0, Math.min(48, n)));
                }
                d.parse(buf, n, sink);
            } else if (n < 0) {
                // -1 is also what a plain timeout returns on Android, so only treat many in a row as a problem
                errors++;
            }
            long now = System.currentTimeMillis();
            if (now - lastCount > 15000 && counts < 8) {
                lastCount = now;
                counts++;
                DebugLog.i(String.format(Locale.US, "counters: frames in %d out %d, VPN in %d out %d", s.rxFrames, s.txFrames, s.rxToTun, s.txFromTun));
            }
            if (n > 0) lastRx = now;
            else if (now - lastRx > 10000 && now - lastQuiet > 10000) {
                lastQuiet = now;
                DebugLog.i("RX: nothing received for " + (now - lastRx) / 1000 + " s");
            }
            if (now - lastLinkCheck > 3000) {
                lastLinkCheck = now;
                boolean l = d.linkUp();
                if (l != link) {
                    link = l;
                    DebugLog.i("link " + (l ? "UP" : "DOWN"));
                    changed();
                }
            }
        }
    }

    private void dhcpLoop() {
        while (running && !link) {
            setState("Waiting for the Ethernet link");
            ChipDriver.sleep(1000);
        }
        if (!running) return;
        setState("Asking the node for an address (DHCP)");
        NetStack.Lease l = stack.dhcp(60000);
        if (l == null) {
            setState("No address from the node (DHCP failed): see the log");
            return;
        }
        setState("Got " + NetStack.ipStr(l.ip) + " from the node");
        stack.announce();
        ChipDriver.sleep(300);
        for (int i = 0; i < 3 && running; i++) DebugLog.i(stack.ping(l.router != 0 ? l.router : l.server));
        if (running) DebugLog.i(String.format(Locale.US, "counters: frames in %d out %d", stack.rxFrames, stack.txFrames));
        while (running) {
            long half = Math.max(30, l.leaseSec / 2) * 1000L;
            long until = l.gotAt + half;
            while (running && System.currentTimeMillis() < until) ChipDriver.sleep(1000);
            if (!running) return;
            if (!stack.renew()) {
                NetStack.Lease n = stack.dhcp(30000);
                if (n != null) l = n;
                changed();
            }
        }
    }

    public synchronized void stop() {
        if (!running) return;
        stopInternal();
        setState("Stopped");
    }

    private void stopInternal() {
        running = false;
        if (rxThread != null) try {
            rxThread.join(1500);
        } catch (InterruptedException ignored) {
        }
        if (conn != null) {
            try {
                if (intf != null) conn.releaseInterface(intf);
                if (claimed2 != null) conn.releaseInterface(claimed2);
            } catch (Exception ignored) {
            }
            conn.close();
        }
        conn = null;
        intf = null;
        claimed2 = null;
        driver = null;
        stack = null;
        link = false;
        rxThread = null;
        dhcpThread = null;
    }
}
