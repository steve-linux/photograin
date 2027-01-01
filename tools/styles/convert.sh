#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Builds photograin-styles.zip, the pack of the AI styles that Photograin imports from Settings:
# the cartoon styles of DCT-Net (Apache-2.0, Alibaba DAMO Academy), from their frozen TensorFlow
# graphs on ModelScope, and the painting styles of Fast Neural Style (BSD-3-Clause, pytorch/examples),
# from the ONNX Model Zoo, and the style transfer of Magenta (Apache-2.0, Google), for the style
# copied from a picture, from its TFLite models on TensorFlow Hub. Each is rebuilt as a PyTorch module (export_dct.py, export_fns.py),
# checked against the original and converted with pnnx (Magenta's go through tf2onnx, export_ast.py); every style of a family has the same
# description, so the pack holds one .param per family and one .bin per style.
#
# Usage, from this folder, with tensorflow-cpu 2.15.1, torch 2.9.0, pnnx 20260526, onnx,
# onnxruntime and pillow installed (see docs/MODELS.md):
#     sh convert.sh
# The downloads go to ./downloads and are checked against the checksums below. The zip is stored,
# not deflated, with fixed dates, so the same models always give the same file.
set -e

MS=https://modelscope.cn/api/v1/models/damo
HF=https://huggingface.co/onnxmodelzoo
mkdir -p downloads out

fetch() { # url file sha256
    [ -f "downloads/$2" ] || curl -L --fail -o "downloads/$2" "$1"
    echo "$3  downloads/$2" | sha256sum -c -
}
ms() { echo "$MS/cv_unet_person-image-cartoon$1_compound-models/repo?Revision=master&FilePath=$2"; }

# DCT-Net: the whole-photo model (cartoon_bg) and, where it differs, the head model (cartoon_h).
fetch "$(ms "" cartoon_anime_bg.pb)" anime_bg.pb 71efec51b4566cce3a3123822fb4e17794ad062c3e324b33f2a65df850c037ad
fetch "$(ms "" cartoon_anime_h.pb)" anime_h.pb 338e7bf7ab4014ba9da864c2dda104f26d8af6c7f468038782d92ccc8e2dedda
fetch "$(ms -3d cartoon_bg.pb)" 3d_bg.pb bca966dded317de32b6870b758fd01c6ab8f6ab76a285149fbf450a71624fe80
fetch "$(ms -handdrawn cartoon_bg.pb)" handdrawn_bg.pb fc1553a316698b1e7fa85a286bd2994e29ae8ece233004cb42192b5b17accc64
fetch "$(ms -handdrawn cartoon_h.pb)" handdrawn_h.pb b5c8c54cfc96420feacdde140c7c81c3b8e6612162d58bc70a6fd4d35b340ce2
fetch "$(ms -sketch cartoon_bg.pb)" sketch_bg.pb a6acab53c080318a6c8f0571e8db0f7922ad6bd84005ae30115a4dc6c89ed90f
fetch "$(ms -artstyle cartoon_bg.pb)" artstyle_bg.pb 34ceb2100f1fcb665afa9af44d2bd49f280a4a031fc74681370303e61993bec9
# Not the sd-design and sd-illustration styles: they were trained on pictures made with Stable
# Diffusion, and its CreativeML OpenRAIL-M licence counts a model trained on its outputs as a
# derivative, with its use restrictions, which are not a free licence.
# The mask that blends a stylized head back into the photo.
fetch "$(ms "" alpha.jpg)" alpha.jpg cfde5c765d2ade4a4e968bbe4149682c2557d5e84f5ae48e9e20f48499faac2e
fetch https://raw.githubusercontent.com/menyifang/DCT-Net/master/LICENSE LICENSE-DCT-Net.txt \
    97366687fc27d095773d5f0194d8261b877892c89d409a151fad4ec0a099a6dc

