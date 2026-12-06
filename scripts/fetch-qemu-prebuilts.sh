#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
CACHE_DIR="$ROOT_DIR/prebuilt-cache/termux-qemu"
WORK_DIR="$(mktemp -d "${TMPDIR:-/tmp}/virexon-qemu-XXXXXX")"
trap 'rm -rf "$WORK_DIR"' EXIT

ASSETS_DIR="$ROOT_DIR/app/src/main/assets"
OUT_TXZ="$ASSETS_DIR/qemu-aarch64-runtime.txz"
MANIFEST_FILE="$ROOT_DIR/scripts/PREBUILTS_MANIFEST.txt"
TERMUX_REPO="https://packages.termux.dev/apt/termux-main"
PACKAGES_URL="$TERMUX_REPO/dists/stable/main/binary-aarch64/Packages"

mkdir -p "$CACHE_DIR/debs" "$ASSETS_DIR"

echo "[1/4] Downloading Termux aarch64 package index..."
PACKAGES_FILE="$CACHE_DIR/Packages"
curl -fL --retry 3 --retry-delay 2 "$PACKAGES_URL" -o "$PACKAGES_FILE.tmp"
mv "$PACKAGES_FILE.tmp" "$PACKAGES_FILE"

echo "[2/4] Resolving QEMU AArch64 dependency closure and verifying SHA-256..."
STAGE_ROOT="$WORK_DIR/stage"
PRUNED_ROOT="$WORK_DIR/pruned"
mkdir -p "$STAGE_ROOT" "$PRUNED_ROOT"

python3 - "$PACKAGES_FILE" "$CACHE_DIR/debs" "$TERMUX_REPO" "$STAGE_ROOT" <<'PY'
import hashlib
import os
import shutil
import subprocess
import sys
import urllib.request

packages_file, debs_dir, repo_base, stage_root = sys.argv[1:5]

pkgs = {}
cur = {}
with open(packages_file, "r", encoding="utf-8") as f:
    for line in f:
        line = line.rstrip("\n")
        if not line:
            if "Package" in cur:
                pkgs[cur["Package"]] = cur
            cur = {}
        elif ": " in line and not line.startswith(" "):
            k, v = line.split(": ", 1)
            cur[k] = v
if "Package" in cur:
    pkgs[cur["Package"]] = cur

roots = ["qemu-system-aarch64-headless", "qemu-utils", "qemu-common"]
seen = set()
queue = list(roots)
while queue:
    p = queue.pop(0)
    if p in seen or p not in pkgs:
        continue
    seen.add(p)
    for dep in pkgs[p].get("Depends", "").split(","):
        name = dep.strip().split("|")[0].strip().split(" ")[0].strip()
        if name and name not in seen:
            queue.append(name)

def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as fh:
        while True:
            b = fh.read(65536)
            if not b:
                break
            h.update(b)
    return h.hexdigest()

def extract_deb(deb_path, out_dir):
    with open(deb_path, "rb") as f:
        magic = f.read(8)
        if magic != b"!<arch>\n":
            raise RuntimeError(f"Invalid ar archive: {deb_path}")
        while True:
            hdr = f.read(60)
            if not hdr or len(hdr) < 60:
                break
            name = hdr[:16].decode("ascii", errors="replace").strip().rstrip("/")
            size = int(hdr[48:58].decode("ascii").strip())
            data = f.read(size)
            if size % 2 == 1:
                f.read(1)
            if name.startswith("data.tar"):
                data_path = os.path.join(out_dir, name)
                with open(data_path, "wb") as df:
                    df.write(data)
                if name.endswith(".xz"):
                    subprocess.run(["tar", "-xJf", data_path, "-C", stage_root], check=True)
                elif name.endswith(".zst"):
                    tar_path = data_path[:-4]
                    subprocess.run(["zstd", "-d", "-q", "-f", data_path, "-o", tar_path], check=True)
                    subprocess.run(["tar", "-xf", tar_path, "-C", stage_root], check=True)
                    os.remove(tar_path)
                elif name.endswith(".gz"):
                    subprocess.run(["tar", "-xzf", data_path, "-C", stage_root], check=True)
                else:
                    subprocess.run(["tar", "-xf", data_path, "-C", stage_root], check=True)
                os.remove(data_path)
                return
    raise RuntimeError(f"data.tar not found in {deb_path}")

tmp_extract = os.path.join(os.path.dirname(stage_root), "ar_tmp")
os.makedirs(tmp_extract, exist_ok=True)

