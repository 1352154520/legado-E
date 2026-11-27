"""Convert the exact upstream FSRCNN-small 2x GraphDef to ONNX.

Usage: python convert_fsrcnn.py FSRCNN-small_x2.pb fsrcnn-small-x2.onnx
The frozen graph is pinned by digest. Its five convolutions, four PReLUs,
2x pixel shuffle and final bias are emitted using NCHW layout.
"""
import hashlib
import struct
import sys
from pathlib import Path


def read_varint(data, offset):
    value = shift = 0
    while True:
        byte = data[offset]
        offset += 1
        value |= (byte & 127) << shift
        if byte < 128:
            return value, offset
        shift += 7


def fields(data):
    offset = 0
    while offset < len(data):
        tag, offset = read_varint(data, offset)
        wire = tag & 7
        if wire == 0:
            value, offset = read_varint(data, offset)
        else:
            length, offset = read_varint(data, offset) if wire == 2 else ({1: 8, 5: 4}[wire], offset)
            value = data[offset:offset + length]
            offset += length
        yield tag >> 3, value


def varint(value):
    output = bytearray()
    while value >= 128:
        output.append((value & 127) | 128)
        value >>= 7
    output.append(value)
    return bytes(output)


def integer(field, value):
    return varint(field << 3) + varint(value)


def message(field, value):
    if isinstance(value, str):
        value = value.encode("utf-8")
    return varint(field << 3 | 2) + varint(len(value)) + value


def tensor(name, dims, values):
    return (message(8, name) + integer(2, 1) +
            b"".join(integer(1, dim) for dim in dims) +
            message(9, struct.pack(f"<{len(values)}f", *values)))


def node(operation, inputs, output, attributes=b""):
    return (b"".join(message(1, name) for name in inputs) +
            message(2, output) + message(4, operation) + attributes)


def value_info(name, dims):
    shape = b"".join(message(1, integer(1, dim)) for dim in dims)
    return message(1, name) + message(2, message(1, integer(1, 1) + message(2, shape)))


def int_attribute(name, value):
    return message(5, message(1, name) + integer(20, 2) + integer(3, value))


def ints_attribute(name, values):
    return message(5, message(1, name) + integer(20, 7) +
                   b"".join(integer(8, value) for value in values))


source, destination = map(Path, sys.argv[1:])
raw = source.read_bytes()
assert hashlib.sha256(raw).hexdigest() == "429e4793d049c1ae16ddbbc322fd11c3c08831c0c20137390b4d098976a2b0d9"
weights = {}
for field, record in fields(raw):
    if field != 1:
        continue
    items = list(fields(record))
    metadata = dict(items)
    if metadata[2] != b"Const":
        continue
    name = metadata[1].decode()
    if name not in {f"{prefix}{i}" for prefix in ("f", "b", "alpha") for i in range(1, 6)}:
        continue
    for tag, attribute in items:
        if tag != 5 or dict(fields(attribute))[1] != b"value":
            continue
        value = dict(fields(dict(fields(attribute))[2]))
        proto = dict(fields(value[8]))
        dims = [dict(fields(dim))[1] for key, dim in fields(proto[2]) if key == 2]
        data = proto[4] if 4 in proto else proto[5]
        weights[name] = dims, struct.unpack(f"<{len(data) // 4}f", data)

graph = message(2, "FSRCNN-small-x2")
input_tile = 160
previous = "luma"
for i in range(1, 6):
    kernel = f"f{i}"
    (kh, kw, cin, cout), hwio = weights[kernel]
    oihw = [hwio[((y * kw + x) * cin + channel) * cout + feature]
            for feature in range(cout) for channel in range(cin)
            for y in range(kh) for x in range(kw)]
    graph += message(5, tensor(kernel, [cout, cin, kh, kw], oihw))
    inputs = [previous, kernel]
    if i < 5:
        bias = f"b{i}"
        graph += message(5, tensor(bias, *weights[bias]))
        inputs.append(bias)
    conv = f"conv{i}"
    graph += message(1, node("Conv", inputs, conv,
                             ints_attribute("pads", [kh // 2, kw // 2, kh // 2, kw // 2])))
    previous = conv
    if i < 5:
        alpha = f"alpha{i}"
        graph += message(5, tensor(alpha, [cout, 1, 1], weights[alpha][1]))
        previous = f"prelu{i}"
        graph += message(1, node("PRelu", [conv, alpha], previous))
graph += message(1, node("DepthToSpace", [previous], "shuffled", int_attribute("blocksize", 2)))
graph += message(5, tensor("b5", *weights["b5"]))
graph += message(1, node("Add", ["shuffled", "b5"], "enhanced"))
graph += message(11, value_info("luma", [1, 1, input_tile, input_tile]))
graph += message(12, value_info("enhanced", [1, 1, input_tile * 2, input_tile * 2]))
destination.write_bytes(integer(1, 8) + message(2, "Legado FSRCNN conversion") +
                        message(7, graph) + message(8, integer(2, 13)))
print(hashlib.sha256(destination.read_bytes()).hexdigest())
