// SPDX-License-Identifier: Apache-2.0
package org.communitycomms.usbnet;

import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;

/**
 * CoreChips SR9800-style command set (the same vendor requests and 4-byte length framing as the ASIX AX88772
 * family). The SR9900 in the HT-HD01 V2 is expected to speak this; it is not documented, so every step is logged.
 *
 * Framing: each frame on the bulk endpoints is preceded by a 4-byte header, low 16 bits = length, high 16 bits =
 * the length inverted. Received frames are padded to an even length; one transfer can hold several frames.
 */
public final class Sr9800Driver extends ChipDriver {
    // vendor requests
    static final int SET_SW_MII = 0x06, READ_MII = 0x07, WRITE_MII = 0x08, SET_HW_MII = 0x0a;
    static final int WRITE_RX_CTL = 0x10, READ_RX_CTL = 0x0f, WRITE_IPG = 0x12, READ_NODE_ID = 0x13;
    static final int READ_PHY_ID = 0x19, READ_MEDIUM = 0x1a, WRITE_MEDIUM = 0x1b, WRITE_GPIO = 0x1f;
    static final int SW_RESET = 0x20, SW_PHY_SELECT = 0x22;
    // software reset bits
    static final int RST_CLEAR = 0x00, RST_PRL = 0x08, RST_IPRL = 0x20, RST_IPPD = 0x40;
    // receive control: start operation, accept broadcast, accept multicast, accept all multicast
    static final int RX_SO = 0x0080, RX_AB = 0x0008, RX_AM = 0x0010, RX_AMALL = 0x0002, RX_PRO = 0x0001;
    // medium mode: full duplex, rx flow control, tx flow control, 100 Mb/s, receive enable, AC bit
    static final int MEDIUM_DEFAULT = 0x0002 | 0x0010 | 0x0020 | 0x0200 | 0x0100 | 0x0004;

    private int phyId = 0x10;
    private final byte[] carry = new byte[4096];
    private int carryLen = 0;
    public boolean promiscuous;

    public Sr9800Driver(UsbDeviceConnection c, UsbInterface i, UsbEndpoint in, UsbEndpoint out, UsbEndpoint irq) {
        super(c, i, in, out, irq);
    }

    @Override
    public String name() {
        return "SR9800-style (AX88772 command set)";
    }

    @Override
    public byte[] probeMac() {
        byte[] b = new byte[6];
        int r = ctrlIn(READ_NODE_ID, 0, 0, b, 6);
        DebugLog.i("SR9800: read node id (0x13) -> " + r + (r > 0 ? " bytes: " + DebugLog.hex(b, 0, r) : ""));
        return r == 6 && validMac(b) ? b : null;
    }

    private int reset(int bits, String what) {
        int r = ctrlOut(SW_RESET, bits, 0, null, 0);
        DebugLog.i("SR9800: software reset " + what + " (0x" + Integer.toHexString(bits) + ") -> " + r);
        sleep(150);
        return r;
    }

    private int mdioRead(int reg) {
        byte[] b = new byte[2];
        ctrlOut(SET_SW_MII, 0, 0, null, 0);
        int r = ctrlIn(READ_MII, phyId, reg, b, 2);
        ctrlOut(SET_HW_MII, 0, 0, null, 0);
        return r == 2 ? (b[0] & 0xff) | ((b[1] & 0xff) << 8) : -1;
    }

    private int mdioWrite(int reg, int val) {
        byte[] b = {(byte) val, (byte) (val >> 8)};
        ctrlOut(SET_SW_MII, 0, 0, null, 0);
        int r = ctrlOut(WRITE_MII, phyId, reg, b, 2);
        ctrlOut(SET_HW_MII, 0, 0, null, 0);
        return r;
    }

