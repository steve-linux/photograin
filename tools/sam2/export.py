# SPDX-License-Identifier: GPL-3.0-or-later
"""Traces SAM 2.1 (tiny or small) for ncnn: the image encoder and the mask decoder, plus the
small weights that turn taps into the decoder's input (sam2_<size>_prompt.bin). See convert.sh.

Usage: python3 export.py tiny|small

The model code of SAM 2 is used as published; the functions below replace a few of its methods
for the export only, with the same arithmetic in at most four dimensions, which ncnn needs.
"""
import sys

import numpy as np
import torch
import torch.nn.functional as F

sys.path.insert(0, "sam2")
from sam2.build_sam import build_sam2  # noqa: E402
from sam2.modeling.backbones import hieradet  # noqa: E402
from sam2.modeling.sam import transformer  # noqa: E402

SIZE = 1024


def attention(q, k, v):
    """Scaled dot-product attention as plain products and a softmax: the app's ncnn runs its SDPA
    layer wrongly with several threads for some shapes (it crashed on SAM 2's), and this is the
    form MobileSAM's attention takes, proven there."""
    return torch.softmax((q * q.shape[-1] ** -0.5) @ k.transpose(-2, -1), dim=-1) @ v


def linear(layer, x):
    """[layer] on the last dimension of [x], through 2D: ncnn's InnerProduct flattens more."""
    shape = x.shape
    return layer(x.reshape(-1, shape[-1])).reshape(*shape[:-1], -1)


