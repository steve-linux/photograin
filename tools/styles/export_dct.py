# SPDX-License-Identifier: GPL-3.0-or-later
# Rebuilds the DCT-Net generator (Apache-2.0, Alibaba DAMO) from one of its frozen TensorFlow graphs
# as a PyTorch module, checks it against TensorFlow and writes a TorchScript file for pnnx.
# Usage: python export_dct.py cartoon_bg.pb out.pt
import sys
import numpy as np
import torch
import torch.nn as nn
import torch.nn.functional as F

def read_graph(path):
    import tensorflow as tf
    from tensorflow.python.framework import tensor_util
    g = tf.compat.v1.GraphDef()
    with open(path, "rb") as f:
        g.ParseFromString(f.read())
    consts = {n.name: tensor_util.MakeNdarray(n.attr["value"].tensor) for n in g.node if n.op == "Const"}
    return g, consts

CONVS = ["Conv", "Conv_1", "Conv_2", "Conv_3", "Conv_4"] + [f"block_{i}/conv{j}" for i in range(4) for j in (1, 2)] + \
        ["Conv_5", "Conv_6", "Conv_7", "Conv_8", "Conv_9"]

class Generator(nn.Module):
    """The generator as TensorFlow runs it: 'SAME' padding (one row and column after, for the
    stride-2 convolutions) and the legacy 2x bilinear resize (no half-pixel centres)."""
    def __init__(self, consts):
        super().__init__()
        self.convs = nn.ModuleDict()
        for name in CONVS:
            w = consts[f"generator/{name}/weights"]
            b = consts[f"generator/{name}/biases"]
            kh, kw, ci, co = w.shape
            c = nn.Conv2d(ci, co, kh, padding=0)
            c.weight.data = torch.from_numpy(np.ascontiguousarray(w.transpose(3, 2, 0, 1))).float()
            c.bias.data = torch.from_numpy(b).float()
            self.convs[name.replace("/", "_")] = c
        k = torch.tensor([0.5, 1.0, 0.5])
        self.register_buffer("up", torch.outer(k, k).view(1, 1, 3, 3))

    def conv(self, name, x, stride=1):
        c = self.convs[name]
        k = c.kernel_size[0]
        if stride == 1:
            x = F.pad(x, (k // 2,) * 4)
            return c(x)
        x = F.pad(x, (0, 1, 0, 1))
        return F.conv2d(x, c.weight, c.bias, stride=2)

    def up2(self, x):
        ch = x.shape[1]
        h, w = x.shape[2], x.shape[3]
        x = F.pad(x, (0, 1, 0, 1), mode="replicate")
        y = F.conv_transpose2d(x, self.up.expand(ch, 1, 3, 3), stride=2, padding=1, groups=ch)
        return y[:, :, : 2 * h, : 2 * w]

    def forward(self, x):
        a = lambda t: F.leaky_relu(t, 0.2)
        x0 = a(self.conv("Conv", x))
        x1 = a(self.conv("Conv_1", x0, 2))
        x1 = a(self.conv("Conv_2", x1))
        x2 = a(self.conv("Conv_3", x1, 2))
        x2 = a(self.conv("Conv_4", x2))
        for i in range(4):
            y = a(self.conv(f"block_{i}_conv1", x2))
            x2 = self.conv(f"block_{i}_conv2", y) + x2
        x2 = a(self.conv("Conv_5", x2))
        x3 = self.up2(x2) + x1
        x3 = a(self.conv("Conv_6", x3))
        x3 = a(self.conv("Conv_7", x3))
        x4 = self.up2(x3) + x0
        x4 = a(self.conv("Conv_8", x4))
        return self.conv("Conv_9", x4)

def box(x):
    return F.avg_pool2d(F.pad(x, (1, 1, 1, 1)), 3, 1) * 9 / F.avg_pool2d(F.pad(torch.ones_like(x[:, :1]), (1, 1, 1, 1)), 3, 1) / 9

def guided(x, y, eps=5e-3):
    """The guided filter at the end of the graph (radius 1): what the app does in C++."""
    n = box(torch.ones_like(x[:, :1]))
    mx, my = box(x), box(y)
    cov = box(x * y) - mx * my
    var = box(x * x) - mx * mx
    A = cov / (var + eps)
    b = my - A * mx
    return box(A) * x + box(b)

if __name__ == "__main__":
    pb, out = sys.argv[1], sys.argv[2]
    g, consts = read_graph(pb)
    for k in ("depthwise/filter_in", "depthwise_1/filter_in"):
        assert np.allclose(consts[k], consts[k].ravel()[0]), k
    assert abs(float(consts["add/y"]) - 5e-3) < 1e-9
    net = Generator(consts).eval()
    import tensorflow as tf
    rng = np.random.default_rng(1)
    img = np.clip(rng.normal(128, 60, (1, 96, 144, 3)).cumsum(1) / 8 % 256, 0, 255).astype(np.float32)
    with tf.Graph().as_default() as tg:
        tf.import_graph_def(g, name="m")
        with tf.compat.v1.Session(graph=tg) as s:
            ref = s.run("m/output_image:0", {"m/input_image:0": img[0]})
            raw = s.run("m/generator/Conv_9/BiasAdd:0", {"m/input_image:0": img[0]})
    x = torch.from_numpy(img).permute(0, 3, 1, 2) / 127.5 - 1
    with torch.no_grad():
        y = net(x)
        d = (y.permute(0, 2, 3, 1).numpy()[0] - raw).__abs__().max()
        o = ((guided(x, y).clamp(-0.999999, 0.999999) + 1) * 127.5).permute(0, 2, 3, 1).numpy()[0]
    print("generator max diff", d, "| final max diff (levels)", np.abs(o - ref.astype(np.float32)).max())
    import pnnx
    # Two input sizes, so the description works for any size that is a multiple of 4.
    pnnx.export(net, out, (torch.zeros(1, 3, 64, 96),), (torch.zeros(1, 3, 96, 64),), fp16=True)