    @Override
    public void init() throws Exception {
        int r = ctrlOut(WRITE_GPIO, 0x00b0, 0, null, 0); // GPIO2 output high (PHY power on AX88772-style boards)
        DebugLog.i("SR9800: write GPIO 0xb0 -> " + r);
        sleep(50);
        byte[] pid = new byte[2];
        r = ctrlIn(READ_PHY_ID, 0, 0, pid, 2);
        DebugLog.i("SR9800: read PHY id (0x19) -> " + r + (r > 0 ? " bytes: " + DebugLog.hex(pid, 0, r) : ""));
        if (r == 2) {
            int p = pid[1] & 0x1f; // second byte = embedded PHY address on AX88772-style chips
            if (p != 0 && p != 0x1f) phyId = p;
        }
        DebugLog.i("SR9800: using PHY address " + phyId);
        r = ctrlOut(SW_PHY_SELECT, 1, 0, null, 0); // 1 = embedded PHY
        DebugLog.i("SR9800: select embedded PHY -> " + r);
        reset(RST_IPPD | RST_PRL, "PHY power down + reset");
        reset(RST_CLEAR, "clear");
        reset(RST_IPRL, "PHY out of reset");
        r = ctrlOut(WRITE_RX_CTL, 0, 0, null, 0);
        DebugLog.i("SR9800: receive off -> " + r);
        byte[] m = probeMac();
        if (m == null) throw new Exception("could not read the chip's MAC address");
        mac = m;
        DebugLog.i("SR9800: MAC " + macStr(mac));
        int id1 = mdioRead(2), id2 = mdioRead(3);
        DebugLog.i(String.format("SR9800: PHY id regs 2/3 = %04x %04x", id1 & 0xffff, id2 & 0xffff));
        DebugLog.i("SR9800: PHY reset (BMCR 0x8000) -> " + mdioWrite(0, 0x8000));
        sleep(150);
        DebugLog.i("SR9800: advertise 10/100 full/half (0x01e1) -> " + mdioWrite(4, 0x01e1));
        DebugLog.i("SR9800: restart autonegotiation (BMCR 0x1200) -> " + mdioWrite(0, 0x1200));
        r = ctrlOut(WRITE_MEDIUM, MEDIUM_DEFAULT, 0, null, 0);
        DebugLog.i("SR9800: medium mode 0x" + Integer.toHexString(MEDIUM_DEFAULT) + " -> " + r);
        r = ctrlOut(WRITE_IPG, 0x15 | (0x0c << 8), 0x12, null, 0);
        DebugLog.i("SR9800: inter-packet gaps -> " + r);
        int rx = RX_SO | RX_AB | RX_AM | RX_AMALL | (promiscuous ? RX_PRO : 0);
        r = ctrlOut(WRITE_RX_CTL, rx, 0, null, 0);
        DebugLog.i("SR9800: receive on (0x" + Integer.toHexString(rx) + ") -> " + r);
        byte[] b = new byte[2];
        r = ctrlIn(READ_RX_CTL, 0, 0, b, 2);
        DebugLog.i("SR9800: read back receive control -> " + r + (r > 0 ? " " + DebugLog.hex(b, 0, r) : ""));
        r = ctrlIn(READ_MEDIUM, 0, 0, b, 2);
        DebugLog.i("SR9800: read medium status -> " + r + (r > 0 ? " " + DebugLog.hex(b, 0, r) : ""));
        for (int i = 0; i < 30 && !linkUp(); i++) sleep(100);
        DebugLog.i("SR9800: link " + (linkUp() ? "UP" : "not up yet") + String.format(" (BMSR %04x)", mdioRead(1) & 0xffff));
    }

    @Override
    public boolean linkUp() {
        int bmsr = mdioRead(1);
        return bmsr >= 0 && (bmsr & 0x0004) != 0;
    }

    @Override
    public boolean send(byte[] frame, int len) {
        int total = len + 4;
        boolean pad = total % out.getMaxPacketSize() == 0; // a transfer that fills whole packets needs a pad word
        byte[] b = new byte[total + (pad ? 4 : 0)];
        int hdr = (len & 0xffff) | ((~len & 0xffff) << 16);
        b[0] = (byte) hdr;
        b[1] = (byte) (hdr >> 8);
        b[2] = (byte) (hdr >> 16);
        b[3] = (byte) (hdr >> 24);
        System.arraycopy(frame, 0, b, 4, len);
        if (pad) {
            b[total] = 0;
            b[total + 1] = 0;
            b[total + 2] = (byte) 0xff;
            b[total + 3] = (byte) 0xff;
        }
        return conn.bulkTransfer(out, b, b.length, TIMEOUT) == b.length;
    }

    private int badHeaders = 0;

    @Override
    public void parse(byte[] buf, int len, FrameSink sink) {
        byte[] data = buf;
        int pos = 0, end = len;
        if (carryLen > 0) { // a frame split over two transfers
            byte[] j = new byte[carryLen + len];
            System.arraycopy(carry, 0, j, 0, carryLen);
            System.arraycopy(buf, 0, j, carryLen, len);
            data = j;
            end = j.length;
            carryLen = 0;
        }
        while (end - pos >= 4) {
            int lo = (data[pos] & 0xff) | ((data[pos + 1] & 0xff) << 8);
            int hi = (data[pos + 2] & 0xff) | ((data[pos + 3] & 0xff) << 8);
            if ((lo ^ hi) != 0xffff || lo < 14 || lo > 1536) {
                if (badHeaders++ < 20)
                    DebugLog.i("SR9800: unexpected RX header " + DebugLog.hex(data, pos, Math.min(16, end - pos)) + " (transfer " + len + " bytes)");
                return; // lost sync: drop the rest of this transfer
            }
            if (end - pos - 4 < lo) { // rest of this frame comes in the next transfer
                int keep = end - pos;
                if (keep <= carry.length) {
                    System.arraycopy(data, pos, carry, 0, keep);
                    carryLen = keep;
                }
                return;
            }
            sink.onFrame(data, pos + 4, lo);
            pos += 4 + lo + (lo & 1);
        }
    }
}
