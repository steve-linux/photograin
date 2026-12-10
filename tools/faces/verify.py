# SPDX-License-Identifier: GPL-3.0-or-later
"""Checks the faces pack against the original models, and the app's way of using them.

Runs YuNet and SFace with the app's own inference code (masks_probe from tools/masks, which
uses the same SceneModel) and the original ONNX files with onnxruntime, on the same photos;
prints how far apart they are, then how similar every face found is to every other, as the app
measures it (cosine of the SFace features). The detection decoding and the alignment below are
the same as in the app's FaceDetection.kt and FaceAlignment.kt. Usage, after convert.sh, from
this folder:
    python3 verify.py path/to/masks_probe photo.jpg [photo.jpg ...]
"""
import subprocess
import sys
import tempfile

import numpy as np
import onnxruntime as ort
from PIL import Image, ImageOps

DETECT = 640  # YuNet's input square
ALIGNED = 112  # SFace's input square
SCORE = 0.9
NMS = 0.3
# Where SFace wants the eyes, nose and mouth corners (the ArcFace template).
TEMPLATE = np.array([[38.2946, 51.6963], [73.5318, 51.5014], [56.0252, 71.7366], [41.5493, 92.3655],
                     [70.7299, 92.2041]])


def probe(exe, name, size, outputs, rgba):
    with tempfile.TemporaryDirectory() as d:
        open(f"{d}/in.rgba", "wb").write(rgba.tobytes())
        subprocess.run([exe, f"{name}.ncnn.param", f"{name}.ncnn.bin", str(size), "0", str(1 / 255), str(outputs),
                        f"{d}/in.rgba", f"{d}/out.f32"], check=True, capture_output=True)
        return np.fromfile(f"{d}/out.f32", np.float32)


def rgba_of(pixels):
    """The probe's RGBA input for a model that reads [pixels] channel by channel as they are."""
    n = pixels.shape[0]
    return np.concatenate([pixels.astype(np.uint8), np.full((n, n, 1), 255, np.uint8)], -1)


def letterbox(im):
    """The photo scaled to fit the square, at its top left, the rest black; and the scale."""
    scale = DETECT / max(im.size)
    w, h = max(1, round(im.width * scale)), max(1, round(im.height * scale))
    square = Image.new("RGB", (DETECT, DETECT))
    square.paste(im.resize((w, h), Image.BILINEAR), (0, 0))
    return np.asarray(square)[:, :, ::-1].copy(), scale


def decode(outs):
    """YuNet's 12 outputs (cls, obj, bbox, kps for strides 8, 16, 32) to faces after NMS."""
    faces = []
    for k, stride in enumerate((8, 16, 32)):
        cols = DETECT // stride
        cls, obj = outs[k].reshape(-1), outs[3 + k].reshape(-1)
        box, kps = outs[6 + k].reshape(-1, 4), outs[9 + k].reshape(-1, 10)
        for i in range(cls.size):
            score = np.sqrt(np.clip(cls[i], 0, 1) * np.clip(obj[i], 0, 1))
            if score < SCORE:
                continue
            r, c = divmod(i, cols)
            cx, cy = (c + box[i, 0]) * stride, (r + box[i, 1]) * stride
            w, h = np.exp(box[i, 2]) * stride, np.exp(box[i, 3]) * stride
            points = [((c + kps[i, 2 * n]) * stride, (r + kps[i, 2 * n + 1]) * stride) for n in range(5)]
            faces.append((score, (cx - w / 2, cy - h / 2, w, h), np.array(points)))
    faces.sort(key=lambda f: -f[0])
    kept = []
    for f in faces:
        if all(iou(f[1], g[1]) <= NMS for g in kept):
            kept.append(f)
    return kept


def iou(a, b):
    x1, y1 = max(a[0], b[0]), max(a[1], b[1])
    x2, y2 = min(a[0] + a[2], b[0] + b[2]), min(a[1] + a[3], b[1] + b[3])
    inter = max(0, x2 - x1) * max(0, y2 - y1)
    return inter / (a[2] * a[3] + b[2] * b[3] - inter)


def similarity(src, dst):
    """The rotation, uniform scale and shift that best take src to dst (least squares)."""
    sm, dm = src.mean(0), dst.mean(0)
    s, d = src - sm, dst - dm
    var = (s ** 2).sum()
    a = (s * d).sum() / var  # scale * cos
    b = (s[:, 0] * d[:, 1] - s[:, 1] * d[:, 0]).sum() / var  # scale * sin
    m = np.array([[a, -b], [b, a]])
    t = dm - m @ sm
    return m, t


def aligned(im, points):
    """The face cut out and turned so its eyes, nose and mouth land on TEMPLATE, as RGB (SFace
    reads RGB, as OpenCV's FaceRecognizerSF gives it; YuNet reads BGR)."""
    m, t = similarity(points, TEMPLATE)
    inv = np.linalg.inv(m)
    ti = -inv @ t
    out = im.transform((ALIGNED, ALIGNED), Image.AFFINE, (inv[0, 0], inv[0, 1], ti[0], inv[1, 0], inv[1, 1], ti[1]),
                       Image.BILINEAR)
    return np.asarray(out).copy()


def main():
    exe, photos = sys.argv[1], sys.argv[2:]
    yunet = ort.InferenceSession("yunet.onnx")
    sface = ort.InferenceSession("sface.onnx")
    features = []
    for path in photos:
        im = ImageOps.exif_transpose(Image.open(path)).convert("RGB")
        bgr, scale = letterbox(im)
        ref = yunet.run(None, {"input": bgr.transpose(2, 0, 1)[None].astype(np.float32)})
        flat = probe(exe, "yunet", DETECT, 12, rgba_of(bgr))
        ours, at = [], 0
        for r in ref:
            ours.append(flat[at:at + r.size])
            at += r.size
        diff = max(np.abs(o - r.reshape(-1)).max() for o, r in zip(ours, ref))
        faces_ref, faces = decode([r.reshape(-1) for r in ref]), decode(ours)
        print(f"{path}: {len(faces)} faces (onnxruntime {len(faces_ref)}), outputs differ by at most {diff:.4f}")
        for score, box, points in faces:
            face = aligned(im, points / scale)
            want = sface.run(None, {"data": face.transpose(2, 0, 1)[None].astype(np.float32)})[0].reshape(-1)
            got = probe(exe, "sface", ALIGNED, 1, rgba_of(face))
            cos = want @ got / np.linalg.norm(want) / np.linalg.norm(got)
            x, y, w, h = (v / scale for v in box)
            print(f"  face at {x:.0f},{y:.0f} {w:.0f}x{h:.0f} score {score:.3f}: ncnn vs onnxruntime cosine {cos:.5f}")
            features.append((f"{path}@{x:.0f},{y:.0f}", got / np.linalg.norm(got)))
    print("cosine similarity between faces (the app takes the same person from 0.36 up):")
    for i, (a, fa) in enumerate(features):
        for b, fb in features[i + 1:]:
            print(f"  {fa @ fb:+.3f}  {a}  {b}")


if __name__ == "__main__":
    main()
