#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Builds the search pack that Photograin imports from Settings: photograin-search.zip, with the
# image half of CLIP ViT-B/32 trained by LAION on LAION-2B (MIT) for ncnn, and concepts.bin, the
# words it is searched by and their CLIP text features (see build_pack.py and concepts.tsv).
#
# Usage, from this folder, with torch 2.9, transformers 4.57, pyarrow and pnnx 20260526 installed
# (see docs/MODELS.md):
#     R=https://huggingface.co/laion/CLIP-ViT-B-32-laion2B-s34B-b79K/resolve/1a25a446712ba5ee05982a381eed697ef9b435cf
#     mkdir -p model && for f in config.json model.safetensors tokenizer.json preprocessor_config.json; do curl -L -o model/$f $R/$f; done
#     curl -LO https://huggingface.co/datasets/detection-datasets/coco/resolve/main/data/val-00000-of-00002-c4f2e391ee4aba11.parquet
#     sh convert.sh
# The weights are stored in fp16 (176 MB). The zip is stored, not deflated, with fixed dates,
# so the same model always gives the same file and the same checksum.
set -e

echo "74813fbcdc750f235c9784c367ca1394d2a5c25eb0aac92761752ac239db7cff  model/model.safetensors" | sha256sum -c -
python3 export.py
pnnx clip.pt inputshape=[1,3,224,224] fp16=1
python3 build_pack.py val-00000-of-00002-c4f2e391ee4aba11.parquet
python3 - <<'PY'
import zipfile

with zipfile.ZipFile("photograin-search.zip", "w", zipfile.ZIP_STORED) as z:
    for name in ["clip.ncnn.param", "clip.ncnn.bin", "concepts.bin"]:
        info = zipfile.ZipInfo(name, date_time=(2026, 1, 1, 0, 0, 0))
        info.external_attr = 0o644 << 16
        with open(name, "rb") as f:
            z.writestr(info, f.read())
PY
sha256sum clip.ncnn.param clip.ncnn.bin concepts.bin photograin-search.zip
