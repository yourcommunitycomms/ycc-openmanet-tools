# YCC OpenMANET Tools

An Android app for looking after OpenMANET mesh nodes, especially the Heltec HT-HD01 V2 plugged into the phone's
USB-C. Part of Your Community Communications (YCC). Open source, Apache-2.0 (see LICENSE). No third-party libraries.
Package `org.communitycomms.usbnet` (it started as "YCC USB Ethernet"; the id is kept so updates carry on).

## Tabs

- **My node**: the node on the USB cable.
  - **USB connection, native first.** In USB mode the node's USB-C is a CoreChips SR9900 (`0fe6:9900`). Its second
    USB configuration is standard CDC-ECM, which most phone kernels drive (`cdc_ether`). **Connect** switches the chip
    to that configuration (only if it is not there already; never a vendor command) and hands it to Android, which
    brings up a wired Ethernet network with DHCP from the node. It has no validated internet, so it never becomes the
    phone's default: this app binds its own connections to it and keeps a network request on it. Other apps use the
    cable by themselves only when WiFi and mobile data are off. Tested on a Pixel 8 (Android 17).
  - **"Use VPN to force 10.41.x.x over USB HT-HD01"** (off by default): the app drives the chip itself from user space
    (`Engine`, `CdcEcmDriver`, `NetStack`) and a VPN carries only the mesh range, so other apps reach the mesh while
    WiFi is on. Uses Android's one VPN slot.
  - Connect when plugged in without asking, and at phone start-up (both off by default).
  - **Node login** (root over OpenWrt's ubus web API) and what the node is (name, model, firmware, uptime, load).
  - **This mesh has no internet**: the node stops handing out a gateway and DNS with its DHCP addresses (options 3 and
    6 sent empty, `dhcp.ahwlan` or `dhcp.lan`), with a confirmation and an exact **Undo**.
- **My mesh**: openmanetd's API on the node (port 8080, same login): the HaLow settings (channel, mesh name, country,
  security, live frequency and peers) and every node with its address. Next: change channel / width / mesh name /
  password for the whole mesh node by node (Retry / Skip / Undo, from YCC's Mesh controller) and change the IP range.
- **Advanced**: the user-space driver's controls, Run all tests, Native Ethernet test, log upload / share, updates.

## Updates and logs

- **Check for updates** reads `version.txt` (version code, then APK file name) from the update folder, e.g. a YCC
  files server's `/YCC/Updates/usbeth/` (public, no login), and offers the newer APK.
- **Upload log** POSTs the debug log to `/usbeth/log` on the same server, with an upload-only login (the server keeps it
  as `user:password` in the hidden file `.usbeth_upload` in its data folder). Long-press the button to change it.
- A private build can prefill both in `local.properties` (never committed): `usbnet.updateUrl=`,
  `usbnet.uploadUser=`, `usbnet.uploadPass=`. The public source leaves them empty.

## Notes

- `docs/sr9900-notes.md`: what was learned about the SR9900 (vendor protocol, CDC-ECM, the framing left over after a
  vendor-mode init until the chip loses power).
- Unplugging an HT-HD01 that the phone powers restarts the node (several minutes to boot).
- The node password is kept in the app's private storage only when "Remember the password" is ticked.

## HT-HD01 V2 USB-C findings

- The node has one Ethernet port. A switch pin, **GPIO15** (kernel GPIO 527 on OpenMANET's 6.6 kernel), routes it to
  either the RJ45 socket or a **CoreChips SR9900** USB network chip behind the USB-C port. The button is on GPIO14
  (526). Heltec's OpenMANET 1.8.1 scripts use GPIO38 / GPIO39 instead, so the USB-C port acted as power only;
  YCC's "Fix Heltec's button scripts" (HT-HD01 v2 mods) corrects them.
- The SR9900 (`0fe6:9900`) has two USB configurations: **1** is vendor-specific (an RTL8152-like protocol, decoded
  from Heltec's Windows driver, see `docs/sr9900-notes.md`); **2** is standard **CDC-ECM**. Selecting configuration 2
  and letting go of the device lets Android's own `cdc_ether` driver create an Ethernet network (DHCP from the node).
  Check GET_CONFIGURATION first: Android's setConfiguration fails if the device is already in that configuration.
- After any vendor-mode initialisation the chip keeps vendor framing (24-byte RX / 8-byte TX headers) even in
  configuration 2 until it loses power. This app never sends vendor commands on the normal path.
- Android's Ethernet network for it is not validated (no internet check passes), so it is never the default network:
  apps must bind to it, or other apps use it only when WiFi and mobile data are off.

## Build

Android SDK (compileSdk 34) and JDK 17. Put `sdk.dir=...` in `local.properties`, then:

```
gradlew assembleDebug
```

The APK is in `app/build/outputs/apk/debug/`. Install it by hand (it is not in any app store).

## Licence and credit

Apache-2.0 (see LICENSE). Written for Your Community Communications (YCC), https://github.com/yourcommunitycomms/ycc.
The ubus / openmanetd API classes come from YCC. OpenMANET is its own project; HT-HD01 is a Heltec product. This app is
not affiliated with either.
