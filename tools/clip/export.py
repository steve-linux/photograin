# SPDX-License-Identifier: GPL-3.0-or-later
"""Traces the image half of CLIP ViT-B/32 (LAION-2B, MIT) to clip.pt for pnnx: a 224x224 RGB
image, already normalized, in; its 512 projected features, not yet of unit length, out."""
import torch
from transformers import CLIPModel


class Visual(torch.nn.Module):
    def __init__(self, model):
        super().__init__()
        self.vision = model.vision_model
        self.projection = model.visual_projection

    def forward(self, x):
        return self.projection(self.vision(pixel_values=x).pooler_output)


model = CLIPModel.from_pretrained("model", attn_implementation="eager").eval()
visual = Visual(model).eval()
with torch.no_grad():
    traced = torch.jit.trace(visual, torch.rand(1, 3, 224, 224))
traced.save("clip.pt")
