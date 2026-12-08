# Virexon

[![Android 8.0+ ARM64](https://img.shields.io/badge/Android-8.0%2B%20ARM64-0078D4?style=flat-square&logo=android&logoColor=white)](#cài-đặt)
[![Release](https://img.shields.io/github/v/release/Kryvanta/Virexon?style=flat-square)](https://github.com/Kryvanta/Virexon/releases)
[![License](https://img.shields.io/badge/License-AGPL--3.0-8B5CF6?style=flat-square)](LICENSE)

**Chạy Windows app, game 3D và Windows 10/11 ARM64 VM trên Android.** Kết hợp container engine (Proton ARM64EC + Turnip + DXVK) và VM engine (QEMU AArch64 + EDK2 UEFI) trong một APK.

[English](README.md) - [Kryvanta](https://github.com/Kryvanta)

## Tổng quan

- Container engine chạy Windows app và game 3D bằng Proton ARM64EC/x86_64, FEXCore/Box64, Turnip và DXVK/VKD3D-Proton.
- VM engine `qemu-system-aarch64` + EDK2 UEFI cho Windows ARM64 VM với KVM/TCG, `qcow2` snapshot và WebDAV sharing.
- Hỗ trợ xuất màn hình ngoài, phone trackpad và Laptop Mode trên browser.

## Yêu cầu

- Thiết bị ARM 64-bit (`arm64-v8a`) chạy **Android 8.0+** (khuyến nghị GPU Adreno).
- Tự chuẩn bị Windows ARM64 `.iso` hoặc `.vhdx` cho chế độ VM.

## Cài đặt

Tải `Virexon-<version>.apk` tại [Releases](https://github.com/Kryvanta/Virexon/releases).

Build từ source (JDK 17, Android SDK 35, NDK `27.0.12077973`, CMake `3.22.1`):

```bash
git clone https://github.com/Kryvanta/Virexon.git && cd Virexon
./scripts/fetch-prebuilts.sh
./gradlew :app:assembleDebug --no-daemon
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

[AGPL-3.0](LICENSE) - Kryvanta
