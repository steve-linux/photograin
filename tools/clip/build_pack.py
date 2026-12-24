# SPDX-License-Identifier: GPL-3.0-or-later
"""Writes concepts.bin, the vocabulary of the search pack: for each concept of concepts.tsv,
its words, its CLIP text features and how it scores on photos that do not show it.

How a concept scores is measured on the 2476 photos of the first half of COCO 2017's
validation set (val-00000-of-00002 of the detection-datasets/coco parquet on Hugging Face),
shown to CLIP exactly as the app shows a photo: the middle square, shrunk to 224 with Pillow's
bicubic. Photos labelled with one of the concept's COCO categories are left out. The app finds a
concept in a photo when its score is THRESHOLD deviations above the median of those photos.

Usage: python3 build_pack.py COCO_PARQUET   (with the model's folder at ./model)
"""
import io
import os
import struct
import sys

import numpy as np
import torch
from PIL import Image
from transformers import CLIPModel, CLIPTokenizerFast

import vocabulary

# Changes whenever the concepts, their words or their features change: photos analyzed with an
# older vocabulary are analyzed again.
VERSION = 1
THRESHOLD = 3.2
MEAN = np.array([0.48145466, 0.4578275, 0.40821073], dtype=np.float32)
DEVIATION = np.array([0.26862954, 0.26130258, 0.27577711], dtype=np.float32)


def square(image):
    w, h = image.size
    s = min(w, h)
    left, top = (w - s) // 2, (h - s) // 2
    return image.crop((left, top, left + s, top + s)).resize((224, 224), Image.BICUBIC)


def coco_features(model, parquet, cache="coco_features.npz"):
    if os.path.exists(cache):
        data = np.load(cache, allow_pickle=True)
        return data["features"], list(data["labels"])
    import pyarrow.parquet as pq
    features, labels = [], []
    for batch in pq.ParquetFile(parquet).iter_batches(batch_size=32, columns=["image", "objects"]):
        rows = batch.to_pylist()
        pixels = np.stack([
            (np.asarray(square(Image.open(io.BytesIO(r["image"]["bytes"])).convert("RGB")), dtype=np.float32) / 255 - MEAN) / DEVIATION
            for r in rows
        ]).transpose(0, 3, 1, 2)
        with torch.no_grad():
            f = model.get_image_features(pixel_values=torch.from_numpy(pixels))
        features.append(torch.nn.functional.normalize(f, dim=-1).numpy())
        labels += [sorted(set(r["objects"]["category"])) for r in rows]
    features = np.concatenate(features)
    np.savez(cache, features=features, labels=np.array(labels, dtype=object))
    return features, labels


def write_utf(out, text):
    data = text.encode("utf-8")
    assert "\0" not in text and len(data) < 65536
    out.write(struct.pack(">H", len(data)) + data)


def main():
    torch.set_num_threads(os.cpu_count() or 4)
    model = CLIPModel.from_pretrained("model").eval()
    tokenizer = CLIPTokenizerFast.from_pretrained("model")
    concepts = vocabulary.concepts()
    text = vocabulary.text_embeddings(model, tokenizer, concepts)
    images, labels = coco_features(model, sys.argv[1])
    scores = images @ text.T
    with open("concepts.bin", "wb") as out:
        out.write(struct.pack(">iiiifi", 0x50474356, 1, VERSION, text.shape[1], THRESHOLD, len(concepts)))
        for j, c in enumerate(concepts):
            others = np.array([not (set(c["coco"]) & set(l)) for l in labels])
            mean, deviation = float(np.median(scores[others, j])), float(np.std(scores[others, j]))
            write_utf(out, c["id"])
            for words in (c["it"], c["en"]):
                out.write(struct.pack(">i", len(words)))
                for w in words:
                    write_utf(out, w)
            out.write(struct.pack(">ff", mean, deviation))
            out.write(text[j].astype(">f4").tobytes())
    print(f"concepts.bin: {len(concepts)} concepts, version {VERSION}")


if __name__ == "__main__":
    main()
