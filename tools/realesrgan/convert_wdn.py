# SPDX-License-Identifier: GPL-3.0-or-later
"""Converts realesr-general-wdn-x4v3.pth to realesr_general_wdn_x4v3.ncnn.bin.

The network is the same as realesr-general-x4v3, so it reuses realesr_general_x4v3.ncnn.param;
only the weights change. Real-ESRGAN mixes the two sets to set how much noise is removed, and the
app does the same when it loads them (blendWeights in app/src/main/cpp/upscaler.cpp).

Needs only numpy: the .pth (a zip holding a pickle and raw float32 tensors) is read without torch,
and the weights are written in ncnn's layout, in the order of the param file: per convolution a
fp16 tag and fp16 weights, then fp32 biases; per PReLU fp32 slopes.

Usage, from this folder:
    curl -LO https://github.com/xinntao/Real-ESRGAN/releases/download/v0.2.5.0/realesr-general-wdn-x4v3.pth
    python convert_wdn.py
"""
import collections
import hashlib
import pickle
import struct
import sys
import zipfile

import numpy as np

WEIGHTS = "realesr-general-wdn-x4v3.pth"
WEIGHTS_SHA256 = "1641f8c4464b9f097c9fdda5589273713f67cf59f3d909e0bd688f0cee269dca"
OUTPUT = "realesr_general_wdn_x4v3.ncnn.bin"
FP16_TAG = 0x01306B47


def load(path):
    archive = zipfile.ZipFile(path)
    root = archive.namelist()[0].split("/")[0]

    def rebuild(storage, offset, size, stride, *_):
        raw = np.frombuffer(archive.read(f"{root}/data/{storage}"), dtype=np.float32)
        count = int(np.prod(size)) if size else 1
        return raw[offset:offset + count].reshape(size).copy()

    class Reader(pickle.Unpickler):
        def find_class(self, module, name):
            if name == "_rebuild_tensor_v2":
                return rebuild
            if name == "OrderedDict":
                return collections.OrderedDict
            if module == "torch" and name == "FloatStorage":
                return name
            raise pickle.UnpicklingError(f"unexpected {module}.{name}")

        def persistent_load(self, pid):
            # ("storage", storage type, key, location, size): the tensor's data is data/<key>.
            return pid[2]

    state = Reader(archive.open(f"{root}/data.pkl")).load()
    return state.get("params", state.get("params_ema", state))


with open(WEIGHTS, "rb") as f:
    digest = hashlib.sha256(f.read()).hexdigest()
if digest != WEIGHTS_SHA256:
    sys.exit(f"{WEIGHTS}: unexpected SHA-256 {digest}")

out = bytearray()
for key, value in load(WEIGHTS).items():
    if key.endswith(".weight") and value.ndim == 4:  # convolution
        half = value.astype(np.float16).tobytes()
        out += struct.pack("<I", FP16_TAG) + half + b"\0" * (-len(half) % 4)
    elif key.endswith(".bias") or (key.endswith(".weight") and value.ndim == 1):  # bias, PReLU
        out += value.astype(np.float32).tobytes()
    else:
        sys.exit(f"unexpected tensor {key}")
with open(OUTPUT, "wb") as f:
    f.write(out)
print(OUTPUT, hashlib.sha256(out).hexdigest())
