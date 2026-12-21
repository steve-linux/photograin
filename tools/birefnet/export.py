# SPDX-License-Identifier: GPL-3.0-or-later
"""Traces BiRefNet-lite (Swin-T backbone) at 512 x 512 for ncnn, with birefnet.patch applied to
BiRefNet's code (see convert.sh): birefnet_512.pt, whose output is the mask in 0..1."""
import sys

import torch

sys.path.insert(0, "BiRefNet")
from models.birefnet import BiRefNet  # noqa: E402

SIZE = 512


class Mask(torch.nn.Module):
    """The last, finest prediction of BiRefNet through a sigmoid."""

    def __init__(self, model):
        super().__init__()
        self.model = model

    def forward(self, x):
        return torch.sigmoid(self.model(x)[-1])


model = BiRefNet(bb_pretrained=False)
model.load_state_dict(torch.load("BiRefNet-general-bb_swin_v1_tiny-epoch_232.pth", map_location="cpu", weights_only=True))
mask = Mask(model).eval()
with torch.no_grad():
    image = torch.rand(1, 3, SIZE, SIZE)
    torch.jit.trace(mask, image, check_trace=False).save(f"birefnet_{SIZE}.pt")
