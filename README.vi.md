# Virexon

[![Android 8.0+ ARM64](https://img.shields.io/badge/Android-8.0%2B%20ARM64-0078D4?style=flat-square&logo=android&logoColor=white)](#cài-đặt)
[![Release](https://img.shields.io/github/v/release/Kryvanta/Virexon?style=flat-square)](https://github.com/Kryvanta/Virexon/releases)
[![License](https://img.shields.io/badge/License-AGPL--3.0-8B5CF6?style=flat-square)](LICENSE)

**Chạy ứng dụng, game 3D và máy ảo Windows 10/11 ARM64 trên điện thoại Android.** Virexon kết hợp động cơ Container Proton ARM64EC + Turnip + DXVK (kế thừa từ `coffincolors/winlator`) cùng động cơ máy ảo QEMU AArch64 + EDK2 UEFI thích ứng Root/Non-Root trong một APK duy nhất.

[English](README.md) - Phát triển bởi [Kryvanta](https://github.com/Kryvanta) - Xem thêm: [iDesk](https://github.com/Kryvanta/iDesk), [Olyvexis](https://github.com/Kryvanta/Olyvexis), [Mirrovex](https://github.com/Kryvanta/Mirrovex), [Trilith](https://github.com/Kryvanta/Trilith), [Lunixis](https://github.com/Kryvanta/Lunixis)

## Tính năng

- **Hai động cơ trong một APK**:
  - **Động cơ 1 (Container)**: Proton 9.0 ARM64EC/x86_64, FEXCore / Box64, Mesa Turnip (`turnip25.1.0`) + Adrenotools + DXVK (`2.3.1-arm64ec-gplasync`) / VKD3D-Proton, bảng điều khiển Container (nhiệt độ/RAM trực tiếp, chuyển nhanh Profile hiệu năng, dọn Shader Cache kèm dung lượng, nhập container), HUD hiển thị FPS / 1% Low / frametime + nhiệt độ và buộc dừng Wine khi treo.
  - **Động cơ 2 (Máy ảo Windows ARM)**: `qemu-system-aarch64` (`11.1.4`), firmware EDK2 AArch64 UEFI, Trung tâm điều khiển VM có cấu trúc & QMP (tắt mềm ACPI, tạm dừng/tiếp tục, đổi/tháo ISO nóng trên `usbcd0`/`usbcd1`, reset), hiển thị `ramfb` + tùy chọn `virtio-gpu-pci`, âm thanh Intel HDA (`hda-duplex`) qua AAudio/PulseAudio có bật/tắt tiếng và `pa.log`, tải `virtio-win.iso` trong app (có resume), kiểm tra tiền kiểm ISO/RAM/dung lượng, thẻ VM hiện dung lượng đĩa thực tế và phần cứng đang bật, ổ NVMe `qcow2` 64 GB (mở rộng, nén gọn, nhân bản VM), mạng e1000, WebDAV Class 2 atomic (`http://10.0.2.2:18080/`), client RFB/VNC đồng bộ clipboard 2 chiều, Laptop Mode bảo mật PIN 6 số (`http://<ip>:8766/` kèm điều khiển nguồn QMP) và snapshot `.qcow2`.
- **Tăng tốc Hybrid Root / Non-Root**: tự động thăm dò `/dev/kvm` và quyền Root KernelSU/Magisk để chọn `KVM Native`, `KVM (Root)`, `TCG Multi-Thread (Root Boost)` hoặc `TCG Multi-Thread (Non-Root)`.
- **Đặc quyền 3 tầng (Root / Shizuku / Non-Root)**: tắt Phantom Process Killer 1 chạm, cấp quyền Shizuku ngay trong giao diện máy ảo và tự tối ưu `vm.max_map_count` khi có Root.
- **Màn hình ngoài, chuột/phím & chẩn đoán**: xuất `Presentation` chuẩn sRGB, Touchpad (chạm 2 ngón chuột phải và cuộn trang) / chạm trực tiếp / chuột USB-Bluetooth vật lý, cảnh báo quá nhiệt 48 C, báo cáo chẩn đoán 1 chạm và bộ phím tắt Windows (`Ctrl+Alt+Del`, `Shift+F10`, `Alt+Tab`, `Alt+F4`, `Ctrl+Shift+Esc`).

## Yêu cầu trước khi cài đặt

- **Phần cứng**: thiết bị ARM 64-bit (`arm64-v8a`) chạy Android 8.0 trở lên (khuyến nghị GPU Adreno cho Turnip + DXVK).
- **File ISO/VHDX Windows**: ứng dụng không kèm bộ cài Windows bản quyền; người dùng tự cung cấp file `.iso` hoặc `.vhdx` Windows 10/11 ARM64 hợp lệ cho Động cơ 2.

## Cài đặt

Tải `Virexon-<phiên bản>.apk` tại [Releases](https://github.com/Kryvanta/Virexon/releases) và cài trên thiết bị ARM 64-bit chạy Android 8.0+.

Build từ mã nguồn (JDK 17, Android SDK 35, NDK `27.0.12077973`, CMake `3.22.1`):

```bash
git clone https://github.com/Kryvanta/Virexon.git && cd Virexon
./scripts/fetch-prebuilts.sh
./gradlew :app:assembleDebug --no-daemon
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Phát triển

| Thư mục | Vai trò |
| --- | --- |
| `app/src/main/java/dev/kryvanta/virexon/` | Quản lý máy ảo, chạy QEMU, client RFB/VNC, lớp đặc quyền và dọn shader cache |
| `app/src/main/java/com/winlator/cmod/` | Giao diện Pure-Dark Monolith, runtime Container, Activity hiển thị VM và Foreground Service |
| `app/src/main/cpp/` | Thư viện JNI native (`libwinlator.so`, XR stub) |
| `scripts/` | Script tải prebuilt (`fetch-prebuilts.sh`, `fetch-qemu-prebuilts.sh`) và manifest provenance |

```bash
./gradlew :app:assembleDebug --no-daemon
```

- Đẩy tag `v*` (ví dụ `v0.1.0`) để GitHub Actions tự tải prebuilt, build và phát hành APK đã ký.

[AGPL-3.0](LICENSE) - Kryvanta
