#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Converts SCUNet (Apache-2.0), the weights for real-world noise, to the model pack that
# Photograin imports from Settings: photograin-denoise.zip, with scunet.ncnn.param and .bin.
# The app reads only the .bin from the pack: the .param also goes to the app's assets, so the
# description can change (as it did for the GPU attention) without a new pack to download.
#
# Usage, from this folder, with torch 2.9, timm, einops and pnnx installed (see docs/MODELS.md):
#     curl -LO https://github.com/cszn/KAIR/releases/download/v1.0/scunet_color_real_psnr.pth
#     sh convert.sh
# The weights are stored in fp16, which halves them (40 MB). The zip is stored, not deflated,
# with fixed dates, so the same model always gives the same file and the same checksum.
set -e

WEIGHTS=scunet_color_real_psnr.pth
WEIGHTS_SHA256=fa78899ba2caec9d235a900e91d96c689da71c42029230c2028b00f09f809c2e

echo "$WEIGHTS_SHA256  $WEIGHTS" | sha256sum -c -
python3 export.py
pnnx scunet.pt inputshape=[1,3,256,256] fp16=1
python3 - <<'PY'
import zipfile

with zipfile.ZipFile("photograin-denoise.zip", "w", zipfile.ZIP_STORED) as z:
    for name in ["scunet.ncnn.param", "scunet.ncnn.bin"]:
        info = zipfile.ZipInfo(name, date_time=(2026, 1, 1, 0, 0, 0))
        info.external_attr = 0o644 << 16
        with open(name, "rb") as f:
            z.writestr(info, f.read())
PY
# The app's copy without the Reshape layers that only cost time on the GPU; the weights are the same.
python3 simplify_param.py scunet.ncnn.param ../../app/src/main/assets/models/scunet.ncnn.param
sha256sum scunet.ncnn.param scunet.ncnn.bin photograin-denoise.zip
