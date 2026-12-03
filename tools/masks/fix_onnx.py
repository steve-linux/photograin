# SPDX-License-Identifier: GPL-3.0-or-later
"""Rewrites the few tf2onnx constructs pnnx cannot map to ncnn layers (see convert.sh)."""
import sys
import numpy as np
import onnx
from onnx import helper, numpy_helper, shape_inference

src, dst = sys.argv[1], sys.argv[2]
m = onnx.load(src)
g = m.graph
for t in list(g.input) + list(g.output):
    d = t.type.tensor_type.shape.dim
    if d and d[0].dim_value == 0:
        d[0].dim_value = 1
del g.value_info[:]
inits = {i.name: i for i in g.initializer}

def const(name):
    if name in inits:
        return numpy_helper.to_array(inits[name])
    for n in g.node:
        if n.op_type == "Constant" and n.output[0] == name:
            return numpy_helper.to_array(n.attribute[0].t)
    return None

added = set()
# Shapes, before any change: scales of 65/129 do not round back to whole sizes.
for n in g.node:
    if n.op_type == "Resize":
        sc = const(n.input[2]) if len(n.input) > 2 and n.input[2] else None
        if sc is not None and sc.size:
            name = n.input[2] + "_fixed"
            if name not in added:
                fixed = np.where(sc > 1, sc + 1e-5, sc).astype(np.float32)
                g.initializer.append(numpy_helper.from_array(fixed, name))
                added.add(name)
            n.input[2] = name
m = shape_inference.infer_shapes(m)
g = m.graph
shapes = {v.name: [d.dim_value for d in v.type.tensor_type.shape.dim] for v in list(g.value_info) + list(g.input) + list(g.output)}

new_nodes = []
renames = {}
# Reshapes to a leading dimension other than 1 (the window splits of the multiclass model's
# attention): ncnn has no batch, and pnnx would take that dimension for one. A leading 1 is
# added, and the transposes of those tensors shift by one axis, which gives the same result.
unbatched = set()
for n in g.node:
    for i, name in enumerate(n.input):
        n.input[i] = renames.get(name, name)
    if n.op_type == "Resize":
        ins, outs = shapes[n.input[0]], shapes[n.output[0]]
        if ins == outs:  # a resize to the same size
            renames[n.output[0]] = n.input[0]
            continue
        sizes = numpy_helper.from_array(np.array(outs, np.int64), n.output[0] + "_sizes")
        g.initializer.append(sizes)
        del n.input[1:]
        n.input.extend(["", "", sizes.name])
        keep = [a for a in n.attribute if a.name in ("coordinate_transformation_mode", "mode")]
        mode = {a.name: a.s for a in keep}
        if mode.get("mode") == b"nearest" and mode.get("coordinate_transformation_mode") == b"tf_half_pixel_for_nn":
            # For whole scale factors, which these are, the same pixels as "asymmetric".
            assert all(o % i == 0 for i, o in zip(ins[2:], outs[2:]))
            keep = [helper.make_attribute("mode", "nearest"), helper.make_attribute("coordinate_transformation_mode", "asymmetric"),
                    helper.make_attribute("nearest_mode", "floor")]
        del n.attribute[:]
        n.attribute.extend(keep)
    if n.op_type == "Reshape":
        shape = const(n.input[1])
        if shape is not None and shape[0] not in (1, -1):
            name = n.output[0] + "_batched_shape"
            g.initializer.append(numpy_helper.from_array(np.concatenate([[1], shape]).astype(np.int64), name))
            n.input[1] = name
            unbatched.add(n.output[0])
    elif n.op_type == "Transpose" and n.input[0] in unbatched:
        perm = [a.ints for a in n.attribute if a.name == "perm"][0]
        new = [0] + [p + 1 for p in perm]
        del n.attribute[:]
        n.attribute.append(helper.make_attribute("perm", new))
        unbatched.add(n.output[0])
    elif any(i in unbatched for i in n.input):
        raise SystemExit(f"{n.name} ({n.op_type}) reads a window split")
    if n.op_type == "ReduceSum" and len(n.input) > 1:
        # pnnx writes ncnn's Reduction for a single axis without the axis, which sums
        # everything: a product with a column of ones sums the same axis.
        axes = const(n.input[1])
        shape = shapes[n.input[0]]
        keep = [a.i for a in n.attribute if a.name == "keepdims"] == [1]
        if len(axes) == 1 and keep and len(shape) == 4 and int(axes[0]) % 4 == 2:
            perm = [0, 1, 3, 2]
            ones = numpy_helper.from_array(np.ones((shape[2], 1), np.float32), n.output[0] + "_ones")
            g.initializer.append(ones)
            t = n.output[0]
            new_nodes.append(helper.make_node("Transpose", [n.input[0]], [t + "_t"], perm=perm, name=n.name + "_t"))
            new_nodes.append(helper.make_node("MatMul", [t + "_t", ones.name], [t + "_s"], name=n.name + "_s"))
            new_nodes.append(helper.make_node("Transpose", [t + "_s"], [t], perm=perm, name=n.name))
            continue
    if n.op_type == "Pad":
        pads = const(n.input[1])
        rank = len(pads) // 2
        before, after = pads[:rank], pads[rank:]
        if list(before) == [0] * rank and list(after[:1]) + list(after[2:]) == [0] * (rank - 1) and after[1] > 0:
            shape = list(shapes[n.input[0]])
            shape[1] = int(after[1])
            zeros = numpy_helper.from_array(np.zeros(shape, np.float32), n.output[0] + "_zeros")
            g.initializer.append(zeros)
            new_nodes.append(helper.make_node("Concat", [n.input[0], zeros.name], [n.output[0]], axis=1, name=n.name))
            continue
    new_nodes.append(n)
for o in g.output:
    if o.name in renames:
        raise SystemExit("output renamed")
del g.node[:]
g.node.extend(new_nodes)
del g.value_info[:]
onnx.checker.check_model(m)
onnx.save(m, dst)
