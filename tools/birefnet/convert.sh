#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Converts BiRefNet-lite (MIT) to the model pack that Photograin imports from Settings:
# photograin-birefnet.zip, with birefnet.ncnn.param and .bin.
#
# Usage, from this folder, with torch 2.9, timm, einops, kornia and pnnx 20260526 installed (see
# docs/MODELS.md):
#     git clone https://github.com/ZhengPeng7/BiRefNet
#     git -C BiRefNet checkout 0dcc78392cd6f4b4f67d0d144a8459e1e2060223
#     git -C BiRefNet apply ../birefnet.patch
#     curl -LO https://github.com/ZhengPeng7/BiRefNet/releases/download/v1/BiRefNet-general-bb_swin_v1_tiny-epoch_232.pth
#     sh convert.sh
# birefnet.patch picks the Swin-T backbone and writes the same arithmetic in a form ncnn runs:
# at most four dimensions, linear layers on 2D blobs, attention as plain products, the shifted
# window mask and the deformable convolutions as constants and grid samples. The patched model
# gives the original's mask to 0.00002. The weights are stored in fp16 (224 MB); the zip is
# stored, not deflated, with fixed dates, so the same model always gives the same checksum.
set -e

WEIGHTS=BiRefNet-general-bb_swin_v1_tiny-epoch_232.pth
WEIGHTS_SHA256=6a1e050c6ec2697e5ed268455df544782b023acf8643ab771250979094875ab1

echo "$WEIGHTS_SHA256  $WEIGHTS" | sha256sum -c -
python3 export.py
# Half of the 1024 square BiRefNet was trained on: a quarter of the memory and time.
pnnx birefnet_512.pt inputshape=[1,3,512,512] fp16=1
python3 - <<'PY'
import zipfile

with zipfile.ZipFile("photograin-birefnet.zip", "w", zipfile.ZIP_STORED) as z:
    for src, name in [("birefnet_512.ncnn.param", "birefnet.ncnn.param"), ("birefnet_512.ncnn.bin", "birefnet.ncnn.bin")]:
        info = zipfile.ZipInfo(name, date_time=(2026, 1, 1, 0, 0, 0))
        info.external_attr = 0o644 << 16
        with open(src, "rb") as f:
            z.writestr(info, f.read())
PY
sha256sum photograin-birefnet.zip
