// SPDX-License-Identifier: Apache-2.0
package org.communitycomms.usbnet;

import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;

import java.security.SecureRandom;

/**
 * CoreChips SR9900. Not documented; this follows what Heltec's Windows driver (SR9900.sys 2.0.7.0) sends, worked out
 * from its machine code (see docs/sr9900-notes.md). It is a Realtek RTL8152-style design:
 * <ul>
 * <li>Registers are 32-bit, read with vendor request 0x05 (wIndex 0x0100) and written with 0x05 (wIndex 0x010f,
 * byte-enable for all four bytes). A second space is read with 0xb8 and written with 0xb9 (wIndex 0x4000).</li>
 * <li>PHY registers go through register 0xde00: bit 31 = write, bits 16-20 = PHY register, low 16 bits = data.</li>
 * <li>Sent frames: an 8-byte header (length | first + last segment bits, then 4 bytes of 0).</li>
 * <li>Received frames: a 24-byte header whose first 11 bits are the length including the 4-byte CRC (bit 15 =
 * error), the frame, then padding to a multiple of 8. One transfer can hold several frames.</li>
 * <li>The chip starts with MAC address 0; the driver writes one to 0xc2f0 / 0xc2f4. The node's USB serial number is
 * its MAC address (00E09A......), so that is used.</li>
 * </ul>
 */
public final class Sr9900Driver extends ChipDriver {
    static final int REQ_REG = 0x05, REQ_URD = 0xb8, REQ_UWR = 0xb9;
    static final int IDX_READ = 0x0100, IDX_WRITE = 0x010f, IDX_U = 0x4000;
    static final int MAC_LO = 0xc2f0, MAC_HI = 0xc2f4, RCR = 0xc010, CRWECR = 0xe81c, CR = 0xe810, PHYAR = 0xde00, PHYSTATUS = 0xe908;
    static final int U_MAR0 = 0x80, U_MAR4 = 0x84, U_RXF = 0x98, U_248 = 0x248;

    public boolean promiscuous;
    private final String serial;
    private int badHeaders = 0;

    public Sr9900Driver(UsbDeviceConnection c, UsbInterface i, UsbEndpoint in, UsbEndpoint out, UsbEndpoint irq, String serial) {
        super(c, i, in, out, irq);
        this.serial = serial;
    }

    @Override
    public String name() {
        return "SR9900 (RTL8152-style, from Heltec's Windows driver)";
    }

    // ---- registers ----

    /** 32-bit register read, or -1. */
    long rd(int addr) {
        byte[] b = new byte[4];
        int r = ctrlIn(REQ_REG, addr, IDX_READ, b, 4);
        return r == 4 ? le32(b) : -1;
    }

    int wr(int addr, long v) {
        return ctrlOut(REQ_REG, addr, IDX_WRITE, le(v), 4);
    }

    long urd(int addr) {
        byte[] b = new byte[4];
        int r = ctrlIn(REQ_URD, addr, IDX_U, b, 4);
        return r == 4 ? le32(b) : -1;
    }

    int uwr(int addr, long v) {
        return ctrlOut(REQ_UWR, addr, IDX_U, le(v), 4);
    }

    private static long le32(byte[] b) {
        return (b[0] & 0xffL) | ((b[1] & 0xffL) << 8) | ((b[2] & 0xffL) << 16) | ((b[3] & 0xffL) << 24);
    }

    private static byte[] le(long v) {
        return new byte[]{(byte) v, (byte) (v >> 8), (byte) (v >> 16), (byte) (v >> 24)};
    }

    private static String h(long v) {
        return v < 0 ? "failed" : String.format("%08x", v);
    }

    int phyRead(int reg) {
        if (wr(PHYAR, (long) (reg & 0x1f) << 16) < 0) return -1;
        long v = -1;
        for (int i = 0; i < 10; i++) { // Realtek style: bit 31 turns on when the read is done
            v = rd(PHYAR);
            if (v < 0 || (v & 0x80000000L) != 0) break;
            sleep(1);
        }
        return v < 0 ? -1 : (int) (v & 0xffff);
    }

    int phyWrite(int reg, int val) {
        int r = wr(PHYAR, 0x80000000L | ((long) (reg & 0x1f) << 16) | (val & 0xffff));
        for (int i = 0; i < 10 && r >= 0; i++) { // and turns off when a write is done
            long v = rd(PHYAR);
            if (v < 0 || (v & 0x80000000L) == 0) break;
            sleep(1);
        }
        return r;
    }

    // ---- set-up ----

    /** MAC from the USB serial number (12 hex digits), or null. */
    private byte[] serialMac() {
        if (serial == null || !serial.matches("[0-9A-Fa-f]{12}")) return null;
        byte[] m = new byte[6];
        for (int i = 0; i < 6; i++) m[i] = (byte) Integer.parseInt(serial.substring(i * 2, i * 2 + 2), 16);
        return validMac(m) ? m : null;
    }

    @Override
    public byte[] probeMac() {
        long lo = rd(MAC_LO), hi = rd(MAC_HI);
        DebugLog.i("SR9900: MAC registers 0xc2f0/0xc2f4 = " + h(lo) + " " + h(hi));
        if (lo < 0 || hi < 0) return null;
        byte[] m = {(byte) lo, (byte) (lo >> 8), (byte) (lo >> 16), (byte) (lo >> 24), (byte) hi, (byte) (hi >> 8)};
        return validMac(m) ? m : null;
    }

