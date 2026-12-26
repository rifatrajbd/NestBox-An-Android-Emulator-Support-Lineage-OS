<div align="center">

<img src="docs/logo.svg" alt="NestBox logo" width="112" />

# NestBox

### Run a second Android inside your phone — no root, no PC

[![Latest release](https://img.shields.io/github/v/release/rifatrajbd/NestBox-An-Android-Emulator-Support-Lineage-OS?label=release&color=4C8DFF)](https://github.com/rifatrajbd/NestBox-An-Android-Emulator-Support-Lineage-OS/releases)
[![Downloads](https://img.shields.io/github/downloads/rifatrajbd/NestBox-An-Android-Emulator-Support-Lineage-OS/total?color=4C8DFF)](https://github.com/rifatrajbd/NestBox-An-Android-Emulator-Support-Lineage-OS/releases)
[![Telegram](https://img.shields.io/badge/Telegram-nestboxos-26A5E4?logo=telegram&logoColor=white)](https://t.me/nestboxos)
[![Buy Me a Coffee](https://img.shields.io/badge/Buy%20Me%20a%20Coffee-rhneon-FFDD00?logo=buymeacoffee&logoColor=black)](https://buymeacoffee.com/rhneon)
[![Android](https://img.shields.io/badge/Android-10%2B-3DDC84?logo=android&logoColor=white)](#-device-compatibility)
[![Guest](https://img.shields.io/badge/machines-Android%2010%20%C2%B7%2013%20%C2%B7%2016%20%C2%B7%2017-1f2f4d)](#-engine)
[![License: GPL v3](https://img.shields.io/badge/License-GPL_v3-blue.svg)](LICENSE)
[![Stars](https://img.shields.io/github/stars/rifatrajbd/NestBox-An-Android-Emulator-Support-Lineage-OS?style=flat&logo=github&color=ffb300)](https://github.com/rifatrajbd/NestBox-An-Android-Emulator-Support-Lineage-OS/stargazers)

</div>

NestBox runs full Android machines inside a normal app, in the style of VMOS. It boots
**Android 17, 16, 13 and 10** on the phone's own hardware, and is tuned to survive
Xiaomi's HyperOS, which closes background apps aggressively.

> [!NOTE]
> **New in 0.8.9: Android 17**, with or without Google Play. Every system is faster and draws on the GPU,
> Android 10 too, and GPU acceleration now also supports phones with older Vulkan 1.1 drivers (many MediaTek ones).
> Video recording and playback work in Android 13 + Google, which has a new, smaller system.

**News, help and feedback: [t.me/nestboxos](https://t.me/nestboxos)** · **Support NestBox: [buymeacoffee.com/rhneon](https://buymeacoffee.com/rhneon)** ☕

> [!WARNING]
> Tested mainly on one phone (Redmi Note 14 Pro+, HyperOS 3). Expect bugs on others, and do not
> keep anything important only inside a machine.

## 📑 Contents

- [Features](#-features)
- [Engine](#-engine)
- [Device compatibility](#-device-compatibility)
- [Download and install](#-download-and-install)
- [First-time setup](#-first-time-setup)
- [Using NestBox](#-using-nestbox)
- [FAQ and troubleshooting](#-faq-and-troubleshooting)
- [Roadmap](#-roadmap)
- [Community](#-community)
- [Screenshots](#-screenshots)
- [Credits and license](#-credits-and-license)

## ✨ Features

- **No root needed** — machines run as normal app processes on the phone's own kernel
- **Android 17, 13 and 10 with Google Play**, and **Android 17, 16 and 13 Lite** without Google
- **Camera and video** in Android 13, 16 and 17 machines
- **540×1200 screen size** for low-end phones, up to 1080×2400
- **GPU acceleration** on the phone's own Vulkan driver in every system, on Vulkan 1.1 or newer; where a driver fails, the machine restarts with software rendering by itself
- **Full-screen machines, VMOS-style** — no controls on top; tap with **three fingers** to minimize
- **Machine cards** keep the last screen with **Enter** and **Power off**
- **Several machines at once**, each in its own process with a Stop notification
- **Survives HyperOS** — kill detection with **Resume**, plus a guided Xiaomi setup
- **Lifts Android's 32-process limit by itself** through in-app Wireless debugging pairing, no PC
- **Low memory mode** — Android Go settings, smaller app heaps and fewer cached apps; automatic (on below 8 GB of RAM)
- **Presets** instead of sliders: Battery (pauses when minimized), Balanced, Performance, Max (12 GB+ phones);
  change a machine's preset and display any time from its screen
- **Boot logs saved automatically** to `/sdcard/Nestbox/logs` when a machine fails to start
- **Download or import** systems, and delete machines to free their storage
- **Root inside the machine** (the phone stays unrooted): apps ask first, and root stays hidden from the others
- **Transfer** — copy installed phone apps (split APKs too) or any APK into a machine, and a
  shared folder: phone `/sdcard/Nestbox` ↔ guest `/sdcard/Host`
- **Spoof** — region (time zone, language, carrier), device model, and location (Android 12+)
- **Device IDs** — each machine has its own made-up serial number, Android ID, MAC and IP address, never the phone's; change any of them, or all at once

## 🧩 Engine

Machines run on the **NestBox engine**: a complete Android, with no root and no PC, inside a normal app.
What we have built and tuned in it:

- **More than one Android version:** 17 and 13 with or without Google Play, 16 Lite, and 10 with Google Play
- **Boots on more phones:** fills in what older Vulkan drivers lack, falls back to software drawing by itself where a driver fails, and copes with phones that limit socket buffers
- **Faster machines:** a shorter path for the messages Android's own parts send each other, no freeze after boot, and downloads in several parts at once
- **Made for HyperOS:** guided Xiaomi setup, the 32-process limit lifted on the phone itself, and Resume after a kill
- **Machine tools:** root switch, app and file transfer, spoofing, presets and low memory mode

| | |
|---|---|
| Android versions | Android 17 + Google · Android 17 Lite · Android 16 Lite · Android 13 + Google · Android 13 Lite · Android 10 + Google · or your own `.vrom` file |
| Download | 1.4 GB (Android 17 + Google) · 1.1 GB (Android 17 Lite, 16 Lite) · 0.9 GB (Android 13 + Google) · 0.7 GB (Android 13 Lite) · 0.8 GB (Android 10) |
| Storage per machine | ~6 GB |
| Machines at once | several |

## 📱 Device compatibility

| Phone | Status |
|---|---|
| Redmi Note 14 Pro+ · Snapdragon 7s Gen 3 · Adreno 810 · HyperOS 3 (Android 16) | ✅ Android 17, 16, 13 and 10 boot and run, all on the GPU |
| Other Snapdragon (Adreno) phones | ❔ untested, expected to work |
| MediaTek / Exynos (Mali) phones | 🧪 GPU problems reported before 0.8.9 were fixed using a simulated Mali driver; not yet confirmed on a real phone. [Tell us how it goes](https://github.com/rifatrajbd/NestBox-An-Android-Emulator-Support-Lineage-OS/issues) |
| x86_64 emulators | 🧪 demo engine only (UI testing) |

**Minimum:** arm64 phone, Android 10, 6 GB RAM, 8 GB free storage.
**Recommended:** 12 GB RAM, Adreno GPU, Wi-Fi for the one-time setup.

> [!NOTE]
> Android 4.4 and other 32-bit systems cannot run: recent phones like the Snapdragon 7s Gen 3
> have no 32-bit CPU mode.

## ⬇️ Download and install

1. Download `NestBox-<version>.apk` from [Releases](https://github.com/rifatrajbd/NestBox-An-Android-Emulator-Support-Lineage-OS/releases).
2. Open it on the phone and allow installing from your browser or file manager.
   On HyperOS, accept the security scan prompt.
3. Open NestBox and follow the Xiaomi setup below.

From 0.8.7 on, NestBox is signed with its own release key. It installs over older versions and keeps your machines.

## 🛠 First-time setup

The **Xiaomi setup** screen opens on first launch. Tap **Fix** on each row:

| Row | What to do |
|---|---|
| Autostart | Turn it on in the screen that opens |
| Battery: No restrictions | Choose *No restrictions* |
| Lock in Recents | Open Recents, long-press the NestBox card, tap the lock |
| Floating windows | Allow *Display pop-up windows* |
| Background process limit | See below |

**Background process limit.** Android stops apps that run more than 32 processes, and a guest runs
60 or more. NestBox turns the limit off through Wireless debugging on the phone itself:

1. Connect to Wi-Fi and tap **Open Wireless debugging**.
2. Turn Wireless debugging on and tap **Pair device with pairing code**.
3. Type the 6-digit code into the **NestBox notification**.

> [!TIP]
> If HyperOS refuses the change, turn on **USB debugging (Security settings)** in Developer options
> and pair again.

Allow notifications and storage when asked; storage is only used for boot logs.

## 🚀 Using NestBox

- **New machine** → system → preset and resolution → features → **Create and start**.
- The first start downloads and unpacks the system. To skip the download, copy the system's files
  to the phone's **Download** or **Nestbox/roms** folder first; NestBox finds them by size and checksum.
  The first Android 13 boot takes several minutes while it compiles apps; later boots are much faster.
- **Inside a machine:** the phone's back gesture goes to the guest. **Tap with three fingers** (or
  press Home) to minimize.
- **Machine card:** last screen, live RAM and temperature, **Enter**, **Power off**, and below that
  system switches, performance and maintenance (including **Delete machine**).

**Transfer** (machine card › Transfer, machine running):
- **Apps:** **Copy** installs a phone app in the machine; **Install APK from storage** takes any APK.
- **Files:** put files in the phone's `/sdcard/Nestbox`; the guest sees them in `/sdcard/Host`.
  The folder is shared live.

**Root:** turn on **Root** on the machine card, then restart the machine. Apps get root with
`su`, inside the machine only, through NestBox's own `su`.

**Spoof** (machine card › Spoof › Apply to machine): region and location apply right away on a
running machine; the device model, the language and the serial number apply from its next start. Tap a row under
**Device IDs** to type your own value or get a random one. Location needs
Android 12 or later in the guest.

**Using less memory:** choose the **Balanced** preset and **720×1600**, and turn **Low memory mode**
on (Settings › Engine; automatic by default, on below 8 GB of RAM; applies from the machine's next start). The RAM shown is real memory use (PSS).

## ❓ FAQ and troubleshooting

<details>
<summary><b>A machine fails to start</b></summary>

NestBox saves a folder to `/sdcard/Nestbox/logs/<machine>-<time>/` (or
`Android/data/app.nbox/files/logs` without storage permission) with the guest's logcat, crash
reports, kernel log and engine logs. Open an issue and attach it, or ask on
[Telegram](https://t.me/nestboxos).
</details>

<details>
<summary><b>The machine was closed in the background</b></summary>

Finish every row of the Xiaomi setup, especially *Battery: No restrictions*, *Lock in Recents* and the
*Background process limit*. A killed machine shows **Stopped by system** with **Resume**.
</details>

<details>
<summary><b>It uses a lot of memory or feels slow</b></summary>

Use **720×1600** (the default) and keep **GPU acceleration** on. On a 12 GB phone choose **Performance**
or **Max** and leave **Low memory mode** off; on 6–8 GB use **Balanced** with it on. After the first
boot NestBox halves animation times, disables apps a machine has no use for (Settings › Apps can enable
them again) and compiles apps in the background for a few minutes, so the second start is faster.
On the phone, add NestBox to HyperOS **Game Turbo** (or turn on performance mode), lock it in
Recents, and keep the phone cool: it throttles when hot.
</details>

<details>
<summary><b>Banking apps or some games refuse to run</b></summary>

Apps that check Play Integrity or detect virtual environments will not run in any rootless VM.
</details>

**Known gaps:** no camera in Android 10; no 32-bit apps in Android 13 and 17, or on phones without a 32-bit mode.

## 🗺 Roadmap

- [x] Machines, wizard, Xiaomi setup, kill detection and notifications
- [x] Android 13 engine, GPU, boot logs
- [x] Full-screen VMOS-style view, low memory mode, delete machine
- [x] Root switch (su)
- [ ] Magisk and LSPosed
- [ ] Floating window and floating ball
- [x] APK and shared-folder transfer
- [ ] Clipboard sync
- [x] Region, device and location spoofing
- [ ] Location joystick
- [ ] Snapshots, `.nbx` export and import, repair and factory reset
- [ ] Health monitor and thermal throttling
- [x] Android 16 Lite
- [x] Android 17, with and without Google Play
- [x] Camera inside Android 13, 16 and 17
- [x] GPU acceleration in Android 10
- [ ] Android 16 with Google Play
- [ ] Android 11, 12, 14 and 15

## 💬 Community

- **Telegram:** [t.me/nestboxos](https://t.me/nestboxos) — news, help and feedback
- **Buy Me a Coffee:** [buymeacoffee.com/rhneon](https://buymeacoffee.com/rhneon) — support NestBox's development
- **Bugs:** [open an issue](https://github.com/rifatrajbd/NestBox-An-Android-Emulator-Support-Lineage-OS/issues) and attach the logs from `/sdcard/Nestbox/logs`
- **Made by** [rifatrajbd](https://github.com/rifatrajbd) · [rifathossan.com](https://rifathossan.com)

## 📸 Screenshots

NestBox 0.8.7 on a Redmi Note 14 Pro+.

| Android 16 | Android 10 + Google | Root app | Choose a system |
|:---:|:---:|:---:|:---:|
| <img src="docs/screenshots/android16.png" width="200" alt="Android 16" /> | <img src="docs/screenshots/android10.png" width="200" alt="Android 10 + Google" /> | <img src="docs/screenshots/root.png" width="200" alt="Root app" /> | <img src="docs/screenshots/new-machine.png" width="200" alt="Choose a system" /> |

| Performance and screen size | Starting | Xiaomi setup | Settings |
|:---:|:---:|:---:|:---:|
| <img src="docs/screenshots/screen-size.png" width="200" alt="Performance and screen size" /> | <img src="docs/screenshots/boot.png" width="200" alt="Starting" /> | <img src="docs/screenshots/setup.png" width="200" alt="Xiaomi setup" /> | <img src="docs/screenshots/settings.png" width="200" alt="Settings" /> |

## 🙏 Credits and license

NestBox is made by [rifatrajbd](https://github.com/rifatrajbd) and licensed under the
**[GNU GPL v3.0](LICENSE)**. This repository has the app's source and all changes to GPL code. NestBox's changes to
the MIT-licensed tawcroot for some Android versions, and a few separate add-on programs, are not included, so a
build from this source is meant for Android 13. NestBox uses these open-source projects:

- [Wayondroid](https://github.com/yoro1836/wayondroid) — the base the engine was developed from (GPL-3.0; its tawcroot runtime is MIT)
- [Waydroid](https://waydro.id) and [LineageOS](https://lineageos.org) — the Android 10, 13, 16 and 17 system images (16 by [WayDroid-ATV](https://github.com/WayDroid-ATV), shared here with the author's permission; 17 by [webOS-ports](https://github.com/webOS-ports/waydroid-images))
- [libadb-android](https://github.com/MuntashirAkon/libadb-android), [Conscrypt](https://github.com/google/conscrypt)
- Fonts: Roboto Flex and JetBrains Mono (SIL Open Font License)

> [!CAUTION]
> NestBox is a personal project, not affiliated with Xiaomi, VMOS, Waydroid, LineageOS or Google.
> Spoofing features may break the terms of some games and services; use them responsibly.
