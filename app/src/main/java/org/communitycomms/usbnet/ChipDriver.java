// SPDX-License-Identifier: Apache-2.0
package org.communitycomms.usbnet;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;

/**
 * A userspace driver for one USB Ethernet chip family: control-transfer register access, chip set-up, and the
 * framing the chip puts around Ethernet frames on its bulk endpoints.
 */
public abstract class ChipDriver {
    public interface FrameSink {
        void onFrame(byte[] buf, int off, int len);
    }

    protected final UsbDeviceConnection conn;
    protected final UsbInterface intf;
    protected final UsbEndpoint in, out, irq;
    protected byte[] mac;

    protected static final int VENDOR_IN = UsbConstants.USB_DIR_IN | UsbConstants.USB_TYPE_VENDOR; // 0xC0
    protected static final int VENDOR_OUT = UsbConstants.USB_DIR_OUT | UsbConstants.USB_TYPE_VENDOR; // 0x40
    protected static final int TIMEOUT = 1000;

    protected ChipDriver(UsbDeviceConnection conn, UsbInterface intf, UsbEndpoint in, UsbEndpoint out, UsbEndpoint irq) {
        this.conn = conn;
        this.intf = intf;
        this.in = in;
        this.out = out;
        this.irq = irq;
    }

    public abstract String name();

    /** Reads the MAC address from the chip, or null if this command set does not answer. Used to pick the driver. */
    public abstract byte[] probeMac();

    /** Resets and sets up the chip (PHY, receive filter, medium). Logs each step; throws only if it cannot go on. */
    public abstract void init() throws Exception;

    /** True if the Ethernet link (chip to the node's switch port) is up. */
    public abstract boolean linkUp();

    /** Sends one Ethernet frame (destination MAC onwards, no CRC). */
    public abstract boolean send(byte[] frame, int len);

    /** Splits one bulk IN transfer into frames. May keep a partial frame for the next call. */
    public abstract void parse(byte[] buf, int len, FrameSink sink);

    public byte[] mac() {
        return mac;
    }

    public int rxBufferSize() {
        return 16384;
    }

    // ---- control transfer helpers ----

    protected int ctrlIn(int req, int value, int index, byte[] buf, int len) {
        return conn.controlTransfer(VENDOR_IN, req, value, index, buf, len, TIMEOUT);
    }

    protected int ctrlOut(int req, int value, int index, byte[] buf, int len) {
        return conn.controlTransfer(VENDOR_OUT, req, value, index, buf, len, TIMEOUT);
    }

    protected static boolean validMac(byte[] m) {
        if (m == null || m.length < 6) return false;
        boolean zero = true, ff = true;
        for (int i = 0; i < 6; i++) {
            if (m[i] != 0) zero = false;
            if (m[i] != (byte) 0xff) ff = false;
        }
        return !zero && !ff && (m[0] & 1) == 0;
    }

    protected static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    public static String macStr(byte[] m) {
        if (m == null) return "?";
        return DebugLog.hex(m, 0, 6).replace(' ', ':');
    }
}
