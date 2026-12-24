# SPDX-License-Identifier: GPL-3.0-or-later
"""Reads concepts.tsv: the concepts of the content search, with the words that find them."""
import os

HERE = os.path.dirname(os.path.abspath(__file__))
TEMPLATES = ["a photo of {}.", "a picture of {}.", "a photo showing {}.", "{}"]


def concepts(path=os.path.join(HERE, "concepts.tsv")):
    out = []
    for line in open(path, encoding="utf-8"):
        line = line.rstrip("\n")
        if not line or line.startswith("#"):
            continue
        cols = line.split("\t") + [""] * 5
        cid, prompts, it, en, coco = cols[:5]
        out.append({
            "id": cid,
            "prompts": [p.strip() for p in prompts.split("|") if p.strip()],
            "it": [w.strip() for w in it.split(",") if w.strip()],
            "en": [w.strip() for w in en.split(",") if w.strip()],
            "coco": [int(c) for c in coco.split(",") if c.strip()],
        })
    ids = [c["id"] for c in out]
    assert len(ids) == len(set(ids)), "repeated concept ids"
    return out


def text_embeddings(model, tokenizer, items):
    """One unit vector per concept: the mean of its prompts in every template."""
    import torch
    rows = []
    with torch.no_grad():
        for c in items:
            texts = [t.format(p) for p in c["prompts"] for t in TEMPLATES]
            x = tokenizer(texts, padding=True, return_tensors="pt")
            e = model.get_text_features(**x)
            e = getattr(e, "pooler_output", e)
            e = torch.nn.functional.normalize(e, dim=-1).mean(0)
            rows.append(torch.nn.functional.normalize(e, dim=0).numpy())
    import numpy as np
    return np.stack(rows).astype(np.float32)
