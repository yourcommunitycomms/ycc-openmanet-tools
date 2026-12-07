# YCC OpenMANET Tools

<img src="logo/omt-icon.png" alt="YCC OpenMANET Tools logo" width="96" align="right">

An Android app for looking after OpenMANET mesh nodes, especially the **Heltec HT-HD01 V2** plugged into the phone's
USB-C as a wired network. Part of Your Community Communications (YCC). Open source, Apache-2.0 (see LICENSE). No
third-party libraries. Package `org.communitycomms.usbnet` (it started as "YCC USB Ethernet"; the id is kept so updates
carry on).

**Looking for how to get the HT-HD01 V2's USB-C Ethernet working on OpenMANET?** Jump to
[Heltec HT-HD01 V2 USB-C Ethernet on OpenMANET (how we got it working)](#heltec-ht-hd01-v2-usb-c-ethernet-on-openmanet-how-we-got-it-working).

Keywords: HT-HD01, HT-HD01 V2, Heltec, HaLow, 802.11ah, OpenMANET, MM6108, MT7628, USB Ethernet, USB-C, SR9900,
CoreChips, 0fe6:9900, CDC-ECM, cdc_ether, Android, OpenWrt, ht-service, checkkey.

## Tabs

- **My node**: the node this phone is connected to (USB cable or WiFi; found by itself if the address is left blank).
  - **Node login** (root over OpenWrt's ubus web API). The password is kept only when "Remember" is ticked.
  - **OpenMANET** section (collapsible): the OpenMANET and LuCI pages, and **This mesh has no internet**: the node stops
    handing out a gateway and DNS with its DHCP addresses (options 3 and 6 sent empty, `dhcp.ahwlan` or `dhcp.lan`),
    with a confirmation and an exact **Undo**.
  - **Heltec HT-HD01 V2** section (collapsible, opens by itself when the node is an HT-HD01 V2): the same fixes as YCC's
    "HT-HD01 v2 mods", each a switch (off = undo):
    fix Heltec's button scripts (log flood + wrong pins, see below), clear a stale openmanetd lock at start-up,
    USB Ethernet mode, LED and button monitor off after start-up, DNS off, time sync off, mDNS off.
  - **USB connection** (at the bottom): **Connect** switches the SR9900 to its standard CDC-ECM configuration (only if it
    is not there already; never a vendor command) and hands it to Android, which brings up a wired Ethernet network with
    DHCP from the node. This app binds its own connections to it. Optional, off by default: **"Use VPN to force
    10.41.x.x over USB HT-HD01"** (the app drives the chip itself from user space and a VPN carries only the mesh range,
    so other apps reach the mesh while WiFi is on), connect when plugged in without asking, and at phone start-up.
- **My mesh**: openmanetd's API on the node (port 8080, same login): the HaLow settings (channel, mesh name, country,
  security, live frequency and peers) and every node with its address. Next: change channel / width / mesh name /
  password for the whole mesh node by node (Retry / Skip / Undo, from YCC's Mesh controller) and change the IP range.
- **Advanced**: the user-space driver's controls, Run all tests, Native Ethernet test, share the log, updates.

## Heltec HT-HD01 V2 USB-C Ethernet on OpenMANET (how we got it working)

Short version: on OpenMANET 1.8.1 the HT-HD01 V2's USB-C port only ever gave power because Heltec's button script uses
the wrong GPIO numbers. Fix two numbers in `/ht-service/checkkey` (or use this app / YCC), switch the node to USB mode,
and any phone or PC that has the standard **CDC-ECM** driver gets a wired network to the mesh once the USB chip is put in
its second USB configuration.

### The hardware

- **MT7628AN** (HLK-7628N module) running OpenWrt / OpenMANET, plus a **Morse Micro MM6108** HaLow (802.11ah) radio on SDIO.
- The node has one Ethernet port: **MT7628 switch port 0**. **GPIO15** routes it either to the **RJ45 socket (0)** or
  to an on-board **CoreChips SR9900** USB network chip behind the **USB-C** port **(1)**. Switch port 2 is not used.
- The SR9900 shows up on the USB side as **`0fe6:9900`** ("USB 10/100 LAN"). Its serial number string is the MAC.
- The button is **GPIO14**. LEDs are GPIO17/18/19 (blue/green/red). **GPIO39 is the MM6108's BUSY line.**

### The bug (OpenMANET 1.8.1, package `ht-service`)

Linux numbers GPIO *n* in sysfs as *base + n*. Heltec's stock firmware (kernel 5.15) uses base **480**; OpenMANET's
kernel 6.6 uses base **512**. The script was not updated for that:

| | Stock Heltec fw 2.8.5 (kernel 5.15, base 480) | OpenMANET 1.8.1 `checkkey` | Correct on kernel 6.6 (base 512) |
|---|---|---|---|
| Button | 494 = GPIO14 | **550 = GPIO38** (not connected, always reads 1) | **526** = GPIO14 |
| ETH/USB select | 495 = GPIO15 | **551 = GPIO39** (the MM6108 BUSY line!) | **527** = GPIO15 |

So the button never did anything, the USB-C port stayed power-only, and the script held a HaLow chip pin as an output.

A second bug in the same scripts: `checkkey`, `checkstatus`, `config.sh` and `rgb` use `sleep 0.1` / `0.3` / `0.5`.
OpenMANET's BusyBox `sleep` rejects fractions, so the loops run flat out: the log fills with
`sleep: invalid number '0.1'` about once a second, the load sits at 3-4, and `uci get` adds "Entry not found" lines
(`system.applied` and `system.config` are missing).

### The fix

The pin fix is on the branch
[yourcommunitycomms/packages `fix/ht-hd01-v2-gpio`](https://github.com/yourcommunitycomms/packages/tree/fix/ht-hd01-v2-gpio)
(against OpenMANET/packages 24.10: `utils/ht-service/files/checkkey` 550 → 526 and 551 → 527, `PKG_RELEASE` bumped).

By hand on the node (SSH as root; back up first; the `.orig` copies let you undo):

```sh
# 0. FIRST: save the port target, or the node may switch the RJ45 off at the next start (see "Watch out" below)
[ -n "$(uci -q get system.@system[0].target)" ] || { uci set system.@system[0].target=eth; uci commit system; }
cd /ht-service
for f in checkkey checkstatus config.sh rgb; do [ -f $f ] && cp -p $f $f.orig; done
# 1. fractional sleeps -> 1 s, quiet uci lookups
sed -i 's/sleep 0\.[0-9][0-9]*/sleep 1/g; s/uci get /uci -q get /g' checkkey checkstatus config.sh rgb
uci set system.@system[0].applied=0; uci set system.@system[0].config=0; uci commit system
# 2. the pins: button GPIO14 (526), ETH/USB select GPIO15 (527)
sed -i -e 's/^PIN=550/PIN=526/' -e 's/gpio 551 /gpio 527 /g' checkkey
# restart the loops and let go of the MM6108 BUSY line
for p in checkkey:checkkey checkstatus:checkstat; do n=${p%%:*}; kill $(pgrep -f "^/bin/sh /ht-service/$n"); sleep 1; /etc/init.d/${p##*:} restart; done
[ -d /sys/class/gpio/gpio551 ] && echo 551 > /sys/class/gpio/unexport
```

A reflash puts the old scripts back. This app and YCC keep the fix in `/etc/rc.local` so it comes back at every start.

**Button timing** (after the fix the script polls once a second, so hold it a little):
**1-2 s** = switch Ethernet ↔ USB (saved as `system.@system[0].target` = `eth` / `usb`), **3-7 s** = setup mode,
**over 7 s** = factory reset. Presses under about 1 s are missed.

To switch without the button: `uci set system.@system[0].target=usb; uci commit system; /etc/init.d/checkkey restart`
(or, to test only, `echo 527 > /sys/class/gpio/export; echo out > /sys/class/gpio/gpio527/direction; echo 1 > /sys/class/gpio/gpio527/value`;
that one is lost at restart). In USB mode the RJ45 socket stops working.

### Watch out: three more things we hit while fixing it

1. **A fresh flash has no port target, and Heltec's script treats "unset" as USB.** `checkkey` reads
   `uci -q get system.@system[0].target` (stored in `/etc/config/system`). On a freshly flashed node that option does not
   exist, and the script's test is "if it is `eth`, Ethernet; otherwise USB". With the old wrong pins this did nothing.
   **Once the pins are right (526/527), the node switches the port to USB-C at the next start and the RJ45 goes dead**,
   so a node you reach over its Ethernet cable drops off. Save the target first:

   ```sh
   uci set system.@system[0].target=eth; uci commit system
   ```

   (This app and YCC now do that for you, only when it is unset, before the pin fix runs.) If a node has already dropped
   off, reach it another way (over the mesh, or WiFi), run the line above, then `/etc/init.d/checkkey restart`.
   The upstream fix would be a one-line default in `checkkey`: treat an empty target as `eth`.
2. **Don't start the `/ht-service` scripts by hand.** `checkkey` and `checkstatus` are run by procd init scripts
   (`/etc/init.d/checkkey`, `/etc/init.d/checkstat`) with respawn. If you kill them and start a copy yourself, procd
   starts another one too, and two loops fight over the pins and the LEDs. Kill them and restart the init script instead
   (as in the fix above), and check with `pgrep -f "^/bin/sh /ht-service/"` that there is one of each. Also don't put
   the text `/ht-service/checkkey` in a one-line `ssh node "..."` command that runs `pgrep -f`: it matches its own shell
   and kills it.
3. **BusyBox `crond` cuts a crontab line at the first `#`**, even inside quotes. A cron job like
   `sed -n '/# start/,/# end/p' ...` silently becomes `sed -n '/` and does nothing. Keep `#` out of cron lines.

### The phone / PC side: vendor chip → universal CDC-ECM

The SR9900 has **two USB configurations**:

1. **Configuration 1, vendor mode**: an RTL8152-like register protocol. Needs a chip-specific driver (Heltec's Windows
   driver; this app also has one, decoded from that driver, in `Sr9900Driver`). Mainline Linux and Android have **no**
   SR9900 driver (`sr9700` covers 0fe6:9700/9702, `sr9800` covers 0fe6:9800 only).
2. **Configuration 2, standard CDC-ECM**: the universal USB Ethernet class. Every Linux kernel with `cdc_ether`, which
   includes most Android phones, drives it.

So the trick is: **set USB configuration 2 (SET_CONFIGURATION 2) and let go of the device.** The kernel's own `cdc_ether`
binds, `eth0` appears and gets a DHCP address from the node (for example 10.41.0.138 on a 10.41.x.x mesh).

- **Android**: an app with USB permission does `UsbDeviceConnection.setConfiguration(config 2)` then `close()`. Check
  GET_CONFIGURATION (request 0x80 / 0x08) first, because Android's `setConfiguration` fails if the device is already in
  that configuration. Android then shows a wired Ethernet network. It is marked **"no internet" (not validated)**, so it
  never becomes the phone's default network: an app must bind to it (`Network.openConnection`,
  `ConnectivityManager.bindProcessToNetwork`, or request `TRANSPORT_ETHERNET` without `NET_CAPABILITY_INTERNET`), or
  turn WiFi and mobile data off so everything uses it. Tested on a Pixel 8.
- **Gotcha**: if anything initialised the chip in vendor mode first, it keeps vendor framing (24-byte RX / 8-byte TX
  headers) even in configuration 2 until it loses power. Unplugging a phone-powered node power-cycles it (it takes a few
  minutes to boot).
- **Windows**: install Heltec's SR9900 driver (from Heltec's HT-HD01 V2 resources); it uses vendor mode.
- **Linux PC**: switch the configuration, then `cdc_ether` does the rest:
  `echo 2 | sudo tee /sys/bus/usb/devices/<bus-port>/bConfigurationValue`
  (find `<bus-port>` with `lsusb -t` or `grep -l 0fe6 /sys/bus/usb/devices/*/idVendor`), or a `usb_modeswitch` rule
  with `Configuration=2` for 0fe6:9900. Then `ip link` shows the new interface and DHCP runs as usual. (Not yet tried
  on a Linux PC here; the Android result above uses the same kernel driver.)