for idx, pkg_name in enumerate(sorted(seen), 1):
    meta = pkgs[pkg_name]
    rel = meta["Filename"]
    expected_sha = meta["SHA256"].strip().lower()
    deb_name = os.path.basename(rel)
    deb_path = os.path.join(debs_dir, deb_name)
    if os.path.isfile(deb_path) and sha256_file(deb_path) != expected_sha:
        os.remove(deb_path)
    if not os.path.isfile(deb_path):
        url = f"{repo_base}/{rel}"
        print(f"  [{idx}/{len(seen)}] Downloading {pkg_name} ({meta.get('Version','')})...")
        part = deb_path + ".part"
        urllib.request.urlretrieve(url, part)
        actual_sha = sha256_file(part)
        if actual_sha != expected_sha:
            raise RuntimeError(f"SHA256 mismatch for {deb_name}: {actual_sha} != {expected_sha}")
        os.replace(part, deb_path)
    extract_deb(deb_path, tmp_extract)

print(f"Verified and extracted {len(seen)} packages into stage root.")
PY

USR_STAGE="$STAGE_ROOT/data/data/com.termux/files/usr"
if [ ! -f "$USR_STAGE/bin/qemu-system-aarch64" ] || [ ! -f "$USR_STAGE/bin/qemu-img" ]; then
    echo "ERROR: qemu-system-aarch64 or qemu-img missing after extraction" >&2
    exit 1
fi

echo "[3/4] Pruning binaries, DT_NEEDED shared libs, and EDK2 AArch64 firmware..."
python3 - "$USR_STAGE" "$PRUNED_ROOT" <<'PY'
import os
import shutil
import struct
import sys

usr_stage, pruned_root = sys.argv[1:3]
bin_src = os.path.join(usr_stage, "bin")
lib_src = os.path.join(usr_stage, "lib")
share_qemu_src = os.path.join(usr_stage, "share", "qemu")

def read_elf64_dt_needed(path):
    needed = []
    with open(path, "rb") as f:
        data = f.read()
    if len(data) < 64 or data[:4] != b"\x7fELF" or data[4] != 2 or data[5] != 1:
        return needed
    e_phoff = struct.unpack_from("<Q", data, 32)[0]
    e_phentsize = struct.unpack_from("<H", data, 54)[0]
    e_phnum = struct.unpack_from("<H", data, 56)[0]
    e_shoff = struct.unpack_from("<Q", data, 40)[0]
    e_shentsize = struct.unpack_from("<H", data, 58)[0]
    e_shnum = struct.unpack_from("<H", data, 60)[0]

    # Map vaddr -> file offset via PT_LOAD
    loads = []
    dyn_off = None
    dyn_sz = 0
    for i in range(e_phnum):
        off = e_phoff + i * e_phentsize
        p_type, p_flags, p_offset, p_vaddr, p_paddr, p_filesz, p_memsz, p_align = struct.unpack_from("<IIQQQQQQ", data, off)
        if p_type == 1:  # PT_LOAD
            loads.append((p_vaddr, p_filesz, p_offset))
        elif p_type == 2:  # PT_DYNAMIC
            dyn_off = p_offset
            dyn_sz = p_filesz
    if dyn_off is None:
        return needed

    def vaddr_to_off(va):
        for vaddr, filesz, foff in loads:
            if vaddr <= va < vaddr + filesz:
                return foff + (va - vaddr)
        # fallback to section headers
        for j in range(e_shnum):
            soff = e_shoff + j * e_shentsize
            sh_addr, sh_offset, sh_size = struct.unpack_from("<QQQ", data, soff + 16)
            if sh_addr <= va < sh_addr + sh_size:
                return sh_offset + (va - sh_addr)
        return None

    strtab_va = None
    strsz = 0
    needed_offsets = []
    for pos in range(dyn_off, dyn_off + dyn_sz, 16):
        d_tag, d_val = struct.unpack_from("<qQ", data, pos)
        if d_tag == 0:
            break
        elif d_tag == 1:  # DT_NEEDED
            needed_offsets.append(d_val)
        elif d_tag == 5:  # DT_STRTAB
            strtab_va = d_val
        elif d_tag == 10:  # DT_STRSZ
            strsz = d_val

    if strtab_va is None:
        return needed
    strtab_off = vaddr_to_off(strtab_va)
    if strtab_off is None:
        return needed
    strtab = data[strtab_off : strtab_off + (strsz or 65536)]
    for noff in needed_offsets:
        end = strtab.find(b"\x00", noff)
        if end > noff:
            needed.append(strtab[noff:end].decode("utf-8", errors="replace"))
    return needed

# Copy main executables
os.makedirs(os.path.join(pruned_root, "bin"), exist_ok=True)
os.makedirs(os.path.join(pruned_root, "lib"), exist_ok=True)
os.makedirs(os.path.join(pruned_root, "share", "qemu"), exist_ok=True)

bins = ["qemu-system-aarch64", "qemu-img"]
needed_queue = []
for b in bins:
    src = os.path.join(bin_src, b)
    dst = os.path.join(pruned_root, "bin", b)
    shutil.copy2(src, dst)
    os.chmod(dst, 0o755)
    needed_queue.extend(read_elf64_dt_needed(src))

