"""Create small artificial ONNX graphs and PC pipeline reference images (no real weights)."""
import argparse
import sys
from pathlib import Path
import numpy as np
import onnx
from onnx import helper, TensorProto, numpy_helper
from PIL import Image
import pyzipper

def main():
    p=argparse.ArgumentParser()
    p.add_argument("--pc",type=Path,help="Optional independent PC experiment comparison only")
    p.add_argument("--out",type=Path,required=True)
    a=p.parse_args()
    if a.pc:
        sys.path.insert(0,str(a.pc.resolve()))
        from ai_worker import tiled_predict
        from lab.preprocess import preprocess
    else:
        from delivery_reference import tiled_predict, preprocess
    a.out.mkdir(parents=True,exist_ok=True)
    for tile in (256,512):
        x,y=np.meshgrid(np.arange(tile,dtype=np.float32),np.arange(tile,dtype=np.float32))
        ramp=np.stack((x/(4*tile),y/(4*tile),(x+y)/(8*tile)))[None].astype(np.float32)
        shape=[1,3,tile,tile]
        graph=helper.make_graph([
            helper.make_node("Mul",["image","half"],["half_image"]),
            helper.make_node("Add",["half_image","ramp"],["restored"]),
            helper.make_node("Sub",["one","image"],["inverse"]),
            helper.make_node("Mul",["inverse","ramp"],["mask"])
        ],"synthetic-tile-sensitive",
            [helper.make_tensor_value_info("image",TensorProto.FLOAT,shape)],
            [helper.make_tensor_value_info("restored",TensorProto.FLOAT,shape),
             helper.make_tensor_value_info("mask",TensorProto.FLOAT,shape)],
            [numpy_helper.from_array(np.array(.5,np.float32),"half"),
             numpy_helper.from_array(np.array(1,np.float32),"one"),
             numpy_helper.from_array(ramp,"ramp")])
        model=helper.make_model(graph,opset_imports=[helper.make_opsetid("",13)],ir_version=8)
        onnx.checker.check_model(model)
        path=a.out/f"strnet2-{tile}.onnx"
        onnx.save(model,str(path))
        if tile==256:
            # Public test password applies ONLY to this synthetic fixture.
            with pyzipper.AESZipFile(a.out/"synthetic-encrypted.zip","w",compression=pyzipper.ZIP_DEFLATED,encryption=pyzipper.WZ_AES) as z:
                z.setpassword(b"synthetic-test-password")
                z.setencryption(pyzipper.WZ_AES,nbits=256)
                z.write(path,path.name)
        # Non-divisible dimensions exercise clipping and overlap in both directions.
        height,width=417,431
        yy,xx=np.indices((height,width))
        gray=np.where((xx%53<4)|(yy%47<3)|((xx+2*yy)%137<4),20,235).astype(np.uint8)
        image=np.repeat(gray[:,:,None],3,axis=2)
        binary=preprocess(image,"adaptive",101,10)
        def predict(patch):
            inp=patch.transpose(2,0,1)[None].astype(np.float32)/255
            rgb=(inp*.5+ramp)[0].transpose(1,2,0)
            mask=((1-inp)*ramp)[0].mean(axis=0)
            return np.rint(np.clip(rgb,0,1)*255).astype(np.uint8),mask
        result,score=tiled_predict(binary,predict,tile,64,padding="edge",stitch="blend")
        for name,arr in [("source",image),("pre",binary),("result",result),("score",np.rint(score*255).astype(np.uint8))]:
            Image.fromarray(arr).save(a.out/f"{tile}-{name}.png")

if __name__=="__main__":
    main()
