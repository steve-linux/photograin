# SPDX-License-Identifier: GPL-3.0-or-later
"""Traces SCUNet (real-noise PSNR weights) for ncnn on a fixed 256x256 tile. See convert.sh.

WMSA.forward is rewritten without changing its result: the windows use at most 4 dimensions
(ncnn has 4 besides the batch) and stay behind a batch of 1, the shifted-window mask is two
small constants instead of one of tens of megabytes, and the attention is
F.scaled_dot_product_attention, which pnnx turns into ncnn's SDPA layer. SDPA runs on the GPU
with Vulkan; the two MatMul per block it replaces have no Vulkan code in ncnn, so every block
sent the tile back to the CPU. SCUNet.forward loses its padding to a
multiple of 64: the app always gives it a whole tile (app/src/main/cpp/denoiser.cpp).
"""
import sys

import torch

sys.path.insert(0, ".")
import scunet_arch as sa  # noqa: E402

TILE = 256
WEIGHTS = "scunet_color_real_psnr.pth"


def shift_masks(nH, nW, p):
    """WMSA.generate_mask split into rows [nH, 1, p^4] and columns [nW, p^4], to add: -10000
    where a shifted window mixes pixels that are not neighbours (-inf in the original)."""
    s = p - p // 2
    rows = torch.zeros(nH, p, p, p, p)
    rows[-1, :s, :, s:, :] = 1
    rows[-1, s:, :, :s, :] = 1
    cols = torch.zeros(nW, p, p, p, p)
    cols[-1, :, :s, :, s:] = 1
    cols[-1, :, s:, :, :s] = 1
    return rows.reshape(nH, 1, p ** 4) * -10000.0, cols.reshape(nW, p ** 4) * -10000.0


def wmsa_forward(self, x):
    _, H, W, C = x.shape
    ws = self.window_size
    nh = self.n_heads
    hd = self.head_dim
    nH, nW = H // ws, W // ws
    shifted = self.type != "W"
    if shifted:
        x = torch.roll(x, shifts=(-(ws // 2), -(ws // 2)), dims=(1, 2))
    x = x.reshape(nH, ws, nW, ws * C).transpose(1, 2).reshape(1, nH * nW, ws * ws, C)
    qkv = self.embedding_layer(x).reshape(nH * nW, ws * ws, 3 * nh, hd).permute(2, 0, 1, 3)
    q, k, v = qkv[:nh], qkv[nh:2 * nh], qkv[2 * nh:]
    # One attention per head and window: [nh * windows, ws^2, hd], 3 dimensions as the SDPA layer
    # of ncnn wants. The relative embedding and the shift mask become its additive mask.
    mask = self.relative_embedding().unsqueeze(1)
    # Zero, but computed from the input: pnnx folds every constant expression, and a mask of
    # one value per head, window and pixel pair would weigh megabytes in the model file. As a
    # sum done while running it costs no more than the scores the attention computes anyway.
    zero = q[:, :, :1, :1] * 0.0
    mask = mask + zero
    if shifted:
        # The shift mask only covers the last row and the last column of windows: as one
        # constant per row plus one per column it takes kilobytes instead of tens of megabytes.
        rows, cols = shift_masks(nH, nW, ws)
        mask = mask.reshape(nh, nH, nW, ws ** 4) + rows + cols
    mask = mask.reshape(nh * nH * nW, ws * ws, ws * ws)
    out = torch.nn.functional.scaled_dot_product_attention(
        q.reshape(nh * nH * nW, ws * ws, hd), k.reshape(nh * nH * nW, ws * ws, hd),
        v.reshape(nh * nH * nW, ws * ws, hd), attn_mask=mask, scale=self.scale)
    out = out.reshape(nh, nH * nW, ws * ws, hd).permute(1, 2, 0, 3).reshape(1, nH * nW, ws * ws, nh * hd)
    out = self.linear(out)
    out = out.reshape(nH, nW, ws, ws * C).transpose(1, 2).reshape(1, H, W, C)
    if shifted:
        out = torch.roll(out, shifts=(ws // 2, ws // 2), dims=(1, 2))
    return out


def scunet_forward(self, x0):
    x1 = self.m_head(x0)
    x2 = self.m_down1(x1)
    x3 = self.m_down2(x2)
    x4 = self.m_down3(x3)
    x = self.m_body(x4)
    x = self.m_up3(x + x4)
    x = self.m_up2(x + x3)
    x = self.m_up1(x + x2)
    return self.m_tail(x + x1)


ORIGINAL_WMSA = sa.WMSA.forward
ORIGINAL_SCUNET = sa.SCUNet.forward


def load():
    net = sa.SCUNet(in_nc=3, config=[4, 4, 4, 4, 4, 4, 4], dim=64)
    net.load_state_dict(torch.load(WEIGHTS, map_location="cpu", weights_only=True), strict=True)
    return net.eval()


if __name__ == "__main__":
    net = load()
    torch.manual_seed(0)
    x = torch.rand(1, 3, TILE, TILE)
    with torch.no_grad():
        reference = net(x)
        sa.WMSA.forward = wmsa_forward
        sa.SCUNet.forward = scunet_forward
        rewritten = net(x)
        # The rewrite must not change the result.
        diff = (reference - rewritten).abs().max().item()
        print(f"rewritten forward differs by at most {diff:.2e}")
        assert diff < 1e-4
        torch.jit.trace(net, x).save("scunet.pt")