# Fast Neural Style, as the ONNX Model Zoo publishes it (opset 9).
fetch $HF/candy-9/resolve/main/candy-9.onnx candy.onnx 9d11a3529d1e547da6ae07201d93484dbab2ec0a3614535752c8f40f0fe2968a
fetch $HF/mosaic-9/resolve/main/mosaic-9.onnx mosaic.onnx fa646dedade881243f8d5a2ceb7de2b93675b21fc24f7482894ac4851a9a0a47
fetch $HF/pointilism-9/resolve/main/pointilism-9.onnx pointilism.onnx 5ee2b8d4d6bc60a777f54e0fe96a1b717360a004b79d56c67390d4a975b14d98
fetch $HF/rain-princess-9/resolve/main/rain-princess-9.onnx rain_princess.onnx 4162912e6f75fedef6f810ae989b9e10d3d5d43308dab34b027c850cf255e152
fetch $HF/udnie-9/resolve/main/udnie-9.onnx udnie.onnx 8656b6ce7dec8f22ee13c2d557d6b67bd6f550dde88d0f2e7c9972aeb765cc0d
fetch https://raw.githubusercontent.com/pytorch/examples/main/LICENSE LICENSE-fast-neural-style.txt \
    7e5dc9b5cf276166c4a0678d33e53b14e3d7ef47eee9356ab786c4ba45414efd

# Magenta's arbitrary style transfer, distilled to a MobileNet, in fp16 (TensorFlow Hub's
# google/magenta/arbitrary-image-stylization-v1-256, tfLite fp16-prediction/1 and fp16-transfer/1).
TFL=https://storage.googleapis.com/download.tensorflow.org/models/tflite/task_library/style_transfer/android
fetch $TFL/magenta_arbitrary-image-stylization-v1-256_fp16_prediction_1.tflite ast_prediction.tflite \
    df9578b4141ef1d826f33b5f8e6e8e31bdbbb507b4e1f7ccbd2547ac1299da42
fetch $TFL/magenta_arbitrary-image-stylization-v1-256_fp16_transfer_1.tflite ast_transfer.tflite \
    53b5243ed5aa33e408db7976c8a8e51a90a0f7708fd122a31428cd00fbdf6aa6
fetch https://raw.githubusercontent.com/magenta/magenta/main/LICENSE LICENSE-magenta.txt \
    a778100806f278aa9d80fb7609414d26fae3d29c5e6afcc7bd8b852213061ca6

cd out
python3 ../export_ast.py ../downloads/ast_prediction.tflite ../downloads/ast_transfer.tflite .
for m in anime_bg anime_h 3d_bg handdrawn_bg handdrawn_h sketch_bg artstyle_bg; do
    python3 ../export_dct.py ../downloads/$m.pb dct_$m.pt
done
for m in candy mosaic pointilism rain_princess udnie; do
    python3 ../export_fns.py ../downloads/$m.onnx fns_$m.pt
done
# One description per family: every style must have the same one.
for p in dct_*.ncnn.param; do cmp -s "$p" dct_anime_bg.ncnn.param || { echo "$p differs"; exit 1; }; done
for p in fns_*.ncnn.param; do cmp -s "$p" fns_candy.ncnn.param || { echo "$p differs"; exit 1; }; done
cd ..
python3 - <<'PY'
import zipfile

files = {"dct.ncnn.param": "out/dct_anime_bg.ncnn.param", "fns.ncnn.param": "out/fns_candy.ncnn.param",
         "dct_head_mask.jpg": "downloads/alpha.jpg", "LICENSE-DCT-Net.txt": "downloads/LICENSE-DCT-Net.txt",
         "LICENSE-fast-neural-style.txt": "downloads/LICENSE-fast-neural-style.txt",
         "ast_code.ncnn.param": "out/ast_code.ncnn.param", "ast_code.bin": "out/ast_code.ncnn.bin",
         "ast.ncnn.param": "out/ast.ncnn.param", "ast.bin": "out/ast.ncnn.bin",
         "LICENSE-magenta.txt": "downloads/LICENSE-magenta.txt"}
for m in ["anime_bg", "anime_h", "3d_bg", "handdrawn_bg", "handdrawn_h", "sketch_bg", "artstyle_bg"]:
    files[f"dct_{m}.bin"] = f"out/dct_{m}.ncnn.bin"
for m in ["candy", "mosaic", "pointilism", "rain_princess", "udnie"]:
    files[f"fns_{m}.bin"] = f"out/fns_{m}.ncnn.bin"
with zipfile.ZipFile("photograin-styles.zip", "w", zipfile.ZIP_STORED) as z:
    for name, path in files.items():
        info = zipfile.ZipInfo(name, date_time=(2026, 1, 1, 0, 0, 0))
        info.external_attr = 0o644 << 16
        with open(path, "rb") as f:
            z.writestr(info, f.read())
PY
sha256sum out/*.ncnn.bin out/dct_anime_bg.ncnn.param out/fns_candy.ncnn.param out/ast*.ncnn.param photograin-styles.zip
ls -l photograin-styles.zip
