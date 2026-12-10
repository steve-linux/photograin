#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Builds the faces pack that Photograin imports from Settings, photograin-faces.zip, from the
# two original models of the OpenCV Model Zoo (see docs/MODELS.md for what they are and their
# licenses):
#   yunet.ncnn.*  YuNet (MIT): finds the faces, with their eyes, nose and mouth corners
#   sface.ncnn.*  SFace (Apache-2.0): 128 numbers per face, close for faces of the same person
#
# Usage, from this folder, with pnnx 20260526 and onnx installed (pip install pnnx==20260526 onnx):
#     sh convert.sh
# The originals are downloaded and checked against their SHA-256. The zip is stored, not
# deflated, with fixed dates, so the same models always give the same file and checksum.
set -e

ZOO=https://media.githubusercontent.com/media/opencv/opencv_zoo/main/models
fetch() {
    [ -f "$2" ] || curl -L -o "$2" "$1"
    echo "$3  $2" | sha256sum -c -
}
fetch $ZOO/face_detection_yunet/face_detection_yunet_2023mar.onnx yunet.onnx \
    8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4
fetch $ZOO/face_recognition_sface/face_recognition_sface_2021dec.onnx sface.orig.onnx \
    0ba9fbfa01b5270c96627c4ef784da859931e02f04419c829e83484087c34e79

# SFace's last batch norm folded into its last layer (fix_onnx.py), so the app's ncnn needs no
# BatchNorm layer. Both keep fp16 weights: the features differ from the originals' by a cosine
# of 0.99998 at worst (verify.py).
python3 fix_onnx.py sface.orig.onnx sface.onnx
pnnx yunet.onnx inputshape=[1,3,640,640] fp16=1
pnnx sface.onnx inputshape=[1,3,112,112] fp16=1

python3 - <<'PY'
import zipfile

with zipfile.ZipFile("photograin-faces.zip", "w", zipfile.ZIP_STORED) as z:
    for m in ("yunet", "sface"):
        for ext in ("param", "bin"):
            info = zipfile.ZipInfo(f"{m}.ncnn.{ext}", date_time=(2026, 1, 1, 0, 0, 0))
            info.external_attr = 0o644 << 16
            with open(f"{m}.ncnn.{ext}", "rb") as f:
                z.writestr(info, f.read())
PY
sha256sum yunet.ncnn.* sface.ncnn.* photograin-faces.zip
ls -l photograin-faces.zip