    @Override
    public void init() throws Exception {
        DebugLog.i("SR9900: registers before set-up: RCR(c010)=" + h(rd(RCR)) + " CR(e810)=" + h(rd(CR)) + " e81c=" + h(rd(CRWECR))
                + " PHYSTATUS(e908)=" + h(rd(PHYSTATUS)) + " U98=" + h(urd(U_RXF)) + " U248=" + h(urd(U_248)));
        int id1 = phyRead(2), id2 = phyRead(3);
        DebugLog.i(String.format("SR9900: PHY id %04x %04x, BMCR %04x, BMSR %04x", id1 & 0xffff, id2 & 0xffff, phyRead(0) & 0xffff, phyRead(1) & 0xffff)
                + (id1 <= 0 && id2 <= 0 || id1 == 0xffff ? " (PHY not answering: register access may be wrong)" : ""));

        byte[] m = probeMac();
        String src = "chip";
        if (m == null) {
            m = serialMac();
            src = "USB serial number";
        }
        if (m == null) {
            m = new byte[6];
            new SecureRandom().nextBytes(m);
            m[0] = (byte) ((m[0] & 0xfc) | 0x02); // locally administered, unicast
            src = "random (no serial number)";
        }
        mac = m;
        DebugLog.i("SR9900: MAC " + macStr(mac) + " (from " + src + ")");
        long hiOld = rd(MAC_HI);
        long lo = (m[0] & 0xffL) | ((m[1] & 0xffL) << 8) | ((m[2] & 0xffL) << 16) | ((m[3] & 0xffL) << 24);
        long hi = (m[4] & 0xffL) | ((m[5] & 0xffL) << 8) | (hiOld > 0 ? hiOld & 0xffff0000L : 0);
        DebugLog.i("SR9900: write MAC -> " + wr(MAC_LO, lo) + ", " + wr(MAC_HI, hi));

        long rcr = 0x0002480eL | (promiscuous ? 0x01 : 0); // accept own address, multicast, broadcast (+ all if asked)
        DebugLog.i("SR9900: receive config (c010=" + h(rcr) + ") -> " + wr(RCR, rcr));
        DebugLog.i("SR9900: e81c=1dcf0010 -> " + wr(CRWECR, 0x1dcf0010L));
        DebugLog.i("SR9900: transmit + receive on (e810=0c000000) -> " + wr(CR, 0x0c000000L));

        // PHY set-up, in the order the Windows driver uses
        int[][] phy = {{0x18, 0x8310}, {0x1f, 0x0004}, {0x10, 0xf31f}, {0x19, 0x7630}, {0x1a, 0x1566}, {0x1f, 0x0000},
                {0x0d, 0x0007}, {0x0e, 0x003c}, {0x0d, 0x4007}, {0x0e, 0x0002}, {0x0d, 0x0000},
                {0x04, 0x0de1}, {0x09, 0x0000}, {0x1f, 0x0000}, {0x00, 0x9200}};
        StringBuilder pr = new StringBuilder();
        for (int[] p : phy) pr.append(String.format(" %02x=%04x:%d", p[0], p[1], phyWrite(p[0], p[1])));
        DebugLog.i("SR9900: PHY writes" + pr);
        DebugLog.i("SR9900: U248=0 -> " + uwr(U_248, 0));
        // all multicast (mDNS, the OpenMANET talk groups), as the Windows driver does for "all multicast"
        long rxf = urd(U_RXF);
        DebugLog.i("SR9900: multicast filter all -> " + uwr(U_MAR0, 0xffffffffL) + ", " + uwr(U_MAR4, 0xffffffffL)
                + (rxf >= 0 ? ", U98 " + h(rxf) + " -> " + uwr(U_RXF, rxf | 0x08) : ""));
        DebugLog.i("SR9900: read back MAC " + h(rd(MAC_LO)) + " " + h(rd(MAC_HI)) + ", RCR " + h(rd(RCR)) + ", CR " + h(rd(CR)));
        for (int i = 0; i < 50 && !linkUp(); i++) sleep(100);
        DebugLog.i(String.format("SR9900: link %s (BMSR %04x, PHYSTATUS %s)", linkUp() ? "UP" : "not up yet", phyRead(1) & 0xffff, h(rd(PHYSTATUS))));
    }

    @Override
    public boolean linkUp() {
        phyRead(1); // the link bit latches low: the second read is the current state
        int bmsr = phyRead(1);
        return bmsr > 0 && bmsr != 0xffff && (bmsr & 0x0004) != 0;
    }

    @Override
    public int rxBufferSize() {
        return 32768;
    }

    @Override
    public boolean send(byte[] frame, int len) {
        int n = Math.max(len, 60);
        byte[] b = new byte[8 + n];
        b[0] = (byte) n;
        b[1] = (byte) (n >> 8);
        b[3] = (byte) 0xc0; // first + last segment
        System.arraycopy(frame, 0, b, 8, len);
        return conn.bulkTransfer(out, b, b.length, TIMEOUT) == b.length;
    }

    @Override
    public void parse(byte[] buf, int len, FrameSink sink) {
        int pos = 0;
        while (len - pos >= 24) {
            int l = (buf[pos] & 0xff) | ((buf[pos + 1] & 0x07) << 8);
            if (l == 0) return;
            boolean err = (buf[pos + 1] & 0x80) != 0;
            if (l < 18 || l > 1522 || pos + 24 + l > len) {
                if (badHeaders++ < 20)
                    DebugLog.i("SR9900: unexpected RX header " + DebugLog.hex(buf, pos, Math.min(32, len - pos)) + " (transfer " + len + " bytes)");
                return;
            }
            if (!err) sink.onFrame(buf, pos + 24, l - 4);
            else if (badHeaders++ < 20) DebugLog.i("SR9900: frame with error bit, " + l + " bytes");
            pos += 24 + l;
            pos = (pos + 7) & ~7;
        }
    }
}
