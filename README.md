# Virexon

[![Android 8.0+ ARM64](https://img.shields.io/badge/Android-8.0%2B%20ARM64-0078D4?style=flat-square&logo=android&logoColor=white)](#install)
[![Release](https://img.shields.io/github/v/release/Kryvanta/Virexon?style=flat-square)](https://github.com/Kryvanta/Virexon/releases)
[![License](https://img.shields.io/badge/License-AGPL--3.0-8B5CF6?style=flat-square)](LICENSE)

**Run Windows apps, 3D games, and Windows 10/11 ARM64 VMs on an Android phone.** Virexon combines a high-speed Proton ARM64EC + Turnip + DXVK container engine (derived from `coffincolors/winlator`) with a hybrid Root/Non-Root QEMU AArch64 + EDK2 UEFI VM engine in one APK.

[Tiếng Việt](README.vi.md) - Developed by [Kryvanta](https://github.com/Kryvanta) - See also: [iDesk](https://github.com/Kryvanta/iDesk), [Olyvexis](https://github.com/Kryvanta/Olyvexis), [Mirrovex](https://github.com/Kryvanta/Mirrovex), [Trilith](https://github.com/Kryvanta/Trilith), [Lunixis](https://github.com/Kryvanta/Lunixis)

## Features

- **Dual engines in one APK**:
  - **Engine 1 (Container)**: Proton 9.0 ARM64EC/x86_64, FEXCore / Box64, Mesa Turnip (`turnip25.1.0`) + Adrenotools + DXVK (`2.3.1-arm64ec-gplasync`) / VKD3D-Proton, shader cache cleaner, per-container controls, and force-stop recovery.
  - **Engine 2 (Windows ARM VM)**: `qemu-system-aarch64` (`11.1.4`), EDK2 AArch64 UEFI firmware, `ramfb` display, NVMe storage, e1000 networking, pure-Java RFB/VNC client (`Raw`, `CopyRect`, `DesktopSize`), and `.qcow2` snapshots.
- **Hybrid Root / Non-Root acceleration**: automatically probes `/dev/kvm` and KernelSU/Magisk Root to select `KVM Native`, `KVM (Root)`, `TCG Multi-Thread (Root Boost)`, or `TCG Multi-Thread (Non-Root)`.
- **3-tier privilege layer (Root / Shizuku / Non-Root)**: 1-tap Phantom Process Killer disabling, Shizuku permission requests inside the VM tab, and safe Root `vm.max_map_count` tuning.
- **External display & input**: sRGB external monitor `Presentation`, phone touchpad / direct-touch toggle, and Windows shortcut keys (`Ctrl+Alt+Del`, `Shift+F10`, `Alt+Tab`, `Alt+F4`, `Ctrl+Shift+Esc`).

## Before you install

- **Hardware**: 64-bit ARM (`arm64-v8a`) device running Android 8.0+ (Adreno GPU recommended for Turnip + DXVK).
- **Windows ISO/VHDX**: Windows OS images are not bundled. Supply your own valid Windows 10/11 ARM64 `.iso` or `.vhdx` file for Engine 2.

## Install

Download `Virexon-<version>.apk` from [Releases](https://github.com/Kryvanta/Virexon/releases) and install it on a 64-bit ARM phone running Android 8.0+.

To build from source (JDK 17, Android SDK 35, NDK `27.0.12077973`, CMake `3.22.1`):

```bash
git clone https://github.com/Kryvanta/Virexon.git && cd Virexon
./scripts/fetch-prebuilts.sh
./gradlew :app:testDebugUnitTest :app:assembleDebug --no-daemon
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Development

| Path | Role |
| --- | --- |
| `app/src/main/java/dev/kryvanta/virexon/` | Hybrid VM manager, QEMU runner, RFB/VNC client, privilege layer, and shader cache manager |
| `app/src/main/java/com/winlator/cmod/` | Pure-Dark Monolith UI, container runtime, VM display activity, and session service |
| `app/src/main/cpp/` | Native JNI runtime (`libwinlator.so`, patchelf wrapper, XR stub) |
| `scripts/` | Prebuilt fetchers (`fetch-prebuilts.sh`, `fetch-qemu-prebuilts.sh`) and provenance manifest |

```bash
./gradlew :app:testDebugUnitTest :app:assembleDebug --no-daemon
```

- Push a `v*` tag (for example `v0.1.0`) to fetch prebuilts, build, and publish a signed release APK via GitHub Actions.

[AGPL-3.0](LICENSE) - Kryvanta
