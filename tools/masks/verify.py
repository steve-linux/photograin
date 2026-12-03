# SPDX-License-Identifier: GPL-3.0-or-later
"""Checks the masks pack against the original models.

Runs each model of the pack with the app's own inference code (masks_probe, built from
CMakeLists.txt here) and the original (its ONNX conversion with onnxruntime, or TensorFlow for the scene model), on the same
photos, and prints how far apart they are. Usage, after convert.sh, from this folder:
    python3 verify.py path/to/masks_probe photo.jpg [photo.jpg ...]
"""
import subprocess
import sys
import tempfile

import numpy as np
import onnxruntime as ort
from PIL import Image, ImageOps

PEOPLE = {"hair": 1, "body skin": 2, "face skin": 3, "clothes": 4}
LANDSCAPE = {
    "water": [22, 27, 61, 110, 114, 129], "vegetation": [5, 10, 18, 30, 67, 73], "mountains": [17, 69],
    "architecture": [1, 2, 26, 49, 62, 80, 85], "natural ground": [14, 35, 47, 92, 95],
    "artificial ground": [4, 7, 12, 53, 54, 55, 60, 122],
}


def softmax(x):
    e = np.exp(x - x.max(-1, keepdims=True))
    return e / e.sum(-1, keepdims=True)


def probe(exe, name, size, mean, dev, outputs, rgba):
    with tempfile.TemporaryDirectory() as d:
        open(f"{d}/in.rgba", "wb").write(rgba.tobytes())
        subprocess.run([exe, f"{name}.ncnn.param", f"{name}.ncnn.bin", str(size), str(mean), str(dev), str(outputs),
                        f"{d}/in.rgba", f"{d}/out.f32"], check=True, capture_output=True)
        return np.fromfile(f"{d}/out.f32", np.float32)


def reference(name, x):
    s = ort.InferenceSession(f"{name}.tf.onnx")
    return [o.reshape(-1) for o in s.run(None, {s.get_inputs()[0].name: x})]


def scene_reference(x):
    # The ONNX conversion of the scene model does not load in onnxruntime (its resizes give
    # 128 where TensorFlow gives 129, which fix_onnx.py corrects): TensorFlow runs the original.
    import tensorflow as tf
    graph = tf.compat.v1.GraphDef()
    graph.ParseFromString(open("deeplabv3_mnv2_ade20k_train_2018_12_03/frozen_inference_graph.pb", "rb").read())
    with tf.Graph().as_default() as g:
        tf.compat.v1.import_graph_def(graph, name="")
        with tf.compat.v1.Session(graph=g) as s:
            return s.run("logits/semantic/BiasAdd:0", {"sub_7:0": x})


def square(im, n):
    rgb = np.asarray(im.resize((n, n), Image.BILINEAR), np.uint8)
    rgba = np.concatenate([rgb, np.full((n, n, 1), 255, np.uint8)], -1)
    return rgb.astype(np.float32), rgba


exe = sys.argv[1]
for path in sys.argv[2:]:
    im = ImageOps.exif_transpose(Image.open(path)).convert("RGB")
    print(path)
    rgb, rgba = square(im, 256)
    ref = softmax(reference("people", (rgb / 255).transpose(2, 0, 1)[None].copy())[0].reshape(256, 256, 6))
    got = softmax(probe(exe, "people", 256, 0, 1, 1, rgba).reshape(256, 256, 6))
    print(f"  people: same class on {(ref.argmax(-1) == got.argmax(-1)).mean():.2%} of pixels; " + ", ".join(
        f"{k} {np.abs(ref[..., c] - got[..., c]).mean():.4f} mean / {np.abs(ref[..., c] - got[..., c]).max():.3f} max"
        for k, c in PEOPLE.items()))
    # Face landmarks on the photo's middle square: the check is of the model, not of the crop.
    side = min(im.size)
    face = im.crop(((im.width - side) // 2, (im.height - side) // 2, (im.width + side) // 2, (im.height + side) // 2))
    rgb, rgba = square(face, 256)
    ref = reference("face", (rgb / 255).transpose(2, 0, 1)[None].copy())
    got = probe(exe, "face", 256, 0, 1, 2, rgba)
    print(f"  face: landmarks within {np.abs(ref[0] - got[:1434]).max():.4f} px, face score {ref[1][0]:.3f} vs {got[1434]:.3f}")
    rgb, rgba = square(im, 513)
    ref = softmax(scene_reference((rgb / 127.5 - 1)[None]).reshape(129, 129, 151))
    got = softmax(probe(exe, "landscape", 513, 0.5, 0.5, 1, rgba).reshape(129, 129, 151))
    print(f"  landscape: same class on {(ref.argmax(-1) == got.argmax(-1)).mean():.2%} of pixels; " + ", ".join(
        f"{k} {np.abs(ref[..., c].sum(-1) - got[..., c].sum(-1)).max():.3f} max" for k, c in LANDSCAPE.items()))
