# SPDX-License-Identifier: GPL-3.0-or-later
# Rebuilds a Fast Neural Style network (TransformerNet of pytorch/examples, BSD-3-Clause) from its
# ONNX Model Zoo export, checks it against onnxruntime and converts it with pnnx.
# Usage: python export_fns.py candy-9.onnx candy.pt
import sys
import numpy as np
import torch
import torch.nn as nn
import torch.nn.functional as F

LAYERS = [("conv1", 9, 1, "in1"), ("conv2", 3, 2, "in2"), ("conv3", 3, 2, "in3")]

class TransformerNet(nn.Module):
    def __init__(self, w):
        super().__init__()
        self.p = nn.ParameterDict({k.replace(".", "_"): nn.Parameter(torch.from_numpy(v.copy()).float(), requires_grad=False)
                                   for k, v in w.items()})
        self.k = {k[: -len("_conv2d_weight")]: str(v.shape[-1] // 2) for k, v in
                  ((k.replace(".", "_"), v) for k, v in w.items()) if k.endswith("_conv2d_weight")}
        self.pads = nn.ModuleDict({"1": nn.ReflectionPad2d(1), "4": nn.ReflectionPad2d(4)})

    def conv(self, name, x, stride=1, up=False):
        if up:
            x = F.interpolate(x, scale_factor=2.0, mode="nearest")
        wt = self.p[f"{name}_conv2d_weight"]
        x = self.pads[self.k[name]](x)
        return F.conv2d(x, wt, self.p[f"{name}_conv2d_bias"], stride=stride)

    def norm(self, name, x):
        return F.instance_norm(x, weight=self.p[f"{name}_weight"], bias=self.p[f"{name}_bias"], eps=1e-5)

    def forward(self, x):
        y = F.relu(self.norm("in1", self.conv("conv1", x)))
        y = F.relu(self.norm("in2", self.conv("conv2", y, 2)))
        y = F.relu(self.norm("in3", self.conv("conv3", y, 2)))
        for i in range(1, 6):
            r = F.relu(self.norm(f"res{i}.in1".replace(".", "_"), self.conv(f"res{i}_conv1", y)))
            y = y + self.norm(f"res{i}_in2", self.conv(f"res{i}_conv2", r))
        y = F.relu(self.norm("in4", self.conv("deconv1", y, up=True)))
        y = F.relu(self.norm("in5", self.conv("deconv2", y, up=True)))
        return self.conv("deconv3", y)

if __name__ == "__main__":
    import onnx
    from onnx import numpy_helper
    import onnxruntime as ort
    src, out = sys.argv[1], sys.argv[2]
    m = onnx.load(src)
    w = {i.name: numpy_helper.to_array(i) for i in m.graph.initializer if i.name.endswith(("weight", "bias"))}
    net = TransformerNet(w).eval()
    rng = np.random.default_rng(1)
    img = np.clip(rng.normal(128, 60, (1, 3, 224, 224)).cumsum(2) / 8 % 256, 0, 255).astype(np.float32)
    ref = ort.InferenceSession(src).run(None, {"input1": img})[0]
    with torch.no_grad():
        y = net(torch.from_numpy(img)).numpy()
    print("max diff", np.abs(y - ref).max(), "range", ref.min(), ref.max())
    import pnnx
    pnnx.export(net, out, (torch.zeros(1, 3, 64, 96),), (torch.zeros(1, 3, 96, 64),), fp16=True)
