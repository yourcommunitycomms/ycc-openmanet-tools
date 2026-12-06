// SPDX-License-Identifier: Apache-2.0
package org.communitycomms.usbnet;

import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;

/**
 * CoreChips SR9700-style command set (register read / write requests like the Davicom DM9601). Kept as a fallback in
 * case the SR9900 turns out to speak this rather than the SR9800 set.
 *
 * Framing: received frames start with 3 bytes (status, length low, length high; the length includes the 4-byte CRC);
 * sent frames start with a 2-byte length.
 */
public final class Sr9700Driver extends ChipDriver {
    static final int READ_REGS = 0x00, WRITE_REGS = 0x01, WRITE_REG = 0x03;
    static final int NCR = 0x00, NSR = 0x01, RCR = 0x05, PAR = 0x10, GPR = 0x1f;
    private final byte[] carry = new byte[4096];
    private int carryLen = 0;
    public boolean promiscuous;

    public Sr9700Driver(UsbDeviceConnection c, UsbInterface i, UsbEndpoint in, UsbEndpoint out, UsbEndpoint irq) {
        super(c, i, in, out, irq);
    }

    @Override
    public String name() {
        return "SR9700-style (DM9601 register set)";
    }

    private int readReg(int reg) {
        byte[] b = new byte[1];
        int r = ctrlIn(READ_REGS, 0, reg, b, 1);
        return r == 1 ? b[0] & 0xff : -1;
    }

    private int writeReg(int reg, int val) {
        return ctrlOut(WRITE_REG, val, reg, null, 0);
    }

    @Override
    public byte[] probeMac() {
        byte[] b = new byte[6];
        int r = ctrlIn(READ_REGS, 0, PAR, b, 6);
        DebugLog.i("SR9700: read PAR regs 0x10-0x15 -> " + r + (r > 0 ? " bytes: " + DebugLog.hex(b, 0, r) : ""));
        return r == 6 && validMac(b) ? b : null;
    }

    @Override
    public void init() throws Exception {
        DebugLog.i("SR9700: reset (NCR 0x01) -> " + writeReg(NCR, 0x01));
        sleep(100);
        DebugLog.i("SR9700: PHY power on (GPR 0x00) -> " + writeReg(GPR, 0x00));
        sleep(50);
        mac = probeMac();
        if (mac == null) throw new Exception("could not read the chip's MAC address");
        DebugLog.i("SR9700: MAC " + macStr(mac));
        // receive enable, discard CRC-error and long frames, pass all multicast (+ promiscuous if asked)
        int rcr = 0x01 | 0x10 | 0x20 | 0x08 | (promiscuous ? 0x02 : 0);
        DebugLog.i("SR9700: receive on (RCR 0x" + Integer.toHexString(rcr) + ") -> " + writeReg(RCR, rcr));
        DebugLog.i("SR9700: read back RCR = " + readReg(RCR) + ", NSR = 0x" + Integer.toHexString(readReg(NSR)));
        for (int i = 0; i < 30 && !linkUp(); i++) sleep(100);
        DebugLog.i("SR9700: link " + (linkUp() ? "UP" : "not up yet"));
    }

    @Override
    public boolean linkUp() {
        int nsr = readReg(NSR);
        return nsr >= 0 && (nsr & 0x40) != 0;
    }

    @Override
    public boolean send(byte[] frame, int len) {
        int n = Math.max(len, 60);
        byte[] b = new byte[n + 2 + ((n + 2) % out.getMaxPacketSize() == 0 ? 1 : 0)];
        b[0] = (byte) n;
        b[1] = (byte) (n >> 8);
        System.arraycopy(frame, 0, b, 2, len);
        return conn.bulkTransfer(out, b, b.length, TIMEOUT) == b.length;
    }

    private int bad = 0;

    @Override
    public void parse(byte[] buf, int len, FrameSink sink) {
        byte[] data = buf;
        int pos = 0, end = len;
        if (carryLen > 0) {
            byte[] j = new byte[carryLen + len];
            System.arraycopy(carry, 0, j, 0, carryLen);
            System.arraycopy(buf, 0, j, carryLen, len);
            data = j;
            end = j.length;
            carryLen = 0;
        }
        while (end - pos >= 3) {
            int status = data[pos] & 0xff;
            int l = (data[pos + 1] & 0xff) | ((data[pos + 2] & 0xff) << 8);
            if (l < 18 || l > 1536 + 4 || (status & 0xbf) != 0) {
                if (bad++ < 20) DebugLog.i("SR9700: unexpected RX header " + DebugLog.hex(data, pos, Math.min(16, end - pos)));
                return;
            }
            if (end - pos - 3 < l) {
                int keep = end - pos;
                if (keep <= carry.length) {
                    System.arraycopy(data, pos, carry, 0, keep);
                    carryLen = keep;
                }
                return;
            }
            sink.onFrame(data, pos + 3, l - 4);
            pos += 3 + l;
        }
    }
}
