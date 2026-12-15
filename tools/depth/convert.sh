#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Builds the depth pack that Photograin imports from Settings, photograin-depth.zip, from
# Depth Anything V2 Small (Apache-2.0) as published on Hugging Face in the format of the
# transformers library. See docs/MODELS.md.
#
# Usage, from this folder:
#     pip install torch==2.9.0 transformers==5.26.0 pnnx==20260526 ncnn
#     sh convert.sh
# The originals are downloaded at a fixed revision and checked against their SHA-256. The
# weights are stored in fp16, which halves them; the model computes in fp32. The zip is
# stored, not deflated, with fixed dates, so the same model always gives the same file.
set -e

REPO=https://huggingface.co/depth-anything/Depth-Anything-V2-Small-hf/resolve
REVISION=5426e4f0f36572d16453bbda7a8389317b1bef99
CONFIG_SHA256=c56698d3643dde1f83ea2212759e6b31a22b8f827246a36dd007ee8a22b3ff75
WEIGHTS_SHA256=3152477ce0d8d6978d76b995120de97cb5b928701fd0f817769f59e249a16b70

mkdir -p original
fetch() {
    [ -f "original/$1" ] || curl -fL -o "original/$1" "$REPO/$REVISION/$1"
    echo "$2  original/$1" | sha256sum -c -
}
fetch config.json "$CONFIG_SHA256"
fetch model.safetensors "$WEIGHTS_SHA256"

python3 export.py original depth.pt
# Checked in fp32 first, then the weights halved for the pack.
pnnx depth.pt inputshape=[1,3,518,518] fp16=0
python3 verify.py depth.pt depth.ncnn.param depth.ncnn.bin
pnnx depth.pt inputshape=[1,3,518,518] fp16=1
python3 verify.py depth.pt depth.ncnn.param depth.ncnn.bin

python3 - <<'PY'
import zipfile

with zipfile.ZipFile("photograin-depth.zip", "w", zipfile.ZIP_STORED) as z:
    for ext in ("param", "bin"):
        info = zipfile.ZipInfo(f"depth.ncnn.{ext}", date_time=(2026, 1, 1, 0, 0, 0))
        info.external_attr = 0o644 << 16
        with open(f"depth.ncnn.{ext}", "rb") as f:
            z.writestr(info, f.read())
PY
sha256sum depth.ncnn.param depth.ncnn.bin photograin-depth.zip
ls -l photograin-depth.zip