def attention_forward(self, x):
    """MultiScaleAttention.forward on windows [nW, H, W, C], with the heads folded into the
    batch so that every attention is 3D."""
    nW, H, W, C = x.shape
    d = self.dim_out
    heads = self.num_heads
    qkv = linear(self.qkv, x).reshape(nW, H * W, 3 * d)
    q, k, v = qkv[:, :, :d], qkv[:, :, d:2 * d], qkv[:, :, 2 * d:]
    if self.q_pool:
        # Windows and channels folded together: ncnn pools 3D blobs, not 4D ones.
        q = self.q_pool(q.reshape(nW, H, W, d).permute(0, 3, 1, 2).reshape(nW * d, H, W))
        H, W = int(q.shape[1]), int(q.shape[2])
        q = q.reshape(nW, d, H * W).permute(0, 2, 1)

    def split(t):
        n = t.shape[1]
        return t.reshape(nW, n, heads, d // heads).permute(0, 2, 1, 3).reshape(nW * heads, n, d // heads)

    x = attention(split(q), split(k), split(v))
    x = x.reshape(nW, heads, H * W, d // heads).permute(0, 2, 1, 3).reshape(nW, H, W, d)
    return linear(self.proj, x)


def window_partition(x, ws):
    _, H, W, C = x.shape
    ph, pw = (ws - H % ws) % ws, (ws - W % ws) % ws
    if ph or pw:
        x = F.pad(x, (0, 0, 0, pw, 0, ph))
    Hp, Wp = H + ph, W + pw
    x = x.reshape(Hp // ws, ws, Wp // ws, ws * C).permute(0, 2, 1, 3).reshape(-1, ws, ws, C)
    return x, (Hp, Wp)


def window_unpartition(x, ws, pad_hw, hw):
    Hp, Wp = pad_hw
    H, W = hw
    C = x.shape[-1]
    x = x.reshape(Hp // ws, Wp // ws, ws, ws * C).permute(0, 2, 1, 3).reshape(1, Hp, Wp, C)
    if Hp > H or Wp > W:
        x = x[:, :H, :W, :]
    return x


def block_forward(self, x):
    """MultiScaleBlock.forward with the batch of 1 the export uses."""
    shortcut = x
    x = self.norm1(x)
    if self.dim != self.dim_out:
        shortcut = hieradet.do_pool(linear(self.proj, x), self.pool)
    ws = self.window_size
    H, W = int(x.shape[1]), int(x.shape[2])
    if ws > 0:
        x, pad_hw = window_partition(x, ws)
    x = self.attn(x)
    if self.q_stride:
        ws = self.window_size // self.q_stride[0]
        H, W = int(shortcut.shape[1]), int(shortcut.shape[2])
        pad_hw = (H + (ws - H % ws) % ws, W + (ws - W % ws) % ws)
    if self.window_size > 0:
        x = window_unpartition(x, ws, pad_hw, (H, W))
    x = shortcut + x
    y = self.norm2(x)
    for i, layer in enumerate(self.mlp.layers):
        y = linear(layer, y)
        if i < self.mlp.num_layers - 1:
            y = self.mlp.act(y)
    return x + y


def decoder_attention_forward(self, q, k, v):
    """transformer.Attention.forward with the attention above."""
    q = self._separate_heads(self.q_proj(q), self.num_heads)
    k = self._separate_heads(self.k_proj(k), self.num_heads)
    v = self._separate_heads(self.v_proj(v), self.num_heads)
    return self.out_proj(self._recombine_heads(attention(q, k, v)))


hieradet.MultiScaleAttention.forward = attention_forward
transformer.Attention.forward = decoder_attention_forward
hieradet.MultiScaleBlock.forward = block_forward


class Encoder(torch.nn.Module):
    """The photo (1024 square, normalized) in; the image embedding with the "no memory"
    embedding added (256 x 64 x 64) and the two finer feature maps of the decoder
    (32 x 256 x 256 and 64 x 128 x 128) out, as SAM2ImagePredictor.set_image makes them."""

    def __init__(self, sam):
        super().__init__()
        enc = sam.image_encoder
        self.trunk, self.neck = enc.trunk, enc.neck
        self.conv_s0 = sam.sam_mask_decoder.conv_s0
        self.conv_s1 = sam.sam_mask_decoder.conv_s1
        self.register_buffer("no_mem", sam.no_mem_embed.detach().reshape(1, -1, 1, 1).clone())
        # The windowed position embedding depends only on the size: a constant.
        with torch.no_grad():
            self.register_buffer("pos", self.trunk._get_pos_embed((SIZE // 4, SIZE // 4)).clone())

    def forward(self, x):
        t = self.trunk
        x = t.patch_embed(x) + self.pos
        feats = []
        for i, blk in enumerate(t.blocks):
            x = blk(x)
            if i in t.stage_ends:
                feats.append(x.permute(0, 3, 1, 2))
        # FpnNeck.forward without the position encodings, which the image predictor ignores.
        neck = self.neck
        n = len(neck.convs) - 1
        out = [None] * (n + 1)
        prev = None
        for i in range(n, -1, -1):
            lateral = neck.convs[n - i](feats[i])
            if i in neck.fpn_top_down_levels and prev is not None:
                prev = lateral + F.interpolate(prev, scale_factor=2.0, mode="nearest")
            else:
                prev = lateral
            out[i] = prev
        return out[2] + self.no_mem, self.conv_s0(out[0]), self.conv_s1(out[1])


class Decoder(torch.nn.Module):
    """The mask decoder without a mask prompt: image embedding, tap tokens, position encoding
    and the two finer feature maps in, the four masks (256 x 256) and their scores out."""

    def __init__(self, sam):
        super().__init__()
        self.d = sam.sam_mask_decoder
        self.register_buffer("dense", sam.sam_prompt_encoder.no_mask_embed.weight.detach().reshape(1, -1, 1, 1).clone())

    def forward(self, emb, sparse, pe, s0, s1):
        d = self.d
        tokens = torch.cat([d.obj_score_token.weight, d.iou_token.weight, d.mask_tokens.weight], dim=0).unsqueeze(0)
        tokens = torch.cat((tokens, sparse), dim=1)
        hs, src = d.transformer(emb + self.dense, pe, tokens)
        mask_tokens = hs[:, 2:2 + d.num_mask_tokens, :]
        src = src.transpose(1, 2).reshape(1, 256, 64, 64)
        dc1, ln1, act1, dc2, act2 = d.output_upscaling
        up = act1(ln1(dc1(src) + s1))
        up = act2(dc2(up) + s0)
        hyper = torch.stack([d.output_hypernetworks_mlps[i](mask_tokens[:, i, :]) for i in range(d.num_mask_tokens)], dim=1)
        masks = (hyper @ up.reshape(1, 32, 256 * 256)).reshape(1, -1, 256, 256)
        return masks, d.iou_prediction_head(hs[:, 1, :])


if __name__ == "__main__":
    size = sys.argv[1]
    config = {"tiny": "t", "small": "s"}[size]
    sam = build_sam2(f"configs/sam2.1/sam2.1_hiera_{config}.yaml", f"sam2.1_hiera_{size}.pt", device="cpu").eval()
    with torch.no_grad():
        image = torch.randn(1, 3, SIZE, SIZE)
        enc = Encoder(sam).eval()
        torch.jit.trace(enc, image).save(f"sam2_{size}_encoder.pt")
        emb, s0, s1 = enc(image)
        pe = sam.sam_prompt_encoder
        torch.jit.trace(Decoder(sam).eval(), (emb, torch.randn(1, 2, 256), pe.get_dense_pe(), s0, s1)).save(f"sam2_{size}_decoder.pt")
        # As for MobileSAM: the position encoding's frequencies (2 x 128), then the embeddings of
        # a left-out tap, an included one, two box corners and no tap (5 x 256), little-endian.
        weights = [pe.pe_layer.positional_encoding_gaussian_matrix.reshape(-1)]
        weights += [pe.point_embeddings[i].weight[0] for i in range(4)] + [pe.not_a_point_embed.weight[0]]
        np.concatenate([w.numpy() for w in weights]).astype("<f4").tofile(f"sam2_{size}_prompt.bin")
