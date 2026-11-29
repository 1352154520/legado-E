"""Export Anime4KCPP ACNet-F8B8-HDN from the pinned upstream source."""
import re
import subprocess
import sys
from pathlib import Path

import numpy as np
import onnx
from onnx import TensorProto, helper, numpy_helper

commit = "fe187e020c8e57c6885511344a8705c292a92612"
source = subprocess.check_output(["git", "-C", sys.argv[1], "show",
    commit + ":core/internal/AC/Core/Internal/Model/Param/ACNet.p"], text=True)

def weights(kind):
    body = re.search(r"ACNet_F8B8_HDN_NHWC_" + kind + r"\[\] = \{([^}]+)", source)[1]
    return np.array([float(x.strip().rstrip("f")) for x in body.split(",") if x.strip()], dtype=np.float32)

kernels, biases, alphas = map(weights, ("kernels", "biases", "alphas"))
nodes, constants = [], []
def constant(name, value):
    constants.append(numpy_helper.from_array(np.asarray(value, dtype=np.float32), name))
    return name

def op(kind, inputs, output, **attrs):
    nodes.append(helper.make_node(kind, inputs, [output], **attrs))
    return output

# Keep the RGB input contract of the reader. The network operates on luma.
y = op("Conv", ["rgb", constant("bt601", np.array([.299,.587,.114]).reshape(1,3,1,1))], "y")
x = y
for i in range(10):
    ci, co = (1 if i == 0 else 8), (4 if i == 9 else 8)
    n = ci * co * 9
    w = kernels[:n].reshape(co, 3, 3, ci).transpose(0,3,1,2)
    x = op("Conv", [x, constant(f"w{i}", w), constant(f"b{i}", biases[:co])],
           f"conv{i}", pads=[1,1,1,1])
    kernels, biases = kernels[n:], biases[co:]
    if i < 9:
        x = op("PRelu", [x, constant(f"a{i}", alphas[:co].reshape(co,1,1))], f"act{i}")
        alphas = alphas[co:]
assert not any(a.size for a in (kernels, biases, alphas))
x = op("Add", [x,y], "residual")
x = op("DepthToSpace", [x], "upscaled", blocksize=2)
op("Clip", [x,constant("min",0),constant("max",1)], "output")
def tensor(name, channels, size):
    return helper.make_tensor_value_info(name, TensorProto.FLOAT, [1,channels,size,size])
graph = helper.make_graph(nodes, "ACNet-F8B8-HDN", [tensor("rgb",3,160)], [tensor("output",1,320)], constants)
model = helper.make_model(graph, opset_imports=[helper.make_opsetid("",13)], ir_version=8)
onnx.checker.check_model(model)
onnx.save(model, sys.argv[2])
