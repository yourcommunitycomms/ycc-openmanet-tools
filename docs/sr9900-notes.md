# CoreChips SR9900 notes

Worked out 2026-12-06 from a Pixel 8 log and from the machine code of Heltec's Windows driver
(`SR9900.sys` 2.0.7.0, "Corechip Semiconductor", x64). No datasheet. Not yet confirmed on hardware.

## USB

- 0fe6:9900 "USB 10/100 LAN", USB 2.0, bMaxPacketSize0 64, 2 configurations (descriptor byte 17).
- Interface 0 is vendor class 255/255/0: bulk IN 0x81 (512), bulk OUT 0x02 (512), interrupt IN 0x83 (2 bytes, interval 8).
- The chip answers any vendor request: unknown ones (SR9800 / SR9700 / AX88772 requests) read back zeros, writes
  succeed. So "no error" does not mean the request means anything.
- The serial number string is the node's MAC address (e.g. 00E09A5705CE).

## Second configuration = standard CDC-ECM (found 2026-12-06 from the Pixel 8 descriptor dump)

- Configuration 2: interface 0 class 2/6/0 (CDC Ethernet) with interrupt IN 0x83 (16 bytes); Ethernet functional
  descriptor iMACAddress = string 3 (the serial number), max segment 1514; interface 1 class 10 data, alt 0 no
  endpoints, alt 1 bulk IN 0x81 / OUT 0x02 (512).
- So no vendor driver is needed at all: select configuration 2, claim both, data interface alt 1,
  SET_ETHERNET_PACKET_FILTER (0x21 / 0x43, wIndex = interface 0), raw Ethernet frames on bulk. The app uses this by
  default (CdcEcmDriver); the vendor mode is a debug option.
- Linux: cdc_ether should drive it once configuration 2 is chosen (`echo 2 > /sys/bus/usb/devices/<dev>/bConfigurationValue`,
  or a udev rule); the kernel normally keeps configuration 1 because it is first. Untested.
- Vendor mode on the Pixel (0.1.488768): registers, PHY (Realtek id 001c:c816) and link all worked, MAC
  00:e0:9a:57:05:ce read from the chip, but no bulk IN data arrived and DHCP got no answer; cause unknown.

## Register access (RTL8152-like)

| What | bmRequestType | bRequest | wValue | wIndex | wLength |
|---|---|---|---|---|---|
| read 32-bit register | 0xC0 | 0x05 | address | 0x0100 | 4 |
| write 32-bit register | 0x40 | 0x05 | address | 0x010f | 4 |
| read second space | 0xC0 | 0xb8 | address | 0x4000 | 4 |
| write second space | 0x40 | 0xb9 | address | 0x4000 | 4 |

Driver helpers: read at file offset 0x2ae4, write 0x2b24, write (0xb9) 0x2b6c.

PHY: register 0xde00. Write = `0x80000000 | reg << 16 | value`; read = write `reg << 16`, then read 0xde00, low 16 bits
(helper at 0x2a8c; the Windows driver does not poll a busy bit).

## Start-up sequence (function at 0x3128)

1. 0xc2f0 = MAC bytes 0-3, 0xc2f4 = MAC bytes 4-5 (the chip starts with 0; the function at 0x2bb4 reads them).
2. 0xc010 = 0x0002480e (receive config; RTL8152 RCR: own address, multicast, broadcast).
3. 0xe81c = 0x1dcf0010 (0x1dcf8010 in the link-change handler).
4. 0xe810 = 0x0c000000 (byte 0xe813 = transmit + receive enable; 0x04000000 when halting).
5. PHY: 18=8310, 1f=0004, 10=f31f, 19=7630, 1a=1566, 1f=0000, 0d=0007, 0e=003c, 0d=4007, 0e=0002, 0d=0000,
   04=0de1 (auto; 0c21/0c61/0ce1 for forced 10H/10F/100H), 09=0000, 1f=0000, 00=9200.
6. second space 0x248 = 0 (4 when a setting at adapter+0x40c is on).

Multicast (0x1500-0x1745): CRC32 hash into second space 0x80 / 0x84; 0x98 = receive filter (bit 0x08 multicast,
0x100 set for one flag). "All multicast" = 0x80 and 0x84 = 0xffffffff.

Link status: 0xe908 is read in the status path (RTL8152 PLA_PHYSTATUS); the app uses PHY BMSR.

## Frames

- Send (0x22b3): 8-byte header: bytes 0-1 length, byte 3 = 0xc0 (first + last segment), bytes 4-7 = VLAN / checksum
  offload (0). Several frames per transfer, each padded to 4.
- Receive (0x1cb8): 24-byte header; length = byte0 | (byte1 & 7) << 8, includes the 4-byte CRC; byte1 bit 7 =
  error; length 0 = end; max 0x5f2. Frame at +24, next header at the next multiple of 8.
