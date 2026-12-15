# SPDX-License-Identifier: GPL-3.0-or-later
"""Prepares the SFace ONNX for pnnx without changing what it computes.

Usage: python3 fix_onnx.py face_recognition_sface_2021dec.onnx sface.onnx

The model ends with a batch norm (bn1) on the last 1024 x 7 x 7 features, a flatten and the
fully connected layer pre_fc1 (with a dropout, which does nothing at inference, in
between). The batch norm is folded into pre_fc1 (both are affine), so the
app needs no BatchNorm layer in its ncnn build. The weights listed again as graph inputs, as
old exporters did, are dropped from the inputs.
"""
import sys

import numpy as np
import onnx
from onnx import numpy_helper

src, dst = sys.argv[1], sys.argv[2]
model = onnx.load(src)
graph = model.graph
init = {i.name: i for i in graph.initializer}


def array(name):
    return numpy_helper.to_array(init[name]).astype(np.float64)


def put(name, value):
    init[name].CopyFrom(numpy_helper.from_array(value.astype(np.float32), name))


# Dropout does nothing at inference: its readers read its input instead.
for drop in [n for n in graph.node if n.op_type == "Dropout"]:
    for n in graph.node:
        for k, name in enumerate(n.input):
            if name == drop.output[0]:
                n.input[k] = drop.input[0]
    graph.node.remove(drop)

nodes = list(graph.node)
bn = next(n for n in nodes if n.op_type == "BatchNormalization" and n.input[1] == "bn1_gamma")
consumers = [n for n in nodes if bn.output[0] in n.input]
assert len(consumers) == 1 and consumers[0].op_type == "Flatten", consumers
flatten = consumers[0]
gemm_users = [n for n in nodes if flatten.output[0] in n.input]
assert len(gemm_users) == 1 and gemm_users[0].op_type == "Gemm", gemm_users
gemm = gemm_users[0]
attrs = {a.name: onnx.helper.get_attribute_value(a) for a in gemm.attribute}
assert attrs.get("transB", 0) == 1 and attrs.get("alpha", 1.0) == 1.0 and attrs.get("beta", 1.0) == 1.0, attrs

eps = next((a.f for a in bn.attribute if a.name == "epsilon"), 1e-5)
gamma, beta = array(bn.input[1]), array(bn.input[2])
mean, var = array(bn.input[3]), array(bn.input[4])
scale = gamma / np.sqrt(var + eps)  # y = x * scale + shift, per channel
shift = beta - mean * scale

weight = array(gemm.input[1])  # 128 x (1024 * 49), flattened channel by channel
bias = array(gemm.input[2])
channels = scale.shape[0]
per = weight.shape[1] // channels
assert per * channels == weight.shape[1]
scale_flat = np.repeat(scale, per)
shift_flat = np.repeat(shift, per)
put(gemm.input[1], weight * scale_flat[None, :])
put(gemm.input[2], bias + weight @ shift_flat)

# The flatten reads the batch norm's input directly.
flatten.input[0] = bn.input[0]
graph.node.remove(bn)
for name in bn.input[1:]:
    graph.initializer.remove(init[name])

names = set(init)
for inp in [i for i in graph.input if i.name in names]:
    graph.input.remove(inp)
onnx.checker.check_model(model)
onnx.save(model, dst)
