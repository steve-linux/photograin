# SPDX-License-Identifier: GPL-3.0-or-later
# Exports Depth Anything V2 Small (Apache-2.0) to TorchScript for pnnx, as Photograin runs it:
# an RGB photo squeezed to a 518 x 518 square, normalized with the ImageNet mean and deviation,
# gives a 518 x 518 map of relative inverse depth (larger is nearer). See docs/MODELS.md.
#
# Usage: python export.py <folder of depth-anything/Depth-Anything-V2-Small-hf> [out.pt]
#        python export.py --random [out.pt]   (random weights, to try the conversion only)
import sys

import torch
from transformers import DepthAnythingConfig, DepthAnythingForDepthEstimation

SIZE = 518


class Wrapper(torch.nn.Module):
    def __init__(self, model):
        super().__init__()
        self.model = model

    def forward(self, x):
        # 1 x H x W: drop the batch so ncnn gives a single channel.
        return self.model(pixel_values=x).predicted_depth


def load(source):
    if source == '--random':
        config = DepthAnythingConfig(
            backbone_config={
                'model_type': 'dinov2', 'hidden_size': 384, 'num_attention_heads': 6, 'num_hidden_layers': 12,
                'image_size': SIZE, 'patch_size': 14, 'out_indices': [3, 6, 9, 12], 'reshape_hidden_states': False,
                'layerscale_value': 1.0,
            },
            reassemble_hidden_size=384, neck_hidden_sizes=[48, 96, 192, 384], fusion_hidden_size=64,
            depth_estimation_type='relative', head_hidden_size=32,
        )
        torch.manual_seed(0)
        return DepthAnythingForDepthEstimation(config)
    return DepthAnythingForDepthEstimation.from_pretrained(source)


def main():
    source = sys.argv[1]
    out = sys.argv[2] if len(sys.argv) > 2 else 'depth.pt'
    model = Wrapper(load(source).eval())
    x = torch.rand(1, 3, SIZE, SIZE)
    with torch.no_grad():
        traced = torch.jit.trace(model, x, check_trace=False)
    traced.save(out)
    print('saved', out, tuple(model(x).shape))


if __name__ == '__main__':
    main()
