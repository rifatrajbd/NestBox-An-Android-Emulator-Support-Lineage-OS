<div align="center">

<img src="docs/nestbox-banner.png" alt="NestBox: run a second Android inside your phone, no root and no PC, Android 17, 16, 13 and 10" width="820" />

# NestBox – run a virtual Android on your phone, no root

[![Latest release](https://img.shields.io/github/v/release/rifatrajbd/NestBox-An-Android-Emulator-Support-Lineage-OS?label=release&color=4C8DFF)](https://github.com/rifatrajbd/NestBox-An-Android-Emulator-Support-Lineage-OS/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/rifatrajbd/NestBox-An-Android-Emulator-Support-Lineage-OS/total?color=4C8DFF)](https://github.com/rifatrajbd/NestBox-An-Android-Emulator-Support-Lineage-OS/releases)
[![Stars](https://img.shields.io/github/stars/rifatrajbd/NestBox-An-Android-Emulator-Support-Lineage-OS?style=flat&logo=github&color=ffb300)](https://github.com/rifatrajbd/NestBox-An-Android-Emulator-Support-Lineage-OS)
[![License: GPL v3](https://img.shields.io/badge/License-GPL_v3-blue.svg)](LICENSE)
[![Telegram](https://img.shields.io/badge/Telegram-nestboxos-26A5E4?logo=telegram&logoColor=white)](https://t.me/nestboxos)

**[⬇️ Download the APK](https://github.com/rifatrajbd/NestBox-An-Android-Emulator-Support-Lineage-OS/releases/latest)** ·
**[Telegram: news and help](https://t.me/nestboxos)** ·
**[Buy Me a Coffee](https://buymeacoffee.com/rhneon)** ☕

</div>

**NestBox is a free Android app that runs a second, complete Android inside your phone.** It needs no root
and no PC. Choose **Android 17, 16, 13 or 10**, based on LineageOS, with or without Google Play, and use it in
full screen like a VMOS-style virtual phone. Machines draw on your phone's own GPU, and you can run several at once.

> [!NOTE]
> **New in 0.9:** Android 17 Mini and Android 13 Mini, the lightest systems; clipboard shared with the phone; faster drawing in heavy apps
> such as Chrome; one-tap logs; and a start and GPU fix for some phones, found in a user's logs.

> [!WARNING]
> Tested mainly on one phone (Redmi Note 14 Pro+, HyperOS 3). Expect bugs on others, and do not
> keep anything important only inside a machine.

## Contents

- [Android versions you can run](#android-versions-you-can-run)
- [Features](#features)
- [Supported phones](#supported-phones)
- [Download and install](#download-and-install)
- [Setup on Xiaomi, Redmi and POCO (HyperOS)](#setup-on-xiaomi-redmi-and-poco-hyperos)
- [How to use NestBox](#how-to-use-nestbox)
- [FAQ](#faq)
- [Troubleshooting](#troubleshooting)
- [Roadmap](#roadmap)
- [Community and support](#community-and-support)
- [Screenshots](#screenshots)
- [Credits and license](#credits-and-license)

## Android versions you can run

| System | Google Play | Camera | 32-bit apps | Download |
|---|:---:|:---:|:---:|---:|
| **Android 17 + Google** | ✅ | ✅ | – | 1.1 GB |
| **Android 17 Lite** | – | ✅ | – | 1.0 GB |
| **Android 17 Mini** (lightest: no camera, Bluetooth or NFC) | – | – | – | 0.8 GB |
| **Android 16 Lite** | – | ✅ | if the phone supports them | 1.1 GB |
| **Android 13 + Google** | ✅ | ✅ | – | 0.9 GB |
| **Android 13 Lite** | – | ✅ | – | 0.7 GB |
| **Android 13 Mini** (smallest: no Bluetooth or NFC) | – | ✅ | – | 0.6 GB |
| **Android 10 + Google** | ✅ | – | if the phone supports them | 0.8 GB |

NestBox downloads the system for you. You can also import your own `.vrom` file. Each machine takes about 6 GB of storage.

## Features

**Runs without root**
- Machines run as normal app processes: no root, no PC, no unlocked bootloader
- Several Android machines at once, each with a Stop notification
- Lifts Android's limit of 32 background processes on the phone itself, through Wireless debugging

**Fast**
- GPU acceleration through the phone's own Vulkan driver (1.1 or newer). If the driver fails, the machine switches to software rendering by itself
- Four presets: Battery, Balanced, Performance and Max
- Screen sizes from 540×1200 for low-end phones to 1080×2400
- Low memory mode, on by itself below 8 GB of RAM

**Made for daily use**
- Full screen with nothing on top; tap with **three fingers** to minimize
- Machine cards with the last screen, live RAM and temperature
- Copy installed apps, APKs and files from the phone into a machine
- Copy text on the phone and paste it in the machine, and the other way round (can be turned off in Settings)
- Kill detection with **Resume**, and a guided setup for Xiaomi HyperOS

**In your control**
- Root inside the machine only, with a prompt for each app; the phone stays unrooted
- Spoof location, region, carrier and device model
- A made-up serial number, Android ID, MAC and IP address for each machine, never the phone's

## Supported phones

**Minimum:** arm64 phone, Android 10, 6 GB of RAM, 8 GB of free storage.
**Recommended:** 12 GB of RAM and a Snapdragon phone with an Adreno GPU.

| Phone | Status |
|---|---|
| Redmi Note 14 Pro+ · Snapdragon 7s Gen 3 · Adreno 810 · HyperOS 3 (Android 16) | ✅ Android 17, 16, 13 and 10 run on the GPU |
| Other Snapdragon phones (Adreno GPU) | ❔ Untested, expected to work |
| MediaTek, Exynos and other phones with a Mali GPU | 🧪 More GPU fixes in 0.9.0, made from users' logs; not tested on such a phone here. [Tell us how it goes](https://github.com/rifatrajbd/NestBox-An-Android-Emulator-Support-Lineage-OS/issues) |

Android 4.4 and other fully 32-bit systems can't run: recent phones have no 32-bit CPU mode.

## Download and install

1. Download `NestBox-<version>.apk` from the [latest release](https://github.com/rifatrajbd/NestBox-An-Android-Emulator-Support-Lineage-OS/releases/latest).
2. Open it on the phone and allow installing from your browser or file manager.
   On HyperOS, accept the security scan prompt.
3. Open NestBox, follow the setup, and tap **New machine**.

Updates install over older versions and keep your machines.

## Setup on Xiaomi, Redmi and POCO (HyperOS)

HyperOS closes background apps aggressively. The **Xiaomi setup** screen opens on first launch. Tap **Fix** on each row:

| Row | What to do |
|---|---|
| Autostart | Turn it on in the screen that opens |
| Battery: No restrictions | Choose *No restrictions* |
| Lock in Recents | Open Recents, long-press the NestBox card, tap the lock |
| Floating windows | Allow *Display pop-up windows* |
| Background process limit | See below |

### Turn off the 32-process limit (phantom process killer) without a PC

Android stops apps that run more than 32 processes, and a machine runs 60 or more. NestBox turns the limit off
through Wireless debugging on the phone itself:

1. Connect to Wi-Fi and tap **Open Wireless debugging**.
2. Turn Wireless debugging on and tap **Pair device with pairing code**.
3. Type the 6-digit code into the **NestBox notification**.

> [!TIP]
> If HyperOS refuses the change, turn on **USB debugging (Security settings)** in Developer options
> and pair again.

## How to use NestBox

- **Create a machine:** **New machine** → system → preset and resolution → features → **Create and start**.
- **Skip the download:** copy the system's files to the phone's **Download** or **Nestbox/roms** folder first;
  NestBox finds them by size and checksum.
- **Inside a machine:** the phone's back gesture goes to the machine. **Tap with three fingers** or press Home to minimize.
- **Machine card:** **Enter**, **Power off**, and below that system switches, performance and **Delete machine**.

### Copy apps and files into a machine

Open **Transfer** on the machine card while the machine runs.
- **Apps:** **Copy** installs a phone app in the machine, split APKs too; **Install APK from storage** takes any APK.
- **Files:** the phone's `/sdcard/Nestbox` folder is shared live as `/sdcard/Host` in the machine.

### Root inside the machine

Turn on **Root** on the machine card, then restart the machine. Apps get root with `su` inside the machine only.
Each app has to ask first, and root stays hidden from the others.

### Spoof location, region, device model and IDs

Open **Spoof** on the machine card, choose, and tap **Apply to machine**.
- **Location and region** apply right away. Location needs Android 12 or later in the machine.
- **Device model, language and serial number** apply from the next start.
- **Device IDs:** tap a row to type your own value or get a random one.

## FAQ

### Do I need root to run a second Android?
No. NestBox is a normal app, and your phone stays unrooted. You can still turn on root inside a machine.

### Is NestBox an Android emulator?
It is used like one, but it doesn't emulate a processor. The second Android runs directly on your phone's CPU and
kernel, which is why it needs an arm64 phone. It does not run on Windows, macOS or iPhone.

### Is NestBox an alternative to VMOS?
Yes, it has the same idea: a virtual phone in an app. NestBox is free and licensed under the GPL-3.0, and offers Android 10 to 17.
It is not affiliated with VMOS.

### Can I use Google Play in the second Android?
Yes, with one of the **+ Google** systems: Android 17, 13 or 10. The Lite systems have no Google apps and use less memory.

### Does it work on MediaTek phones?
Version 0.8.9 fixes GPU problems reported on MediaTek phones, but this hasn't been confirmed on a real one yet.
If the GPU driver fails, the machine uses software rendering, which is slower.

### Can I run banking apps or games?
Many apps run. Those that check Play Integrity or detect virtual environments may refuse to.

## Troubleshooting

### A machine fails to start
NestBox saves a folder to `/sdcard/Nestbox/logs/<machine>-<time>/` (or `Android/data/app.nbox/files/logs` without
storage permission). [Open an issue](https://github.com/rifatrajbd/NestBox-An-Android-Emulator-Support-Lineage-OS/issues)
and attach it, or ask on [Telegram](https://t.me/nestboxos).

### The machine was closed in the background
Finish every row of the [Xiaomi setup](#setup-on-xiaomi-redmi-and-poco-hyperos), especially *Battery: No restrictions*,
*Lock in Recents* and the *Background process limit*. A closed machine shows **Stopped by system** with **Resume**.

### It uses a lot of memory or feels slow
Use **720×1600** or smaller and keep **GPU acceleration** on. With 12 GB of RAM choose **Performance** or **Max**;
with 6–8 GB choose **Balanced** and turn on **Low memory mode** (Settings › Engine). The first start prepares apps in
the background for a few minutes, so later starts are faster. Phones slow down when hot, so keep yours cool.

## Roadmap

- [x] Android 17, 16, 13 and 10
- [x] GPU acceleration in every system
- [x] Camera in Android 13, 16 and 17
- [x] Root switch, app and file transfer, clipboard sync
- [x] Region, device, location and device ID spoofing
- [ ] Android 16 with Google Play
- [ ] Android 11, 12, 14 and 15
- [ ] Magisk and LSPosed
- [ ] Floating window and floating ball
- [ ] Location joystick
- [ ] Snapshots, export and import, repair and factory reset

## Community and support

- **Telegram:** [t.me/nestboxos](https://t.me/nestboxos) for news, help and feedback
- **Bugs:** [open an issue](https://github.com/rifatrajbd/NestBox-An-Android-Emulator-Support-Lineage-OS/issues) and attach the file from **Send logs** on the machine's page
- **Support the project:** star the repository, or [buy me a coffee](https://buymeacoffee.com/rhneon)
- **Made by** [rifatrajbd](https://github.com/rifatrajbd) · [rifathossan.com](https://rifathossan.com)

## Screenshots

NestBox on a Redmi Note 14 Pro+.

| Android 17 | Android 16 | Android 13 + Google | Android 10 + Google |
|:---:|:---:|:---:|:---:|
| <img src="docs/screenshots/android17.png" width="200" alt="Android 17 home screen running in NestBox without root" /> | <img src="docs/screenshots/android16.png" width="200" alt="Android 16 running inside an Android phone in NestBox" /> | <img src="docs/screenshots/android13.png" width="200" alt="Android 13 virtual machine with Google Play in NestBox" /> | <img src="docs/screenshots/android10.png" width="200" alt="Android 10 virtual machine with Google Play in NestBox" /> |

| Choose a system | Performance and screen size | Root app | Xiaomi setup |
|:---:|:---:|:---:|:---:|
| <img src="docs/screenshots/new-machine.png" width="200" alt="Choosing the Android version for a new NestBox machine" /> | <img src="docs/screenshots/screen-size.png" width="200" alt="Performance presets and screen size in NestBox" /> | <img src="docs/screenshots/root.png" width="200" alt="Root permissions for each app inside a NestBox machine" /> | <img src="docs/screenshots/setup.png" width="200" alt="Xiaomi HyperOS setup screen in NestBox" /> |

## Credits and license

NestBox is made by [rifatrajbd](https://github.com/rifatrajbd) and licensed under the
**[GNU GPL v3.0](LICENSE)**. This repository has the app's source and all changes to GPL code. NestBox's changes to
the MIT-licensed tawcroot for some Android versions, and a few separate add-on programs, are not included, so a
build from this source is meant for Android 13. NestBox uses these open-source projects:

- [Wayondroid](https://github.com/yoro1836/wayondroid): the base the engine was developed from (GPL-3.0; its tawcroot runtime is MIT)
- [Waydroid](https://waydro.id) and [LineageOS](https://lineageos.org): the Android system images (16 by [WayDroid-ATV](https://github.com/WayDroid-ATV), shared here with the author's permission; 17 by [webOS-ports](https://github.com/webOS-ports/waydroid-images))
- [libadb-android](https://github.com/MuntashirAkon/libadb-android), [Conscrypt](https://github.com/google/conscrypt)
- Fonts: Roboto Flex and JetBrains Mono (SIL Open Font License)

> [!CAUTION]
> NestBox is a personal project, not affiliated with Xiaomi, VMOS, Waydroid, LineageOS or Google.
> Spoofing features may break the terms of some games and services; use them responsibly.
