#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Converts SAM 2.1 (Apache-2.0), tiny or small, to the model pack that Photograin imports from
# Settings: photograin-sam2-tiny.zip or photograin-sam2-small.zip, each with the image encoder,
# the mask decoder and the weights that turn taps into the decoder's input.
#
# Usage, from this folder, with torch 2.9, hydra-core, iopath and pnnx 20260526 installed (see
# docs/MODELS.md):
#     git clone https://github.com/facebookresearch/sam2
#     git -C sam2 checkout 2b90b9f5ceec907a1c18123530e92e794ad901a4
#     curl -LO https://dl.fbaipublicfiles.com/segment_anything_2/092824/sam2.1_hiera_tiny.pt
#     curl -LO https://dl.fbaipublicfiles.com/segment_anything_2/092824/sam2.1_hiera_small.pt
#     sh convert.sh tiny
#     sh convert.sh small
# The weights are stored in fp16; the masks match the original on more than 99.9% of their
# pixels and the models compute in fp32. The zip is stored, not deflated, with fixed dates, so
# the same model always gives the same checksum.
set -e

SIZE=$1
case "$SIZE" in
    tiny) WEIGHTS_SHA256=7402e0d864fa82708a20fbd15bc84245c2f26dff0eb43a4b5b93452deb34be69 ;;
    small) WEIGHTS_SHA256=6d1aa6f30de5c92224f8172114de081d104bbd23dd9dc5c58996f0cad5dc4d38 ;;
    *) echo "usage: sh convert.sh tiny|small" >&2; exit 1 ;;
esac
echo "$WEIGHTS_SHA256  sam2.1_hiera_$SIZE.pt" | sha256sum -c -
python3 export.py "$SIZE"
# The encoder sees the photo stretched to a 1024 square, as SAM2ImagePredictor does; the decoder
# takes the encoded image, the taps (two here, any number at run time), the position encoding
# of the image cells and the two finer feature maps.
pnnx "sam2_${SIZE}_encoder.pt" inputshape=[1,3,1024,1024] fp16=1
pnnx "sam2_${SIZE}_decoder.pt" \
    inputshape=[1,256,64,64],[1,2,256],[1,256,64,64],[1,32,256,256],[1,64,128,128] \
    inputshape2=[1,256,64,64],[1,3,256],[1,256,64,64],[1,32,256,256],[1,64,128,128] fp16=1
SIZE="$SIZE" python3 - <<'PY'
import os
import zipfile

size = os.environ["SIZE"]
files = [
    (f"sam2_{size}_encoder.ncnn.param", "sam2_encoder.ncnn.param"),
    (f"sam2_{size}_encoder.ncnn.bin", "sam2_encoder.ncnn.bin"),
    (f"sam2_{size}_decoder.ncnn.param", "sam2_decoder.ncnn.param"),
    (f"sam2_{size}_decoder.ncnn.bin", "sam2_decoder.ncnn.bin"),
    (f"sam2_{size}_prompt.bin", "sam2_prompt.bin"),
]
with zipfile.ZipFile(f"photograin-sam2-{size}.zip", "w", zipfile.ZIP_STORED) as z:
    for src, name in files:
        info = zipfile.ZipInfo(name, date_time=(2026, 1, 1, 0, 0, 0))
        info.external_attr = 0o644 << 16
        with open(src, "rb") as f:
            z.writestr(info, f.read())
PY
sha256sum "photograin-sam2-$SIZE.zip"
