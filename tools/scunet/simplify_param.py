# SPDX-License-Identifier: GPL-3.0-or-later
"""Removes Reshape layers from SCUNet's ncnn description without changing what it computes.

pnnx leaves chains of Reshape (the windows of the attention go through up to three in a row)
and a Reshape to the image's shape and back around every GELU. On the GPU a Reshape that moves
the values across ncnn's packs of 4 costs a copy, up to 27 ms each on a Galaxy A52s. Here:
- a GELU that follows a Reshape is moved before it (it works value by value, in any shape);
- a Reshape whose input comes from another Reshape reads that one's input instead (a Reshape
  keeps the order of the values, so only the last shape matters);
- a Reshape to the shape its input already has is left out.
Only layers without weights are touched, so the .bin of the pack stays as it is.

Usage: python3 simplify_param.py in.param out.param
"""
import sys

ELEMENTWISE = {"GELU"}


def parse(path):
    with open(path) as f:
        lines = f.read().split("\n")
    assert lines[0].strip() == "7767517"
    layers = []
    for line in lines[2:]:
        if not line.strip():
            continue
        parts = line.split()
        nb, nt = int(parts[2]), int(parts[3])
        layers.append({
            "type": parts[0], "name": parts[1],
            "bottoms": parts[4:4 + nb], "tops": parts[4 + nb:4 + nb + nt],
            "params": parts[4 + nb + nt:],
        })
    return layers


def params(layer):
    return dict(p.split("=", 1) for p in layer["params"])


def shape_of_reshape(layer):
    p = params(layer)
    return tuple(int(p.get(k, "-233")) for k in ("0", "1", "11", "2"))


def simplify(layers):
    # Which layer makes each blob, and which layers read it.
    def index():
        producer, consumers = {}, {}
        for layer in layers:
            for t in layer["tops"]:
                producer[t] = layer
            for b in layer["bottoms"]:
                consumers.setdefault(b, []).append(layer)
        return producer, consumers

    changed = True
    while changed:
        changed = False
        producer, consumers = index()
        for i, layer in enumerate(layers):
            if layer["type"] not in ELEMENTWISE or len(layer["bottoms"]) != 1:
                continue
            r = producer.get(layer["bottoms"][0])
            if r is None or r["type"] != "Reshape" or len(consumers[r["tops"][0]]) != 1:
                continue
            # in -> Reshape -> x -> GELU -> out  becomes  in -> GELU -> x -> Reshape -> out
            src, mid, out = r["bottoms"][0], r["tops"][0], layer["tops"][0]
            layer["bottoms"], layer["tops"] = [src], [mid]
            r["bottoms"], r["tops"] = [mid], [out]
            j = layers.index(r)
            layers[j], layers[i] = layers[i], layers[j]
            changed = True
            break
        if changed:
            continue
        for layer in layers:
            if layer["type"] != "Reshape":
                continue
            r = producer.get(layer["bottoms"][0])
            if r is None or r["type"] != "Reshape" or len(consumers[r["tops"][0]]) != 1:
                continue
            layer["bottoms"] = list(r["bottoms"])
            layers.remove(r)
            changed = True
            break
    # Shapes as far as they are known: a Gemm gives N x M, a Reshape its own shape, GELU keeps it.
    shapes = {}
    for layer in layers:
        p = params(layer)
        if layer["type"] == "Gemm" and p.get("14", "0") == "0" and p.get("11", "0") == "0":
            shapes[layer["tops"][0]] = (int(p["8"]), int(p["7"]), -233, -233)
        elif layer["type"] == "Reshape":
            shapes[layer["tops"][0]] = shape_of_reshape(layer)
        elif layer["type"] in ELEMENTWISE and layer["bottoms"][0] in shapes:
            shapes[layer["tops"][0]] = shapes[layer["bottoms"][0]]
    removed = True
    while removed:
        removed = False
        for layer in layers:
            if layer["type"] == "Reshape" and shapes.get(layer["bottoms"][0]) == shape_of_reshape(layer):
                old, new = layer["tops"][0], layer["bottoms"][0]
                layers.remove(layer)
                for other in layers:
                    other["bottoms"] = [new if b == old else b for b in other["bottoms"]]
                removed = True
                break
    return layers


def write(layers, path):
    blobs = set()
    for layer in layers:
        blobs.update(layer["bottoms"])
        blobs.update(layer["tops"])
    with open(path, "w") as f:
        f.write("7767517\n%d %d\n" % (len(layers), len(blobs)))
        for layer in layers:
            f.write("%-24s %-24s %d %d %s\n" % (
                layer["type"], layer["name"], len(layer["bottoms"]), len(layer["tops"]),
                " ".join(layer["bottoms"] + layer["tops"] + layer["params"])))


if __name__ == "__main__":
    layers = parse(sys.argv[1])
    before = sum(l["type"] == "Reshape" for l in layers)
    layers = simplify(layers)
    after = sum(l["type"] == "Reshape" for l in layers)
    write(layers, sys.argv[2])
    print(f"Reshape layers: {before} -> {after}")
