<div align="center">

<h1>UniRoot Next</h1>

<p>
  <strong>One-tap KernelSU-Next &amp; KernelSU root for Samsung Galaxy &amp; Android GKI 2.0 devices</strong><br/>
  No PC • No unlocked bootloader • Samsung Knox stays <code>0x0</code>
</p>

<p>
  <a href="https://github.com/MahanYTT/UniRoot-Next/releases/latest"><img src="https://img.shields.io/github/v/release/MahanYTT/UniRoot-Next?style=for-the-badge&logo=github&label=Release&color=4f46e5" alt="Latest Release" /></a>
  <a href="https://github.com/MahanYTT/UniRoot-Next/releases/latest"><img src="https://img.shields.io/github/downloads/MahanYTT/UniRoot-Next/total?style=for-the-badge&logo=android&label=Downloads&color=16a34a" alt="Downloads" /></a>
  <a href="https://github.com/MahanYTT/UniRoot-Next/stargazers"><img src="https://img.shields.io/github/stars/MahanYTT/UniRoot-Next?style=for-the-badge&logo=github&label=Stars&color=d97706" alt="GitHub Stars" /></a>
  <a href="https://github.com/KernelSU-Next/KernelSU-Next"><img src="https://img.shields.io/badge/KernelSU--Next-v3.4.2%20(33355--5)-7c3aed?style=for-the-badge" alt="KernelSU-Next" /></a>
  <a href="#supported-kernels--devices"><img src="https://img.shields.io/badge/GKI%202.0-5.10%20%E2%80%93%206.18%20(Android%2012%E2%80%9317)-0284c7?style=for-the-badge" alt="Android GKI" /></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-MIT%20(Attribution)-14b8a6?style=for-the-badge" alt="License: MIT" /></a>
</p>

<p>
  <a href="https://github.com/MahanYTT/UniRoot-Next/releases/latest"><b>Download APK</b></a> ·
  <a href="#highlights"><b>Highlights</b></a> ·
  <a href="#supported-kernels--devices"><b>Compatibility</b></a> ·
  <a href="#quick-start"><b>Quick Start</b></a> ·
  <a href="#troubleshooting--faq"><b>FAQ</b></a> ·
  <a href="#build-from-source"><b>Build</b></a> ·
  <a href="#star-history"><b>Star History</b></a>
</p>

<sub>Maintained by <a href="https://github.com/MahanYTT"><b>MahanYTT</b></a> — continuation of <a href="https://github.com/kuuky29/UniRoot">UniRoot</a> by <b>kuuky</b></sub>

</div>

> [!WARNING]
> **Before you click that fork button,** consider making a PR instead.

> [!CAUTION]
> **Use at your own risk.** Kernel exploitation and late-load root modules carry inherent risks. Neither the maintainer nor contributors are responsible for bootloops, bricked devices, or data loss.

---

## Overview

**UniRoot Next** brings one-tap, in-memory root to **Samsung Galaxy** (One UI 6 – One UI 9) and **Android GKI 2.0** (`arm64-v8a`, `Linux 5.10`–`6.18`, Android 12–17) devices without unlocking the bootloader, flashing `boot.img` / `init_boot.img`, or tripping Samsung Knox (`0x0`).

It ships a dual-flavor **DirtyFrag (`CVE-2026-43284`)** native engine with **8 pre-patched Samsung KDP / RKP / DEFEX kernel modules** for both **KernelSU-Next (`v3.4.2`)** and **KernelSU Classic (`v3.3.0`)**, alongside legacy `CVE-2026-43499` device profiles for older/specific targets.

---

## Highlights

<table>
  <tr>
    <td width="50%" valign="top">
      <h3>⚡ Zero-Setup DirtyFrag Engine</h3>
      Roots directly from the app via <code>CVE-2026-43284</code> using public <code>IpSecManager</code> APIs — no PC, no ADB, and no Shizuku required.
    </td>
    <td width="50%" valign="top">
      <h3>🧩 Dual KernelSU Flavors</h3>
      Switch seamlessly between <b>KernelSU-Next</b> (default, <code>v3.4.2</code>) and <b>KernelSU Classic</b> (<code>v3.3.0</code>) in-session with isolated JNI classloaders and 8 bundled Samsung KDP+DEFEX GKI modules.
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h3>🔄 Hardened Start on Boot &amp; Safe Soft Reboot</h3>
      Re-roots automatically after first unlock via foreground <code>shortService</code> (with <code>JobScheduler</code> fallback on Android 15+), guarded by kernel <code>boot_id</code>. KernelSU-Next runs post-root page-cache/<code>atrace</code> cleanup and clean <code>zygote</code> restart so Zygisk &amp; LSPosed initialize reliably.
    </td>
    <td width="50%" valign="top">
      <h3>📦 In-App App &amp; Smart <code>ksud</code> Updaters</h3>
      Checks GitHub Releases automatically with SHA-256 and APK signature verification. The <code>ksud</code> updater fetches newer upstream KernelSU-Next / Classic releases and patches the 8 bundled Samsung modules in-place on-device.
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h3>📊 Live Device Telemetry &amp; Diagnostics</h3>
      Auto-detects marketing model, SoC, One UI version, GKI KMI, Knox bit, bootloader state, SELinux mode, installed managers, and method compatibility — with one-tap diagnostics copy and shareable run logs.
    </td>
    <td width="50%" valign="top">
      <h3>🛠️ Legacy Profiles &amp; Power Tools</h3>
      Includes bundled <code>CVE-2026-43499</code> profiles (Local &amp; Shizuku modes), custom profile &amp; <code>.ko</code> patching support, and the <b>Root My Galaxy</b> GitHub target feed.
    </td>
  </tr>