### Step by step (with this app)

1. Log in on **My node** and turn on **"Fix Heltec's button scripts"** in the Heltec HT-HD01 V2 section (or apply the
   fix by hand, above, or with YCC's HT-HD01 v2 mods).
2. Plug the HT-HD01 V2's USB-C into the phone. The phone powers it.
3. Wait for it to boot (a few minutes).
4. Turn on USB Ethernet mode: the **USB Ethernet mode** switch in the app, or press the node's button for **1-2 s**.
5. Tap **Connect** in the USB connection section. Android allows the USB device, the chip moves to CDC-ECM and the phone
   gets an address from the node.

## Updates

- **Check for updates** (on the Advanced tab) reads `version.txt` (version code, then APK file name) from the update
  folder. Nothing checks in the background. If there is a newer version, tap the note: the app downloads the APK and
  opens Android's installer, as YCC does (Android may first ask you to allow installs from this app; you always tap
  Install yourself).
- Public builds use this repository's latest release (assets `version.txt` and `YCC-OpenMANET-Tools.apk`). A YCC files
  server's `/YCC/Updates/usbeth/` folder works too. A private build can prefill it in `local.properties` (never
  committed): `usbnet.updateUrl=`.

## Notes

- `docs/sr9900-notes.md`: what was learned about the SR9900 (vendor protocol, CDC-ECM, the framing left over after a
  vendor-mode init until the chip loses power).
- `logo/omt-icon.svg`: the app's logo (YCC's ring of nodes with a spanner), in YCC's colours.

## Build

Android SDK (compileSdk 34) and JDK 17. Put `sdk.dir=...` in `local.properties`, then:

```
gradlew assembleRelease
```

The APK is in `app/build/outputs/apk/release/`. Install it by hand (it is not in any app store).

## Licence and credit

Apache-2.0 (see LICENSE). Written for Your Community Communications (YCC), https://github.com/yourcommunitycomms/ycc.
The ubus / openmanetd API classes come from YCC. OpenMANET is its own project; HT-HD01 is a Heltec product. This app is
not affiliated with either.
