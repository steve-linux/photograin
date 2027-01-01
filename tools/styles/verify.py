# SPDX-License-Identifier: GPL-3.0-or-later
# Checks the app's stylizer.cpp (through style_probe, built from CMakeLists.txt here) against the
# original models: DCT-Net's frozen TensorFlow graph and Fast Neural Style in onnxruntime.
# Usage: python verify.py <style_probe> <photo> <dct.pb> <dct.ncnn.param> <dct.ncnn.bin>
#                         <fns.onnx> <fns.ncnn.param> <fns.ncnn.bin>
import os
import subprocess
import sys
import tempfile

import numpy as np
from PIL import Image


def probe(exe, *args):
    subprocess.run([exe, *map(str, args)], check=True, stderr=subprocess.DEVNULL)


def stylize(exe, param, bin_, kind, rgb):
    h, w, _ = rgb.shape
    with tempfile.TemporaryDirectory() as d:
        src, dst = os.path.join(d, "in.f32"), os.path.join(d, "out.f32")
        rgb.astype(np.float32).tofile(src)
        probe(exe, "style", param, bin_, kind, src, w, h, dst)
        return np.fromfile(dst, np.float32).reshape(h, w, 3)


def dct_reference(pb, rgb):
    """DCT-Net's graph on the photo, as its own pipeline feeds it: BGR 0..255, white up to 16."""
    import tensorflow as tf
    g = tf.compat.v1.GraphDef()
    with open(pb, "rb") as f:
        g.ParseFromString(f.read())
    h, w, _ = rgb.shape
    ph, pw = (h + 15) // 16 * 16, (w + 15) // 16 * 16
    pad = np.full((ph, pw, 3), 255.0, np.float32)
    pad[:h, :w] = rgb[:, :, ::-1] * 255.0
    with tf.Graph().as_default() as tg:
        tf.import_graph_def(g, name="m")
        with tf.compat.v1.Session(graph=tg) as s:
            # The float result before the final cast to integers.
            out = s.run("m/mul_6:0", {"m/input_image:0": pad})
    return out[:h, :w, ::-1] / 255.0


def main():
    exe, photo, pb, dparam, dbin, onnx_path, fparam, fbin = sys.argv[1:9]
    original = Image.open(photo).convert("RGB")
    # About 720 pixels on the short side, as DCT-Net's pipeline works, in one run; then larger,
    # in tiles, which must give what the graph gives on the whole photo.
    for short in (720, 1100):
        s = short / min(original.size)
        img = original.resize((round(original.width * s), round(original.height * s)), Image.LANCZOS)
        rgb = np.asarray(img, np.float32) / 255.0
        ref = dct_reference(pb, rgb)
        got = stylize(exe, dparam, dbin, 0, rgb)
        d = np.abs(ref - got) * 255
        print(f"DCT-Net {rgb.shape[1]}x{rgb.shape[0]}: ncnn vs TensorFlow max {d.max():.2f} mean {d.mean():.3f} levels")

    import onnxruntime as ort
    small = np.asarray(img.resize((224, 224), Image.LANCZOS), np.float32) / 255.0
    ref = ort.InferenceSession(onnx_path).run(None, {"input1": small.transpose(2, 0, 1)[None] * 255})[0][0]
    ref = np.clip(ref.transpose(1, 2, 0) / 255, 0, 1)
    got = stylize(exe, fparam, fbin, 1, small)
    d = np.abs(ref - got) * 255
    print(f"Fast Neural Style 224x224: ncnn vs onnxruntime max {d.max():.2f} mean {d.mean():.3f} levels")


if __name__ == "__main__":
    main()