</table>

---

## Supported Kernels & Devices

### New Method — DirtyFrag (`CVE-2026-43284`, Recommended)

Requires an `arm64-v8a` device on firmware **prior to the `CVE-2026-43284` security patch**.

| GKI KMI | Kernel | Example Devices | Status |
| :--- | :--- | :--- | :---: |
| **`android12-5.10`** | `5.10.x` | Galaxy S22 series, Z Fold 4 / Flip 4 | ✅ Supported |
| **`android13-5.10`** | `5.10.x` | Generic GKI 5.10 (Android 13+) | ✅ Supported |
| **`android13-5.15`** | `5.15.x` | Generic GKI 5.15, Galaxy S23 series (`5.15.197` auto-routed) | 🧪 Experimental (S23) / ✅ GKI |
| **`android14-5.15`** | `5.15.x` | Generic GKI 5.15 (Android 14+) | ✅ Supported |
| **`android14-6.1`** | `6.1.x` | Galaxy S24 series, Z Fold 6 / Flip 6 | ⚠️ Firmware Dependent |
| **`android15-6.6`** | `6.6.x` | Galaxy S25 series, Z Fold 7 / Flip 7 | ✅ Supported |
| **`android16-6.12`** | `6.12.x` | Galaxy S26 series, Z Fold 8 / Flip 8 | ✅ Supported |
| **`android17-6.18`** | `6.18.x` | Android 17 GKI 6.18 devices | ✅ Supported |

> [!NOTE]
> - **Galaxy S24 / `android14-6.1`:** Many `6.1` builds already include mitigations or patches for `CVE-2026-43284`; compatibility depends on your exact firmware build.
> - **Galaxy S23 (`5.15.197-android13`):** Automatically detected and routed to the proven S23 `ksud` path when using KernelSU-Next.

### Old Method — Bundled Profiles (`CVE-2026-43499`)

| Device / Target | Mode | Flavors |
| :--- | :--- | :--- |
| **Galaxy S25 series** (`S93XX`, `6.6.127 ZZHL`, `6.6.127 ZZI4`) | Local | KernelSU Classic & Next |
| **Galaxy S26 Ultra** (`6.12.69 ZZHK`) | Shizuku (`UID 2000`) | KernelSU Classic & Next |
| **Galaxy Z Fold 8** (`F976X 6.12.58`) | Shizuku (`UID 2000`) | KernelSU Classic & Next |
| **Oppo Find X9** | Local / Shizuku | KernelSU Classic |

### Experimental Backends — Beta (Untested)

