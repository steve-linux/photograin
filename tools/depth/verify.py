# SPDX-License-Identifier: GPL-3.0-or-later
# Compares the ncnn model with the TorchScript one on the same input, computed in fp32 on the
# CPU as Photograin runs it. Usage: python verify.py depth.pt depth.ncnn.param depth.ncnn.bin
import sys

import ncnn
import numpy as np
import torch

pt, param, weights = sys.argv[1:4]
model = torch.jit.load(pt).eval()
torch.manual_seed(1)
# A photo normalized with the ImageNet mean and deviation lies roughly in -2..2.
x = torch.rand(1, 3, 518, 518) * 4 - 2
with torch.no_grad():
    ref = model(x)[0].numpy()
net = ncnn.Net()
net.opt.use_vulkan_compute = False
for k in ('use_fp16_packed', 'use_fp16_storage', 'use_fp16_arithmetic', 'use_bf16_storage'):
    setattr(net.opt, k, False)
net.load_param(param)
net.load_model(weights)
ex = net.create_extractor()
ex.input('in0', ncnn.Mat(x[0].numpy()).clone())
_, out = ex.extract('out0')
out = np.array(out).reshape(ref.shape)
span = float(ref.max() - ref.min())
diff = np.abs(out - ref)
print(f'output {out.shape}, range {ref.min():.4f}..{ref.max():.4f}')
print(f'largest difference {diff.max() / span * 255:.3f} levels of 255, mean {diff.mean() / span * 255:.4f}')
