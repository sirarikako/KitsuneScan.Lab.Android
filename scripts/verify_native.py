"""Verify PT_LOAD alignment for native ELF files in an APK or AAR."""
import argparse
import struct
import zipfile
import sys

def verify(path):
    failures=[]
    count=0
    with zipfile.ZipFile(path) as z:
        for name in z.namelist():
            if not name.endswith(".so"):
                continue
            count+=1
            b=z.read(name)
            if b[:4]!=b"\x7fELF" or b[4]!=2 or b[5]!=1:
                failures.append(name+": expected ELF64 little-endian")
                continue
            phoff=struct.unpack_from("<Q",b,32)[0]
            entsize,phnum=struct.unpack_from("<HH",b,54)
            aligns=[]
            for i in range(phnum):
                t,flags,offset,vaddr,paddr,filesz,memsz,align=struct.unpack_from("<IIQQQQQQ",b,phoff+i*entsize)
                if t==1:
                    aligns.append(align)
                    if align<16384 or (vaddr-offset)%16384:
                        failures.append(name+": PT_LOAD not 16 KiB aligned")
            if not aligns:
                failures.append(name+": no PT_LOAD")
            print(name, "alignments:",aligns)
    if count==0: failures.append(path+": no native libraries")
    return failures

if __name__=="__main__":
    p=argparse.ArgumentParser()
    p.add_argument("--report-only",action="store_true")
    p.add_argument("archives",nargs="+")
    args=p.parse_args()
    errors=[err for path in args.archives for err in verify(path)]
    for e in errors: print("FAIL:",e,file=sys.stderr)
    sys.exit(1 if errors and not args.report_only else 0)
