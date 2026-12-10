"""Collect class-definition and R8 mapping evidence for the instrumentation linkage failure."""
import argparse
import re
import struct
import zipfile
from pathlib import Path

PREFIXES = ("androidx.tracing.", "androidx.test.runner.AndroidJUnitRunner",
            "com.kitsunescan.lab.R8ReleaseSmokeTest", "kotlin.jvm.internal.Lambda")


def interesting(name):
    return name.startswith(PREFIXES)


def descriptor(name):
    return "L" + name.replace(".", "/") + ";"


def dex_classes(data):
    if not data.startswith(b"dex\n"):
        raise ValueError("Unsupported DEX header")
    def u32(offset):
        return struct.unpack_from("<I", data, offset)[0]
    strings, string_off = u32(56), u32(60)
    types, type_off = u32(64), u32(68)
    classes, class_off = u32(96), u32(100)
    def string(index):
        if index >= strings:
            raise ValueError("Invalid DEX string index")
        offset = u32(string_off + 4 * index)
        while data[offset] & 128:
            offset += 1
        offset += 1
        return data[offset:data.index(0, offset)].decode("utf-8", "replace")
    names = [string(u32(type_off + 4 * i)) for i in range(types)]
    definitions = {names[u32(class_off + 32 * i)] for i in range(classes)}
    return definitions, set(names)


def inspect(root):
    mapping_root = root / "outputs/mapping"
    names = {descriptor("androidx.tracing.Trace"),
             descriptor("androidx.test.runner.AndroidJUnitRunner"),
             descriptor("com.kitsunescan.lab.R8ReleaseSmokeTest"),
             descriptor("kotlin.jvm.internal.Lambda")}
    print("=== R8 mappings and usage (class-level excerpts) ===")
    for path in sorted(mapping_root.rglob("mapping.txt")):
        print(f"--- {path} ---")
        count = 0
        for line in path.read_text(encoding="utf-8", errors="replace").splitlines():
            match = re.fullmatch(r"(\S+) -> (\S+):", line)
            if match and interesting(match[1]):
                print(line)
                names.update(descriptor(n) for n in match.groups())
                count += 1
        print(f"Matched class mappings: {count}")
    for path in sorted(mapping_root.rglob("usage.txt")):
        print(f"--- {path} ---")
        count = 0
        for line in path.read_text(encoding="utf-8", errors="replace").splitlines():
            if interesting(line.strip()):
                print(line)
                count += 1
        print(f"Matched usage entries: {count}")
    if not list(mapping_root.rglob("mapping.txt")):
        print("No mapping.txt found")
    print("=== APK DEX class definitions and type references ===")
    for variant in ("debug", "release"):
        for kind, directory in (
            ("app", root / "outputs/apk/standard" / variant),
            ("androidTest", root / "outputs/apk/androidTest/standard" / variant),
        ):
            paths = sorted(directory.glob("*.apk"))
            if not paths:
                print(f"MISSING APK: {variant} {kind}: {directory}")
            for path in paths:
                print(f"--- {variant} {kind}: {path} ---")
                defs, refs = set(), set()
                with zipfile.ZipFile(path) as apk:
                    for entry in apk.namelist():
                        if re.fullmatch(r"classes(?:[0-9]+)?\.dex", entry):
                            defined, referenced = dex_classes(apk.read(entry))
                            defs.update(defined)
                            refs.update(referenced)
                selected = names | {n for n in defs | refs if n.startswith("Landroidx/tracing/")}
                for name in sorted(selected):
                    print(f"{name} defined={name in defs} type_reference={name in refs}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("app_build", type=Path)
    inspect(parser.parse_args().app_build)
