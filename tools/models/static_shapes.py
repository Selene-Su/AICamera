#!/usr/bin/env python3
"""Audit/fix TFLite dynamic shape signatures against the graph's existing concrete shapes.

Only signed int32 entries in Tensor.shape_signature may change. Tensor.shape,
operators, constants, weights and metadata buffers remain byte-for-byte unchanged.
Uses the public TFLite schema Tensor field numbers, no TensorFlow dependency.
"""
import argparse
import hashlib
import json
import pathlib
import struct


class Model:
    def __init__(self, data):
        self.data = data
        assert data[4:8] == b'TFL3', 'Expected a TFLite v3 flatbuffer'
        self.root = self.u32(0)

    def u32(self, offset):
        return struct.unpack_from('<I', self.data, offset)[0]

    def i32(self, offset):
        return struct.unpack_from('<i', self.data, offset)[0]

    def field(self, table, slot):
        vtable = table - self.i32(table)
        size = struct.unpack_from('<H', self.data, vtable)[0]
        entry = vtable + 4 + slot * 2
        value = struct.unpack_from('<H', self.data, entry)[0] if entry < vtable + size else 0
        return table + value if value else 0

    def pointer(self, field):
        return field + self.u32(field)

    def vector(self, table, slot):
        field = self.field(table, slot)
        if not field:
            return []
        vector = self.pointer(field)
        return [vector + 4 + index * 4 for index in range(self.u32(vector))]

    def string(self, table, slot):
        field = self.field(table, slot)
        if not field:
            return ''
        vector = self.pointer(field)
        return self.data[vector + 4:vector + 4 + self.u32(vector)].decode()

    def tensors(self):
        for subgraph_index, subgraph in enumerate(self.vector(self.root, 2)):
            table = self.pointer(subgraph)
            inputs = {self.i32(index) for index in self.vector(table, 1)}
            outputs = {self.i32(index) for index in self.vector(table, 2)}
            for index, tensor in enumerate(self.vector(table, 0)):
                tensor = self.pointer(tensor)
                positions = self.vector(tensor, 7)
                yield {
                    'subgraph': subgraph_index,
                    'tensor': index,
                    'name': self.string(tensor, 3),
                    'shape': [self.i32(p) for p in self.vector(tensor, 0)],
                    'shapeSignature': [self.i32(p) for p in positions],
                    'signaturePositions': positions,
                    'input': index in inputs,
                    'output': index in outputs,
                }

    def buffer_checksums(self):
        result = []
        for item in self.vector(self.root, 4):
            table = self.pointer(item)
            field = self.field(table, 0)
            if field:
                start = self.pointer(field)
                data = self.data[start + 4:start + 4 + self.u32(start)]
            else:
                data = b''
            result.append({'bytes': len(data), 'sha256': hashlib.sha256(data).hexdigest()})
        return result


def audit(path, output=None):
    before_bytes = pathlib.Path(path).read_bytes()
    before = Model(before_bytes)
    changed = bytearray(before_bytes)
    edits = []
    dynamic = []
    contracts = []
    for tensor in before.tensors():
        if tensor['input'] or tensor['output']:
            contracts.append({key: value for key, value in tensor.items() if key != 'signaturePositions'})
        signature = tensor['shapeSignature']
        if not any(dimension < 0 for dimension in signature):
            continue
        dynamic.append({key: value for key, value in tensor.items() if key != 'signaturePositions'})
        if output is None:
            continue
        assert len(signature) == len(tensor['shape']), f'Cannot resolve rank: {tensor}'
        for axis, dimension in enumerate(signature):
            if dimension < 0:
                fixed = tensor['shape'][axis]
                assert fixed > 0, f'No concrete dimension exists: {tensor}'
                position = tensor['signaturePositions'][axis]
                struct.pack_into('<i', changed, position, fixed)
                edits.append({'tensor': tensor['name'], 'axis': axis, 'position': position,
                              'before': dimension, 'after': fixed})
    report = {
        'input': str(path),
        'originalSha256': hashlib.sha256(before_bytes).hexdigest(),
        'contracts': contracts,
        'dynamicSignatureTensors': len(dynamic),
        'dynamicTensors': dynamic,
        'edits': edits,
    }
    if output is not None:
        after_bytes = bytes(changed)
        after = Model(after_bytes)
        assert before.buffer_checksums() == after.buffer_checksums(), 'A constant/weight/metadata buffer changed'
        allowed = {edit['position'] + offset for edit in edits for offset in range(4)}
        assert all(a == b or index in allowed for index, (a, b) in enumerate(zip(before_bytes, after_bytes)))
        assert len(before_bytes) == len(after_bytes)
        assert not any(d < 0 for tensor in after.tensors() for d in tensor['shapeSignature'])
        pathlib.Path(output).write_bytes(after_bytes)
        report.update({
            'output': str(output),
            'staticSha256': hashlib.sha256(after_bytes).hexdigest(),
            'bufferCount': len(before.buffer_checksums()),
            'allBuffersIdentical': True,
            'onlyShapeSignatureIntegersChanged': True,
            'bufferChecksums': before.buffer_checksums(),
        })
    return report


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('input')
    parser.add_argument('--output')
    parser.add_argument('--report')
    arguments = parser.parse_args()
    result = audit(arguments.input, arguments.output)
    encoded = json.dumps(result, indent=2, ensure_ascii=False) + '\n'
    if arguments.report:
        pathlib.Path(arguments.report).write_text(encoded)
    else:
        print(encoded)
