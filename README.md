# Virexon

[![Android 8.0+ ARM64](https://img.shields.io/badge/Android-8.0%2B%20ARM64-0078D4?style=flat-square&logo=android&logoColor=white)](#install)
[![Release](https://img.shields.io/github/v/release/Kryvanta/Virexon?style=flat-square)](https://github.com/Kryvanta/Virexon/releases)
[![License](https://img.shields.io/badge/License-AGPL--3.0-8B5CF6?style=flat-square)](LICENSE)

**Run Windows apps, 3D games, and Windows 10/11 ARM64 VMs on Android.** Combines a Proton ARM64EC + Turnip + DXVK container engine with a QEMU AArch64 + EDK2 UEFI VM engine in one APK.

[Tiếng Việt](README.vi.md) - [Kryvanta](https://github.com/Kryvanta)

## Highlights

- Container engine for Windows apps and 3D games using Proton ARM64EC/x86_64, FEXCore/Box64, Turnip, and DXVK/VKD3D-Proton.
- QEMU AArch64 + EDK2 UEFI engine for Windows ARM64 VMs with KVM/TCG acceleration, `qcow2` snapshots, and WebDAV sharing.
- External display output, phone trackpad mode, and browser-based Laptop Mode.

## Requirements

- 64-bit ARM (`arm64-v8a`) device with **Android 8.0+** (Adreno GPU recommended).
- Supply your own Windows ARM64 `.iso` or `.vhdx` image for VMs.

## Install

Download `Virexon-<version>.apk` from [Releases](https://github.com/Kryvanta/Virexon/releases).

Build from source (JDK 17, Android SDK 35, NDK `27.0.12077973`, CMake `3.22.1`):

```bash
git clone https://github.com/Kryvanta/Virexon.git && cd Virexon
./scripts/fetch-prebuilts.sh
./gradlew :app:assembleDebug --no-daemon
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

[AGPL-3.0](LICENSE) - Kryvanta
