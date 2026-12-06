// SPDX-License-Identifier: Apache-2.0
package org.communitycomms.usbnet;

import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;

/**
 * Standard USB CDC-ECM (Ethernet Control Model). The SR9900's second USB configuration is CDC-ECM: plain Ethernet
 * frames on the bulk endpoints, no headers, no vendor commands. Each bulk IN transfer is one frame (it ends with a
 * short packet); a sent frame that is a whole number of packets is followed by a zero-length packet.
 */
public final class CdcEcmDriver extends ChipDriver {
    static final int SET_ETHERNET_PACKET_FILTER = 0x43;
    // packet filter bits: promiscuous, all multicast, directed, broadcast, multicast
    static final int PF_PROMISC = 0x01, PF_ALL_MCAST = 0x02, PF_DIRECTED = 0x04, PF_BROADCAST = 0x08, PF_MCAST = 0x10;

    public boolean promiscuous;
    private final UsbInterface control;
    private final byte[] macFromDevice;

    public CdcEcmDriver(UsbDeviceConnection c, UsbInterface control, UsbInterface data, UsbEndpoint in, UsbEndpoint out, UsbEndpoint irq, byte[] mac) {
        super(c, data, in, out, irq);
        this.control = control;
        this.macFromDevice = mac;
    }

    @Override
    public String name() {
        return "CDC-ECM (standard USB Ethernet, the chip's second configuration)";
    }

    @Override
    public byte[] probeMac() {
        return macFromDevice;
    }

    @Override
    public void init() throws Exception {
        if (macFromDevice == null) throw new Exception("no MAC address (iMACAddress string unreadable)");
        mac = macFromDevice;
        DebugLog.i("ECM: MAC " + macStr(mac));
        int pf = PF_DIRECTED | PF_BROADCAST | PF_MCAST | PF_ALL_MCAST | (promiscuous ? PF_PROMISC : 0);
        // class request to the communication interface: bmRequestType 0x21 (class, interface, host to device)
        int r = conn.controlTransfer(0x21, SET_ETHERNET_PACKET_FILTER, pf, control.getId(), null, 0, TIMEOUT);
        DebugLog.i("ECM: packet filter 0x" + Integer.toHexString(pf) + " -> " + r);
        if (irq != null) {
            byte[] n = new byte[16];
            for (int i = 0; i < 4; i++) {
                int k = conn.bulkTransfer(irq, n, n.length, 300);
                if (k > 0) DebugLog.i("ECM: notification " + DebugLog.hex(n, 0, k) + describe(n, k));
            }
        }
    }

    private static String describe(byte[] n, int k) {
        if (k >= 8 && (n[1] & 0xff) == 0x00) return " (network " + ((n[2] & 0xff) != 0 ? "connected" : "disconnected") + ")";
        if (k >= 8 && (n[1] & 0xff) == 0x2a) return " (speed change)";
        return "";
    }

    @Override
    public boolean linkUp() {
        return true; // link changes come as notifications on the interrupt endpoint; the receive loop does not read it
    }

    /**
     * Seen on the Pixel: once the vendor-mode set-up has run (an earlier Start in the same power-up), the chip keeps
     * the vendor framing even in the CDC-ECM configuration (24-byte receive header, 8-byte send header). Detected from
     * the received data and followed in both directions.
     */
    private volatile boolean vendorFraming;
    private int noted;

    private boolean looksVendor(byte[] b, int len) {
        if (len < 24 + 18) return false;
        boolean group = (b[0] & 1) != 0;
        boolean toUs = mac != null && b[0] == mac[0] && b[1] == mac[1] && b[2] == mac[2] && b[3] == mac[3] && b[4] == mac[4] && b[5] == mac[5];
        if (group || toUs) return false; // a plain frame starts with a destination we accept
        int l = (b[0] & 0xff) | ((b[1] & 0x07) << 8);
        return l >= 18 && l <= 1522 && 24 + l <= len && (b[24] & 1) != 0 | (b[24] == mac[0] && b[25] == mac[1]);
    }

    @Override
    public boolean send(byte[] frame, int len) {
        if (vendorFraming) {
            int n = Math.max(len, 60);
            byte[] b = new byte[8 + n];
            b[0] = (byte) n;
            b[1] = (byte) (n >> 8);
            b[3] = (byte) 0xc0;
            System.arraycopy(frame, 0, b, 8, len);
            return conn.bulkTransfer(out, b, b.length, TIMEOUT) == b.length;
        }
        int n = Math.max(len, 60);
        byte[] b = frame;
        if (n != len || frame.length < n) {
            b = new byte[n];
            System.arraycopy(frame, 0, b, 0, len);
        }
        boolean ok = conn.bulkTransfer(out, b, n, TIMEOUT) == n;
        if (ok && n % out.getMaxPacketSize() == 0) conn.bulkTransfer(out, b, 0, TIMEOUT); // zero-length packet ends the frame
        return ok;
    }

    @Override
    public void parse(byte[] buf, int len, FrameSink sink) {
        if (!vendorFraming && looksVendor(buf, len)) {
            vendorFraming = true;
            DebugLog.i("ECM: the chip is using its vendor framing (left from an earlier vendor-mode Start): following it");
        }
        if (!vendorFraming) {
            if (len >= 14) sink.onFrame(buf, 0, len);
            return;
        }
        int pos = 0;
        while (len - pos >= 24) {
            int l = (buf[pos] & 0xff) | ((buf[pos + 1] & 0x07) << 8);
            if (l == 0) return;
            if (l < 18 || l > 1522 || pos + 24 + l > len) {
                if (noted++ < 10) DebugLog.i("ECM: unexpected vendor header " + DebugLog.hex(buf, pos, Math.min(32, len - pos)));
                return;
            }
            if ((buf[pos + 1] & 0x80) == 0) sink.onFrame(buf, pos + 24, l - 4);
            pos = (pos + 24 + l + 7) & ~7;
        }
    }

    public UsbInterface control() {
        return control;
    }
}
