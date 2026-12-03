#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Builds the masks pack that Photograin imports from Settings, photograin-masks.zip, from the
# three original models (see docs/AI_MASKS.md for what they are and their licenses):
#   people.ncnn.*     MediaPipe Selfie Multiclass 256x256 (hair, body skin, face skin, clothes)
#   face.ncnn.*       MediaPipe Face Landmarker v2: the face landmarks model (478 points)
#   landscape.ncnn.*  DeepLab v3+ MobileNetV2 trained on ADE20K (150 scene classes)
#
# Usage, from this folder, with the tools of docs/AI_MASKS.md installed:
#     sh convert.sh
# The originals are downloaded and checked against their SHA-256. The zip is stored, not
# deflated, with fixed dates, so the same models always give the same file and checksum.
set -e

fetch() {
    [ -f "$2" ] || curl -L -o "$2" "$1"
    echo "$3  $2" | sha256sum -c -
}
fetch https://storage.googleapis.com/mediapipe-models/image_segmenter/selfie_multiclass_256x256/float32/1/selfie_multiclass_256x256.tflite \
    selfie_multiclass_256x256.tflite c6748b1253a99067ef71f7e26ca71096cd449baefa8f101900ea23016507e0e0
fetch https://storage.googleapis.com/mediapipe-models/face_landmarker/face_landmarker/float16/1/face_landmarker.task \
    face_landmarker.task 64184e229b263107bc2b804c6625db1341ff2bb731874b0bcc2fe6544e0bc9ff
fetch https://storage.googleapis.com/download.tensorflow.org/models/deeplabv3_mnv2_ade20k_train_2018_12_03.tar.gz \
    deeplabv3_mnv2_ade20k_train_2018_12_03.tar.gz 9565ccd0f43dc5fa92e4b99537049890c27e420527a76f28265e861c6f55776c

python3 -c "import zipfile; zipfile.ZipFile('face_landmarker.task').extract('face_landmarks_detector.tflite')"
tar xzf deeplabv3_mnv2_ade20k_train_2018_12_03.tar.gz deeplabv3_mnv2_ade20k_train_2018_12_03/frozen_inference_graph.pb

# To ONNX, with the inputs channels first as ncnn has them. The scene model is cut after its
# preprocessing (sub_7, the photo already in -1..1 at 513 x 513) and before the resize of
# its 129 x 129 class scores to the photo's size, which the app does on the chances.
python3 -m tf2onnx.convert --tflite selfie_multiclass_256x256.tflite --opset 13 \
    --inputs-as-nchw input_29 --output people.tf.onnx
python3 -m tf2onnx.convert --tflite face_landmarks_detector.tflite --opset 13 \
    --inputs-as-nchw input_12 --output face.tf.onnx
python3 -m tf2onnx.convert --graphdef deeplabv3_mnv2_ade20k_train_2018_12_03/frozen_inference_graph.pb --opset 13 \
    --inputs 'sub_7:0[1,513,513,3]' --inputs-as-nchw sub_7:0 --outputs logits/semantic/BiasAdd:0 --output landscape.tf.onnx
for m in people face landscape; do python3 fix_onnx.py $m.tf.onnx $m.onnx; done

# The face landmarks keep fp32 weights: in fp16 they move by more than a pixel.
pnnx people.onnx inputshape=[1,3,256,256] fp16=1
pnnx face.onnx inputshape=[1,3,256,256] fp16=0
pnnx landscape.onnx inputshape=[1,3,513,513] fp16=0

# Layer names carry tf2onnx's numbering of folded constants, which changes from run to run;
# ncnn only uses the blob names (in0, out0...), so the layers are renamed by position.
python3 - <<'PY'
import zipfile

for m in ("people", "face", "landscape"):
    with open(f"{m}.ncnn.param") as f:
        lines = f.read().splitlines()
    for i in range(2, len(lines)):
        parts = lines[i].split(None, 2)
        lines[i] = f"{parts[0]:<24} {'l' + str(i - 2):<24} {parts[2]}"
    with open(f"{m}.ncnn.param", "w") as f:
        f.write("\n".join(lines) + "\n")

with zipfile.ZipFile("photograin-masks.zip", "w", zipfile.ZIP_STORED) as z:
    for m in ("people", "face", "landscape"):
        for ext in ("param", "bin"):
            info = zipfile.ZipInfo(f"{m}.ncnn.{ext}", date_time=(2026, 1, 1, 0, 0, 0))
            info.external_attr = 0o644 << 16
            with open(f"{m}.ncnn.{ext}", "rb") as f:
                z.writestr(info, f.read())
PY
sha256sum people.ncnn.* face.ncnn.* landscape.ncnn.* photograin-masks.zip
ls -l photograin-masks.zip