> [!WARNING]
> **Wacom HID (`CVE-2026-99491`)** and **POSIX CPU Timer (`CVE-2026-98260`)** are **beta / experimental** backends and have not been tested on real devices yet. They require Shizuku (shell UID 2000) and are manual-only (never used for auto-root on boot). A failed attempt may require a reboot. If anything fails or misbehaves, please [open a GitHub Issue](https://github.com/MahanYTT/UniRoot-Next/issues) with your device model, `uname -r` kernel release, manager version, and the in-app run log.

---

## Quick Start

1. **Install UniRoot Next** — Grab the latest APK from [GitHub Releases](https://github.com/MahanYTT/UniRoot-Next/releases/latest).
2. **Install a KernelSU Manager** — Install **[KernelSU-Next Manager](https://github.com/KernelSU-Next/KernelSU-Next/releases)** (`v3.4.2` recommended) or **[KernelSU Manager](https://github.com/tiann/KernelSU/releases)**.
3. **Check Developer Options** — Ensure **Developer Options → Logger buffer sizes** is **not** set to `Off` (DirtyFrag needs an active log buffer).
4. **Tap `Root now`** — Open **UniRoot Next** (**New exploit** and **KernelSU Next** are selected by default), optionally toggle **Start on boot** and **Auto soft reboot**, and tap **Root now**.
5. **Grant Superuser** — Allow **UniRoot Next** inside KernelSU-Next Manager so post-root cleanup, safe `zygote` soft reboot, and live root status confirmation work automatically.

---

## Troubleshooting & FAQ

<details>
<summary><b>Does this trip Samsung Knox or require an unlocked bootloader?</b></summary>

No. The kernel module is loaded in RAM at runtime without modifying `boot.img`, `init_boot.img`, or system partitions — your bootloader stays locked and Knox remains `0x0`.
</details>

<details>
<summary><b>Does root survive a full reboot?</b></summary>

Because the exploit loads root into memory only, a cold reboot returns the phone to a clean unrooted state. Enable **Start on boot** on the Home tab to automatically re-root after unlocking on every boot.
</details>

<details>
<summary><b>Why does it say "Log buffer is Off"?</b></summary>

DirtyFrag relies on the Android log buffer to patch the target page cache. Open **Settings → Developer options → Logger buffer sizes**, pick any non-Off size (e.g. `256K` or `1M`), and retry.
</details>

<details>
<summary><b>KernelSU-Next Manager says "Kernel update required"</b></summary>

Make sure the **`3.4.2 · kdp-samsung`** `ksud` profile is selected on Home (or use the in-app `ksud` updater if you're on a newer Manager). If an older module is already loaded in memory, reboot once and tap **Root now** again.
</details>

<details>
<summary><b>Auto soft reboot didn't run on KernelSU-Next</b></summary>

KernelSU-Next performs post-root cleanup (restoring `/system/bin/logcat` page cache and unmounting stacked `/system/bin/atrace` bind mounts) and restarts `zygote` via `su`. Make sure **UniRoot Next** is granted superuser permission in **KernelSU-Next Manager → Superuser**.
</details>

<details>
<summary><b>Patch failed (<code>rc=3</code>)</b></summary>

`rc=3` means the target binary could not be patched — your current firmware/kernel likely contains the `CVE-2026-43284` security fix or mitigation. Share your run log from the **Logs** tab when reporting device issues.
</details>

---

## Build from Source

Requires **JDK 17** and Android SDK (API 37).

```bash
git clone https://github.com/MahanYTT/UniRoot-Next.git
cd UniRoot-Next
./gradlew assembleRelease
```

The signed APK is output to `app/build/outputs/apk/release/app-release.apk`.

For technical details on Samsung KDP/RKP/DEFEX patching for `ksud`, see [KSU_PATCH.md](KSU_PATCH.md).

---

## Star History

<div align="center">

<a href="https://www.star-history.com/?repos=MahanYTT%2FUniRoot-Next&type=date&legend=top-left">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/image?repos=MahanYTT/UniRoot-Next&type=date&theme=dark&legend=top-left" />
    <source media="(prefers-color-scheme: light)" srcset="https://api.star-history.com/image?repos=MahanYTT/UniRoot-Next&type=date&legend=top-left" />
    <img alt="Star History Chart" src="https://api.star-history.com/image?repos=MahanYTT/UniRoot-Next&type=date&legend=top-left" />
  </picture>
</a>

</div>

---

## License & Attribution

Licensed under the **[MIT License](LICENSE)** (`Copyright (c) 2026 MahanYTT`).
You are free to use, modify, fork, and redistribute this project, provided that visible credit and the original copyright notice attributing **[MahanYTT](https://github.com/MahanYTT)** ([MahanYTT/UniRoot-Next](https://github.com/MahanYTT/UniRoot-Next)) are preserved in all copies or substantial portions of the software.

Third-party exploit backends bundled in UniRoot Next:
- **1Root-S26** Wacom HID payload (`CVE-2026-99491`) — MIT License, Copyright (c) 2026 woshigenm.
- **Chillet's Laboratory** POSIX CPU timer payload and kernel profiles (`CVE-2026-98260`) — MIT License, Copyright (c) 2026 kpgc10kai.
- **diabl0w/KernelSU** Samsung `ksud` helper — see upstream license (KernelSU components are GPL-3.0).

Full notice texts are included at `app/src/main/assets/wacom/NOTICE.txt` and `app/src/main/assets/timer/NOTICE.txt`. RebirthRoot-derived assets are not bundled in this release.

---

## Credits & Acknowledgments

- **[MahanYTT](https://github.com/MahanYTT)** — UniRoot Next maintainer
- **[henryliu443](https://github.com/henryliu443)** — `libexpnext.so` fixes, safe KernelSU-Next soft reboot, and Android 15+ boot auto-root hardening
- **[kuuky](https://github.com/kuuky29/UniRoot)** — Original UniRoot
- **[diabl0w](https://github.com/diabl0w/DFRoot)** — DirtyFrag engine
- **[woshigenm](https://github.com/woshigenm)** — 1Root-S26 Wacom HID engine (`CVE-2026-99491`, MIT License)
- **[kpgc10kai](https://github.com/kpgc10kai)** — Chillet's Laboratory POSIX CPU timer engine (`CVE-2026-98260`, MIT License)
- **[diabl0w](https://github.com/diabl0w/KernelSU)** — Samsung-chain KernelSU `ksud`
- **[snothin](https://github.com/snothin/GhostSam)** — Samsung KDP/DEFEX modules & `ksud` patching
- **[polygraphene](https://github.com/polygraphene)** — DFRoot / DFReroot research
- **[KernelSU-Next](https://github.com/KernelSU-Next/KernelSU-Next)** & **[KernelSU](https://github.com/tiann/KernelSU)**
- **[YuKongA](https://github.com/YuKongA/miuix)** — Miuix Compose UI library
