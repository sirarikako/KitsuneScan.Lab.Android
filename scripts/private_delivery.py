"""Owner-opt-in delivery. No plaintext model or private key is ever an artifact."""
import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import sys


def config():
    raw = os.environ.get("LAB_PRIVATE_CONFIG", "")
    if not raw:
        return None
    try:
        data = json.loads(raw)
        password = data["model_password"]
        if not re.fullmatch(r"[A-Za-z0-9_-]{43,}", password):
            raise ValueError()
        key = base64.b64decode(data["signing_keystore_b64"], validate=True)
        if not 1000 < len(key) < 20000:
            raise ValueError()
        return key, password
    except (ValueError, KeyError, TypeError):
        raise SystemExit("Invalid LAB_PRIVATE_CONFIG format; do not print its contents")


def digest(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def main():
    p = argparse.ArgumentParser()
    p.add_argument("operation", choices=["sign", "pack"])
    p.add_argument("--out", type=Path, required=True)
    args = p.parse_args()
    data = config()
    if data is None:
        print("Owner private configuration absent; private delivery disabled.")
        return
    key, password = data
    if args.operation == "sign":
        args.out.parent.mkdir(parents=True, exist_ok=True)
        # Located under RUNNER_TEMP, never under the artifact directory.
        fd = os.open(args.out, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        with os.fdopen(fd, "wb") as f:
            f.write(key)
        with open(os.environ["GITHUB_ENV"], "a", encoding="utf-8") as f:
            f.write(f"LAB_SIGNING_KEY_PATH={args.out.resolve()}\n")
    else:
        import pyzipper
        report = json.loads((args.out / "report.json").read_text(encoding="utf-8"))
        if report.get("status") != "passed" or sorted(x["tile"] for x in report["tiles"]) != [256, 512]:
            raise SystemExit("Both real-model parity checks must pass before packaging")
        dest = args.out / "encrypted"
        dest.mkdir(exist_ok=False)
        try:
            for item in report["tiles"]:
                model = args.out / f"strnet2-{item['tile']}.onnx"
                if digest(model) != item["onnx_sha256"]:
                    raise RuntimeError("Model hash mismatch")
                archive = dest / f"strnet2-{item['tile']}.zip"
                with pyzipper.AESZipFile(archive, "w", compression=pyzipper.ZIP_DEFLATED,
                                       encryption=pyzipper.WZ_AES) as z:
                    z.setpassword(password.encode("ascii"))
                    z.setencryption(pyzipper.WZ_AES, nbits=256)
                    z.write(model, model.name)
                with pyzipper.AESZipFile(archive) as z:
                    z.setpassword(password.encode("ascii"))
                    info = z.getinfo(model.name)
                    if not (info.flag_bits & 1) or info.wz_aes_strength != 3:
                        raise RuntimeError("Archive is not AES-256 encrypted")
                    with z.open(info) as stream:
                        if hashlib.file_digest(stream, "sha256").hexdigest() != item["onnx_sha256"]:
                            raise RuntimeError("Encrypted archive round trip failed")
        except Exception:
            import shutil
            shutil.rmtree(dest, ignore_errors=True)
            raise
    with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as f:
        f.write("available=true\n")
    print("Owner-opt-in operation completed; no secret values printed.")


if __name__ == "__main__":
    main()
