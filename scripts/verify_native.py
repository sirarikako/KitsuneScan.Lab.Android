"""Verify Android host ELF PT_LOAD alignment in APK/AAR; DSP firmware is not host code."""
import argparse
import re
import struct
import sys
import zipfile

PAGE = 16384
HOST_MACHINES = {"arm64-v8a": 183, "x86_64": 62}
# EM_HEXAGON = 164. Only recognized Qualcomm DSP skeletons in explicitly
# experimental QNN reports can be classified as non-host firmware.
DSP_NAME = re.compile(r"libQnn(?:Dsp|Htp)V[0-9]+Skel\.so")

def inspect(name, b, allow_qnn_dsp=False):
    parts = name.split("/")
    if len(parts) != 3 or parts[0] not in ("lib", "jni") or parts[1] not in HOST_MACHINES:
        return [], [name + ": unexpected native library path/ABI"], False
    if len(b) < 20 or b[:4] != b"\x7fELF" or b[5] != 1:
        return [], [name + ": invalid little-endian ELF header"], False
    machine = struct.unpack_from("<H", b, 18)[0]
    if (allow_qnn_dsp and parts[1] == "arm64-v8a" and DSP_NAME.fullmatch(parts[2])
            and machine == 164 and b[4] == 1 and len(b) >= 52):
        return [], [], True
    if b[4] != 2 or len(b) < 64 or machine != HOST_MACHINES[parts[1]]:
        return [], [name + ": expected ELF64 for " + parts[1]], False
    phoff = struct.unpack_from("<Q", b, 32)[0]
    entsize, phnum = struct.unpack_from("<HH", b, 54)
    if entsize < 56 or phnum == 0 or phoff < 64 or phoff + entsize * phnum > len(b):
        return [], [name + ": invalid program header table"], False
    aligns, failures = [], []
    for i in range(phnum):
        t, flags, offset, vaddr, paddr, filesz, memsz, align = struct.unpack_from(
            "<IIQQQQQQ", b, phoff + i * entsize)
        if t == 1:
            aligns.append(align)
            if align < PAGE or align & (align - 1) or (vaddr - offset) % PAGE:
                failures.append(name + f": PT_LOAD[{i}] not 16 KiB aligned (p_align={align})")
    if not aligns:
        failures.append(name + ": no PT_LOAD")
    return aligns, failures, False

def verify(path, allow_qnn_dsp=False):
    failures, count = [], 0
    with zipfile.ZipFile(path) as z:
        for name in z.namelist():
            if not name.endswith(".so"):
                continue
            aligns, errors, dsp = inspect(name, z.read(name), allow_qnn_dsp)
            failures.extend(errors)
            if dsp:
                print(name, "Hexagon DSP firmware; not Android host ELF")
            else:
                count += 1
                print(name, "alignments:", aligns)
    if count == 0:
        failures.append(path + ": no host native libraries")
    return failures

if __name__ == "__main__":
    p = argparse.ArgumentParser()
    p.add_argument("--report-only", action="store_true")
    p.add_argument("--experimental-qnn-dsp", action="store_true")
    p.add_argument("archives", nargs="+")
    args = p.parse_args()
    if args.experimental_qnn_dsp and not args.report_only:
        p.error("DSP exception is only permitted for experimental QNN reports")
    errors = [err for path in args.archives for err in verify(path, args.experimental_qnn_dsp)]
    for e in errors:
        print("FAIL:", e, file=sys.stderr)
    sys.exit(1 if errors and not args.report_only else 0)
