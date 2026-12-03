"""Export the pinned upstream checkpoint and compare against the actual PC pipeline.
No third-party model is uploaded by CI. Only synthetic data and numeric reports.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import sys
import time

os.environ.setdefault("OMP_NUM_THREADS", "2")
os.environ.setdefault("MKL_NUM_THREADS", "2")
os.environ.setdefault("FLAGS_paddle_num_threads", "2")
sys.dont_write_bytecode = True

import numpy as np
import onnx
import onnxruntime as ort
import paddle
from PIL import Image, ImageDraw

PC_REV = "9ac9ba678699fa12810faa092a20c0b9a1369ae8"

def sha(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()

def compare(a, b, label, limit):
    assert a.shape == b.shape, (label, a.shape, b.shape)
    assert np.isfinite(a).all() and np.isfinite(b).all(), label
    delta = np.abs(a.astype(np.float32) - b.astype(np.float32))
    stats = {"max": float(delta.max()), "mean": float(delta.mean()), "p99": float(np.quantile(delta, .99))}
    print(label, stats, flush=True)
    if stats["max"] > limit:
        raise RuntimeError(f"{label} exceeds tolerance {limit}: {stats}")
    return stats

def synthetic(w, h):
    image = Image.new("RGB", (w, h), (238, 236, 231))
    d = ImageDraw.Draw(image)
    for y in range(15, h - 15, 31):
        d.line((8, y, w-8, y), fill=(80,80,80), width=1)
        d.text((12, y+2), "0123456789 Test ABC", fill=(15,15,15))
    d.line([(8, 10), (w//2, h//2), (w-5, h//3)], fill=(0,0,0), width=3)
    return np.array(image)

class Export(paddle.nn.Layer):
    def __init__(self, model):
        super().__init__()
        self.model = model
    def forward(self, image):
        outputs = self.model(image)
        return outputs[3], outputs[4]

def freeze_spectral(model):
    # A real eval forward has populated layer.weight with the normalized tensor.
    count = 0
    for layer in model.sublayers():
        hooks = getattr(layer, "_forward_pre_hooks", {})
        keys = [k for k, h in hooks.items() if "spectral" in type(h).__name__.lower()]
        if not keys:
            continue
        weight = layer.weight.detach().numpy().copy()
        for k in keys:
            del hooks[k]
        delattr(layer, "weight")
        param = layer.create_parameter(shape=weight.shape, dtype="float32",
                      default_initializer=paddle.nn.initializer.Assign(weight))
        layer.add_parameter("weight", param)
        count += 1
    if not count:
        raise RuntimeError("Expected spectral-normalization hooks not found")
    return count

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--pc", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    pc, out = args.pc.resolve(), args.out.resolve()
    out.mkdir(parents=True, exist_ok=True)
    import subprocess
    if subprocess.check_output(["git", "-C", str(pc), "rev-parse", "HEAD"], text=True).strip() != PC_REV:
        raise RuntimeError("PC Lab revision mismatch")
    sys.path.insert(0, str(pc))
    from lab.ai_config import SOURCE, STR_WEIGHT, STR_MANIFEST, REVISION
    from ai_worker import load_predictor, tiled_predict, handwriting_score
    from lab.preprocess import preprocess
    from lab.recompose import apply_policy
    sys.path.insert(0, str(SOURCE))
    from models.sa_gan import STRnet2
    paddle.set_device("cpu")
    manifest = json.loads(STR_MANIFEST.read_text(encoding="utf-8"))
    assert manifest["revision"] == REVISION and sha(STR_WEIGHT) == manifest["weight_sha256"]
    model = STRnet2(3)
    state = paddle.load(str(STR_WEIGHT))
    expected = model.state_dict()
    assert set(state) == set(expected) and all(tuple(state[k].shape) == tuple(expected[k].shape) for k in expected)
    model.set_state_dict(state)
    model.eval()
    report = {"pc_revision": PC_REV, "upstream_revision": REVISION, "weight_sha256": sha(STR_WEIGHT),
              "paddle": paddle.__version__, "onnxruntime": ort.__version__, "synthetic_only": True, "tiles": []}
    report_path = out / "report.json"
    try:
        sample = preprocess(synthetic(256, 256), "adaptive", 101, 10)
        tensor = paddle.to_tensor(np.ascontiguousarray(sample.transpose(2,0,1)[None], dtype=np.float32)/255)
        with paddle.no_grad():
            before = [x.numpy() for x in model(tensor)[3:5]]
            report["frozen_layers"] = freeze_spectral(model)
            after = [x.numpy() for x in model(tensor)[3:5]]
        report["freeze"] = [compare(a,b,"freeze "+str(i), 1e-5) for i,(a,b) in enumerate(zip(before,after))]
        wrapped = Export(model)
        wrapped.eval()
        reference, _ = load_predictor("cpu", 2, False, "strnet2")
        for tile in (256,512):
            prefix = out / f"strnet2-{tile}"
            paddle.onnx.export(wrapped, str(prefix), input_spec=[paddle.static.InputSpec([1,3,tile,tile], "float32", "image")], opset_version=13)
            path = prefix.with_suffix(".onnx")
            graph = onnx.load(str(path))
            # Rename graph outputs including their producers/consumers, keeping graph topology unchanged.
            for output, new in zip(graph.graph.output, ("restored","mask")):
                old = output.name
                if old != new:
                    for node in graph.graph.node:
                        for names in (node.input,node.output):
                            for i,n in enumerate(names):
                                if n == old: names[i] = new
                    for info in graph.graph.value_info:
                        if info.name == old: info.name = new
                    output.name = new
            onnx.checker.check_model(graph)
            onnx.save(graph, str(path))
            opts = ort.SessionOptions()
            opts.intra_op_num_threads = 2
            session = ort.InferenceSession(str(path), opts, providers=["CPUExecutionProvider"])
            assert len(session.get_inputs()) == 1 and session.get_inputs()[0].name == "image"
            stats = {"tile":tile, "onnx_sha256":sha(path), "op_types":sorted({x.op_type for x in graph.graph.node})}
            def predict(patch):
                x = np.ascontiguousarray(patch.transpose(2,0,1)[None], dtype=np.float32)/255
                rgb, mask = session.run(["restored","mask"], {"image":x})
                return np.rint(np.clip(rgb[0].transpose(1,2,0),0,1)*255).astype(np.uint8), handwriting_score(mask[0])
            # Two nonidentical raw input distributions and direct tensor comparisons.
            stats["raw"] = []
            for patch in (preprocess(synthetic(tile,tile),"adaptive",101,10), synthetic(tile,tile)):
                x = np.ascontiguousarray(patch.transpose(2,0,1)[None],dtype=np.float32)/255
                with paddle.no_grad():
                    p = [v.numpy() for v in wrapped(paddle.to_tensor(x))]
                q = session.run(["restored","mask"], {"image":x})
                stats["raw"].append([compare(a,b,f"{tile} raw {i}",.002) for i,(a,b) in enumerate(zip(p,q))])
            image = synthetic(tile+17, tile//2+29)
            inp = preprocess(image,"adaptive",101,10)
            start = time.perf_counter()
            a, s = tiled_predict(inp, reference, tile, 64, padding="edge", stitch="blend")
            stats["paddle_seconds"] = time.perf_counter()-start
            start = time.perf_counter()
            b, t = tiled_predict(inp, predict, tile, 64, padding="edge", stitch="blend")
            stats["onnx_seconds"] = time.perf_counter()-start
            stats["page_rgb"] = compare(a,b,f"{tile} page RGB",2)
            stats["page_score"] = compare(s,t,f"{tile} page score",.002)
            for mode in ("full","masked"):
                pa, ma = apply_policy(image,a,s,.5,mode)
                pb, mb = apply_policy(image,b,t,.5,mode)
                # Only threshold-near score differences may change binary classification.
                changed = ma != mb
                stats[mode+"_mask_changed_pixels"] = int(changed.sum())
                if np.any(changed & (np.abs(s-.5)>.002)):
                    raise RuntimeError("Unexpected threshold mask mismatch")
                stats[mode+"_rgb_mean_abs"] = float(np.abs(pa.astype(np.float32)-pb.astype(np.float32)).mean())
            report["tiles"].append(stats)
            del session
        report["status"] = "passed"
    except Exception as exc:
        report["status"] = "failed"
        report["error"] = str(exc)
        raise
    finally:
        report_path.write_text(json.dumps(report,indent=2), encoding="utf-8")

if __name__ == "__main__":
    main()
