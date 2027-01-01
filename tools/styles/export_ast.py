# SPDX-License-Identifier: GPL-3.0-or-later
"""Converts Magenta's arbitrary style transfer (TFLite, fp16, from TensorFlow Hub / Kaggle Models,
Apache-2.0) for ncnn: the style prediction network (the 256 x 256 style image to 100 floats) and
the style transfer network, made to take a photo of any size.

Usage: python3 export_ast.py prediction.tflite transfer.tflite OUT_DIR

Each TFLite model goes to ONNX with tf2onnx; the transfer network's input and output get free
height and width (its graph has no size in it: mirror pads, convolutions, instance norms from
global averages, nearest upsampling), and both are checked against the TFLite interpreter on
random pictures, then converted with pnnx in fp16 (ast_code.ncnn.*, ast.ncnn.*).
"""
import os
import subprocess
import sys

import numpy as np
import onnx
import onnxruntime as ort
import tensorflow as tf

prediction, transfer, out = sys.argv[1:4]
os.makedirs(out, exist_ok=True)
code_onnx = os.path.join(out, "ast_code.onnx")
ast_onnx = os.path.join(out, "ast.onnx")
for src, dst in ((prediction, code_onnx), (transfer, ast_onnx)):
    subprocess.run([sys.executable, "-m", "tf2onnx.convert", "--tflite", src, "--output", dst, "--opset", "13"],
                   check=True)

model = onnx.load(ast_onnx)
for t in [model.graph.input[0], *model.graph.output]:
    dims = t.type.tensor_type.shape.dim
    dims[1].dim_param, dims[2].dim_param = "h", "w"
del model.graph.value_info[:]
onnx.save(model, ast_onnx)


def tflite(path, feeds):
    it = tf.lite.Interpreter(model_path=path)
    it.allocate_tensors()
    for d in it.get_input_details():
        it.set_tensor(d["index"], feeds[d["name"]])
    it.invoke()
    return it.get_tensor(it.get_output_details()[0]["index"])


rng = np.random.default_rng(1)
style = rng.random((1, 256, 256, 3), np.float32)
content = rng.random((1, 384, 384, 3), np.float32)
code = tflite(prediction, {"style_image": style})
code_ort = ort.InferenceSession(code_onnx).run(None, {"style_image": style})[0]
styled = tflite(transfer, {"content_image": content, "mobilenet_conv/Conv/BiasAdd": code})
styled_ort = ort.InferenceSession(ast_onnx).run(None, {"content_image": content, "mobilenet_conv/Conv/BiasAdd": code})[0]
print("code diff", np.abs(code - code_ort).max(), "transfer diff (levels)", np.abs(styled - styled_ort).max() * 255)
assert np.abs(code - code_ort).max() < 1e-3 and np.abs(styled - styled_ort).max() * 255 < 0.5

subprocess.run(["pnnx", code_onnx, "inputshape=[1,256,256,3]", "fp16=1"], check=True)
subprocess.run(["pnnx", ast_onnx, "inputshape=[1,384,384,3],[1,1,1,100]", "inputshape2=[1,512,320,3],[1,1,1,100]",
                "fp16=1"], check=True)