lib_search_dirs = [lib_src]
for entry in sorted(os.listdir(lib_src)):
    sub = os.path.join(lib_src, entry)
    if os.path.isdir(sub) and entry not in ("python3.14", "pkgconfig", "cmake"):
        lib_search_dirs.append(sub)

def find_lib_entry(name):
    for d in lib_search_dirs:
        cand = os.path.join(d, name)
        if os.path.lexists(cand):
            return cand
    return None

copied_libs = set()
while needed_queue:
    lib_name = needed_queue.pop(0)
    if lib_name in copied_libs:
        continue
    src_entry = find_lib_entry(lib_name)
    if src_entry is None:
        # System NDK/Android library (libc.so, libm.so, libdl.so, liblog.so, libz.so, etc.)
        continue
    copied_libs.add(lib_name)
    dst_entry = os.path.join(pruned_root, "lib", lib_name)
    if os.path.islink(src_entry):
        link_target = os.readlink(src_entry)
        target_name = os.path.basename(link_target)
        if target_name == lib_name:
            real_path = os.path.realpath(src_entry)
            shutil.copy2(real_path, dst_entry)
            os.chmod(dst_entry, 0o755)
            needed_queue.extend(read_elf64_dt_needed(real_path))
        else:
            os.symlink(target_name, dst_entry)
            if target_name not in copied_libs:
                needed_queue.append(target_name)
    else:
        shutil.copy2(src_entry, dst_entry)
        os.chmod(dst_entry, 0o755)
        needed_queue.extend(read_elf64_dt_needed(src_entry))

# Copy EDK2 AArch64 firmware and QEMU keymaps
copied_fw = []
for fn in sorted(os.listdir(share_qemu_src)):
    src_f = os.path.join(share_qemu_src, fn)
    if fn in ("edk2-aarch64-code.fd", "edk2-arm-vars.fd", "efi-virtio.rom", "efi-e1000.rom", "QEMU_EFI.fd"):
        shutil.copy2(src_f, os.path.join(pruned_root, "share", "qemu", fn))
        copied_fw.append(f"{fn} ({os.path.getsize(src_f)} bytes)")
    elif fn == "keymaps" and os.path.isdir(src_f):
        shutil.copytree(src_f, os.path.join(pruned_root, "share", "qemu", "keymaps"))

print(f"Kept {len(bins)} binaries, {len(copied_libs)} Termux shared libs, firmware: {copied_fw}")
PY

echo "[4/4] Packing $OUT_TXZ and updating manifest..."
rm -f "$OUT_TXZ"
tar -cJf "$OUT_TXZ" -C "$PRUNED_ROOT" .

QEMU_TXZ_SHA256="$(shasum -a 256 "$OUT_TXZ" | awk '{print $1}')"
QEMU_SYS_VER="$(awk '/^Package: qemu-system-aarch64-headless$/{f=1} f&&/^Version:/{print $2; exit}' "$PACKAGES_FILE")"
QEMU_CMN_SHA="$(awk '/^Package: qemu-common$/{f=1} f&&/^SHA256:/{print $2; exit}' "$PACKAGES_FILE")"
QEMU_SYS_SHA="$(awk '/^Package: qemu-system-aarch64-headless$/{f=1} f&&/^SHA256:/{print $2; exit}' "$PACKAGES_FILE")"
QEMU_UTILS_SHA="$(awk '/^Package: qemu-utils$/{f=1} f&&/^SHA256:/{print $2; exit}' "$PACKAGES_FILE")"

python3 - "$MANIFEST_FILE" "$QEMU_SYS_VER" "$QEMU_TXZ_SHA256" "$QEMU_SYS_SHA" "$QEMU_UTILS_SHA" "$QEMU_CMN_SHA" <<'PY'
import pathlib, sys
manifest_path = pathlib.Path(sys.argv[1])
ver, txz_sha, sys_sha, utils_sha, cmn_sha = sys.argv[2:7]
lines = manifest_path.read_text(encoding="utf-8").splitlines()
keep = []
for ln in lines:
    if ln.startswith("qemu_"):
        continue
    keep.append(ln)
while keep and not keep[-1].strip():
    keep.pop()
keep.extend([
    "",
    f"qemu_termux_version={ver}",
    f"qemu_system_aarch64_deb_sha256={sys_sha}",
    f"qemu_utils_deb_sha256={utils_sha}",
    f"qemu_common_deb_sha256={cmn_sha}",
    f"qemu_aarch64_runtime_txz_sha256={txz_sha}",
])
manifest_path.write_text("\n".join(keep) + "\n", encoding="utf-8")
PY

ls -lh "$OUT_TXZ"
echo "Done. QEMU runtime archived at $OUT_TXZ (sha256=$QEMU_TXZ_SHA256)"
