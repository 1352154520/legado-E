"""Convert the upstream Real-ESRGAN v0.2.5.0 animevideov3 x2 ncnn weights to ONNX."""

import hashlib
from pathlib import Path
import sys

import numpy as np
import onnx
from onnx import TensorProto, helper, numpy_helper


weights = Path(sys.argv[1]).read_bytes()
assert hashlib.sha256(weights).hexdigest() == "548a36f9c3f4ab8da56cd3b13badf23968bee207b396dad14d04b830e5f2ab2d"
offset = 0
nodes = []
initializers = []


def read(shape, dtype):
    global offset
    array = np.frombuffer(weights, dtype=dtype, count=int(np.prod(shape)), offset=offset)
    offset += array.nbytes
    return array.reshape(shape).astype(np.float32)


def initializer(name, array):
    initializers.append(numpy_helper.from_array(array, name))
    return name


layer = "input"
for index in range(18):
    inputs = 3 if index == 0 else 64
    outputs = 48 if index == 17 else 64
    assert weights[offset:offset + 4] == b"\x47\x6b\x30\x01"
    offset += 4
    kernel = read((outputs, inputs, 3, 3), "<f2")
    bias = read((outputs,), "<f4")
    if index == 17:
        # The ncnn graph averages each 2x2 block after 4x pixel shuffle.
        # Fold that linear average into the last convolution to avoid the 4x bitmap.
        kernel = kernel.reshape(3, 2, 2, 2, 2, inputs, 3, 3).mean(axis=(2, 4)).reshape(12, inputs, 3, 3)
        bias = bias.reshape(3, 2, 2, 2, 2).mean(axis=(2, 4)).reshape(12)
    conv = f"conv{index}"
    nodes.append(helper.make_node("Conv", [layer, initializer(conv + "_w", kernel),
                                          initializer(conv + "_b", bias)], [conv], pads=[1] * 4))
    layer = conv
    if index < 17:
        slope = initializer(conv + "_slope", read((64, 1, 1), "<f4"))
        layer = f"relu{index}"
        nodes.append(helper.make_node("PRelu", [conv, slope], [layer]))

assert offset == len(weights)
nodes.append(helper.make_node("DepthToSpace", [layer], ["detail"], blocksize=2, mode="CRD"))
scales = initializer("scales", np.array([1, 1, 2, 2], dtype=np.float32))
nodes.append(helper.make_node("Resize", ["input", "", scales], ["base"], mode="nearest",
                              coordinate_transformation_mode="asymmetric", nearest_mode="floor"))
nodes.append(helper.make_node("Add", ["base", "detail"], ["output"]))
graph = helper.make_graph(nodes, "realesr-animevideov3-x2", [
    helper.make_tensor_value_info("input", TensorProto.FLOAT, [1, 3, 160, 160])
], [helper.make_tensor_value_info("output", TensorProto.FLOAT, [1, 3, 320, 320])], initializers)
model = helper.make_model(graph, ir_version=8, opset_imports=[helper.make_opsetid("", 13)])
onnx.checker.check_model(model)
onnx.save(model, sys.argv[2])
