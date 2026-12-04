"""Record resolved Maven provenance; fail on competing C++ runtimes or mixed ORT."""
import argparse,hashlib,json,zipfile,xml.etree.ElementTree as ET
from pathlib import Path
p=argparse.ArgumentParser()
p.add_argument("cache",type=Path)
p.add_argument("--resolved",required=True,type=Path)
p.add_argument("--variant",required=True,choices=("cpu","qnn"))
a=p.parse_args()
resolved=[line.split("\t",1) for line in a.resolved.read_text().splitlines() if line.strip()]
coords={coord for coord,_ in resolved}
standard="com.microsoft.onnxruntime:onnxruntime-android:1.22.0"
qnn="com.microsoft.onnxruntime:onnxruntime-android-qnn:1.23.2"
runtime="com.qualcomm.qti:qnn-runtime:2.37.1"
assert (standard in coords)==(a.variant=="cpu"),coords
assert (qnn in coords)==(a.variant=="qnn"),coords
assert (runtime in coords)==(a.variant=="qnn"),coords
assert "org.opencv:opencv:4.12.0" in coords,coords
assert not any(c.startswith("com.microsoft.onnxruntime:onnxruntime-android:") and c!=standard or c.startswith("com.microsoft.onnxruntime:onnxruntime-android-qnn:") and c!=qnn for c in coords),coords
out=[]
cpp={}
def sha(data): return hashlib.sha256(data).hexdigest()
for coord, filename in resolved:
    path=Path(filename)
    if path.suffix!=".aar" or not path.is_file(): continue
    data=path.read_bytes()
    row={"coordinate":coord,"file":path.name,"sha256":sha(data)}
    with zipfile.ZipFile(path) as z:
        row["native"]={n:sha(z.read(n)) for n in z.namelist() if n.endswith(".so")}
        row["notices"]={n:sha(z.read(n)) for n in z.namelist() if any(s in n.lower() for s in ("license","notice","copying")) and not n.endswith("/")}
        for n,h in row["native"].items():
            if n.endswith("/libc++_shared.so"):
                abi=n.split("/")[-2]
                if abi in ("arm64-v8a","x86_64"):
                    cpp.setdefault(abi,[]).append({"coordinate":coord,"sha256":h})
    if coord.count(":")==2:
        group,artifact,version=coord.split(":")
        poms=list((a.cache/group/artifact/version).glob("*/*.pom"))
        for pom in poms:
            root=ET.fromstring(pom.read_bytes())
            ns={"m":"http://maven.apache.org/POM/4.0.0"}
            row["pom_sha256"]=sha(pom.read_bytes())
            row["pom_licenses"]=[{"name":l.findtext("m:name",namespaces=ns),"url":l.findtext("m:url",namespaces=ns)} for l in root.findall("m:licenses/m:license",ns)]
    out.append(row)
print(json.dumps({"variant":a.variant,"artifacts":out,"cpp_runtime_sources":cpp},indent=2))
for abi in (("arm64-v8a","x86_64") if a.variant=="cpu" else ("arm64-v8a",)):
    assert len(cpp.get(abi,[]))==1, "Expected exactly one C++ runtime source for "+abi
