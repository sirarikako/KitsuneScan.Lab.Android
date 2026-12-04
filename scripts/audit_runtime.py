"""Record exact resolved Maven artifacts and embedded notice names/hashes; no binary redistribution."""
import hashlib,json,sys,zipfile
from pathlib import Path
root=Path(sys.argv[1])
coords=[("com.microsoft.onnxruntime","onnxruntime-android","1.22.0"),
        ("com.microsoft.onnxruntime","onnxruntime-android-qnn","1.23.2"),
        ("com.qualcomm.qti","qnn-runtime","2.37.1"),("org.opencv","opencv","4.12.0")]
out=[]
for group,artifact,version in coords:
    for path in sorted((root/group/artifact/version).glob("*/*")):
        if path.suffix not in (".aar",".pom"): continue
        data=path.read_bytes()
        row={"coordinate":":".join((group,artifact,version)),"file":path.name,
             "sha256":hashlib.sha256(data).hexdigest()}
        if path.suffix==".aar":
            with zipfile.ZipFile(path) as z:
                row["native"]={n:hashlib.sha256(z.read(n)).hexdigest() for n in z.namelist() if n.endswith(".so")}
                row["notices"]={n:hashlib.sha256(z.read(n)).hexdigest() for n in z.namelist()
                                if any(s in n.lower() for s in ("license","notice","copying")) and not n.endswith("/")}
        out.append(row)
print(json.dumps(out,indent=2))
