#!/usr/bin/env python3
"""Reproduce the pinned author sRGB Classifier in standard LiteRT ops, with three-way parity.

The architecture below follows models_x.Classifier at the source_manifest commit (Apache-2.0).
No trilinear extension, source code execution, training or fabricated weights are required.
Run in an isolated environment described by environment.lock.txt.
"""
from __future__ import annotations
import os
os.environ.setdefault('TF_CPP_MIN_LOG_LEVEL', '2')
os.environ.setdefault('CUDA_VISIBLE_DEVICES', '-1')
os.environ.setdefault('TF_NUM_INTRAOP_THREADS', '2')
os.environ.setdefault('TF_NUM_INTEROP_THREADS', '1')
from pathlib import Path
import hashlib
import json
import struct
import sys
import numpy as np
import torch
from torch import nn
import tensorflow as tf
from PIL import Image

ROOT = Path(__file__).resolve().parents[2]
HERE = Path(__file__).resolve().parent
SOURCE = HERE / 'source'
ASSETS = ROOT / 'app/src/main/assets/models/adaptive_lut'
REPORTS = ROOT / 'artifacts/adaptive-lut-conversion'


def sha(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def verify_sources() -> dict:
    manifest = json.loads((HERE / 'source_manifest.json').read_text())
    for info in manifest['files'].values():
        content = (ROOT / info['file']).read_bytes()
        assert len(content) == info['sizeBytes'] and sha(content) == info['sha256'], info['file']
    return manifest


class AuthorClassifier(nn.Module):
    def __init__(self):
        super().__init__()
        layers = [nn.Upsample(size=(256, 256), mode='bilinear'),
                  nn.Conv2d(3, 16, 3, stride=2, padding=1), nn.LeakyReLU(.2),
                  nn.InstanceNorm2d(16, affine=True)]
        for cin, cout, norm in [(16, 32, True), (32, 64, True), (64, 128, True), (128, 128, False)]:
            layers += [nn.Conv2d(cin, cout, 3, stride=2, padding=1), nn.LeakyReLU(.2)]
            if norm:
                layers += [nn.InstanceNorm2d(cout, affine=True)]
        layers += [nn.Dropout(.5), nn.Conv2d(128, 3, 8, padding=0)]
        self.model = nn.Sequential(*layers)

    def forward(self, image):
        return self.model(image).reshape(1, 3)


class StandardOpClassifier(tf.Module):
    def __init__(self, weights):
        super().__init__()
        self.convs = []
        for index in [1, 4, 7, 10, 13, 16]:
            kernel = weights[f'model.{index}.weight'].numpy().transpose(2, 3, 1, 0).copy()
            bias = weights[f'model.{index}.bias'].numpy()
            self.convs.append((tf.constant(kernel), tf.constant(bias)))
        self.norms = []
        for index in [3, 6, 9, 12]:
            self.norms.append((tf.constant(weights[f'model.{index}.weight'].numpy().reshape(1, 1, 1, -1)),
                               tf.constant(weights[f'model.{index}.bias'].numpy().reshape(1, 1, 1, -1))))

    @tf.function(input_signature=[tf.TensorSpec([1, 256, 256, 3], tf.float32, name='rgb')])
    def serve(self, rgb):
        x = rgb
        for index in range(5):
            kernel, bias = self.convs[index]
            # Torch padding=1 pads BOTH sides. TF SAME at even stride-2 input would shift sampling.
            x = tf.pad(x, [[0, 0], [1, 1], [1, 1], [0, 0]])
            x = tf.nn.bias_add(tf.nn.conv2d(x, kernel, [1, 2, 2, 1], 'VALID'), bias)
            x = tf.nn.leaky_relu(x, alpha=.2)
            if index < 4:
                mean = tf.reduce_mean(x, axis=[1, 2], keepdims=True)
                variance = tf.reduce_mean(tf.square(x - mean), axis=[1, 2], keepdims=True)
                gamma, beta = self.norms[index]
                x = (x - mean) * tf.math.rsqrt(variance + 1e-5) * gamma + beta
        kernel, bias = self.convs[5]
        x = tf.nn.bias_add(tf.nn.conv2d(x, kernel, [1, 1, 1, 1], 'VALID'), bias)
        return {'weights': tf.reshape(x, [1, 3])}


def fixtures():
    y, x = np.mgrid[0:256, 0:256]
    chart = np.stack([x, y, (x * 17 + y * 23) % 256], axis=-1).astype(np.uint8)
    yield 'rgb_chart', chart, True
    for value in [0, 64, 128, 192, 255]:
        yield f'gray_{value}', np.full((256, 256, 3), value, np.uint8), False
    for seed in range(6):
        yield f'random_{seed}', np.random.default_rng(seed).integers(0, 256, (256, 256, 3), dtype=np.uint8), True
    path = ROOT / 'app/src/androidTest/assets/runtime/grace_hopper.jpg'
    yield 'public_domain_grace_hopper', np.asarray(Image.open(path).convert('RGB').resize((256, 256), Image.Resampling.BILINEAR)), True



def lut_reference(arrays, weights):
    combined = np.clip(weights[0] * arrays[0] + weights[1] * arrays[1] + weights[2] * arrays[2], 0, 1)
    packed = np.floor(combined * 255 + .5).astype(np.int32)
    result = []
    for rgb in [(0, 0, 0), (255, 255, 255), (255, 0, 0), (0, 255, 0), (0, 0, 255),
                (210, 145, 105), (25, 80, 190), (50, 160, 70), (127, 127, 127)]:
        location = np.asarray(rgb, np.float32) * (32 / 255)
        lo = location.astype(np.int32); hi = np.minimum(lo + 1, 32); f = location - lo
        value = np.zeros(3, np.float32)
        for ri in range(2):
            for gi in range(2):
                for bi in range(2):
                    index = (hi[0] if ri else lo[0], hi[1] if gi else lo[1], hi[2] if bi else lo[2])
                    weight = (f[0] if ri else 1-f[0]) * (f[1] if gi else 1-f[1]) * (f[2] if bi else 1-f[2])
                    value += packed[index] * weight
        output = np.floor(value + .5).astype(int).clip(0, 255)
        result.append({'inputRgb': list(rgb), 'outputRgb': output.tolist()})
    return result


def main():
    manifest = verify_sources()
    ASSETS.mkdir(parents=True, exist_ok=True)
    REPORTS.mkdir(parents=True, exist_ok=True)
    torch.set_num_threads(2)
    state = torch.load(SOURCE / 'classifier.pth', weights_only=True, map_location='cpu')
    author = AuthorClassifier().eval()
    author.load_state_dict(state, strict=True)
    standard = StandardOpClassifier(state)
    converter = tf.lite.TFLiteConverter.from_concrete_functions([standard.serve.get_concrete_function()], standard)
    converter.target_spec.supported_ops = [tf.lite.OpsSet.TFLITE_BUILTINS]
    model = converter.convert()
    model_path = ASSETS / 'classifier_fp32.tflite'
    model_path.write_bytes(model)
    interpreter = tf.lite.Interpreter(model_content=model, num_threads=2)
    interpreter.allocate_tensors()
    input_info = interpreter.get_input_details()[0]
    output_info = interpreter.get_output_details()[0]
    cases = []
    references = []
    for name, pixels, admitted in fixtures():
        array = pixels.astype(np.float32)[None] / 255.0
        with torch.no_grad():
            a = author(torch.from_numpy(array.transpose(0, 3, 1, 2).copy())).numpy()
        b = standard.serve(tf.constant(array))['weights'].numpy()
        interpreter.set_tensor(input_info['index'], array)
        interpreter.invoke()
        c = interpreter.get_tensor(output_info['index'])
        ab = float(np.max(np.abs(a - b))); ac = float(np.max(np.abs(a - c)))
        cases.append({'fixture': name, 'torch': a[0].tolist(), 'tensorflow': b[0].tolist(),
                      'litert': c[0].tolist(), 'maxAbsTorchVsTf': ab, 'maxAbsTorchVsLiteRt': ac, 'admittedForPrior': admitted})
        if admitted:
            assert ab < .002 and ac < .002, (name, ab, ac)
        # A compressed chart is enough for deterministic Android parity without storing a user photo.
        if name == 'rgb_chart':
            Image.fromarray(pixels).save(ASSETS / 'reference_rgb256.png')
            references.append({'imageAsset': 'models/adaptive_lut/reference_rgb256.png',
                               'pytorchWeights': a[0].tolist(), 'maximumWeightError': .002})
    bases = torch.load(SOURCE / 'LUTs.pth', weights_only=True, map_location='cpu')
    # Author tensors are [outputChannel, inputB, inputG, inputR], R fastest in its C++ kernel.
    # Export [basis, inputR, inputG, inputB, outputChannel], B-fastest nodes for our canonical HALD.
    arrays = [bases[str(i)]['LUT'].numpy().transpose(3, 2, 1, 0).copy() for i in range(3)]
    for array in arrays:
        assert array.shape == (33, 33, 33, 3) and np.isfinite(array).all()
    payload = np.stack(arrays).astype('<f4').tobytes()
    binary = b'ALUT' + struct.pack('<4I', 1, 3, 33, 3) + payload
    basis_path = ASSETS / 'basis_rgb33.f32'
    basis_path.write_bytes(binary)
    # Round-trip storage and RGB axis permutation checks across boundary/interior nodes.
    restored = np.frombuffer(binary, dtype='<f4', offset=20).reshape(3, 33, 33, 33, 3)
    for k in range(3):
        original = bases[str(k)]['LUT'].numpy()
        for r, g, b in [(0, 0, 0), (32, 0, 0), (0, 32, 0), (0, 0, 32), (3, 17, 25), (32, 32, 32)]:
            np.testing.assert_array_equal(restored[k, r, g, b], original[:, b, g, r])
    ops = [op['op_name'] for op in interpreter._get_ops_details() if op['op_name'] != 'DELEGATE']
    assert not any(op.startswith('Flex') or op == 'CUSTOM' for op in ops), ops
    report = {'upstreamRepository': manifest['repository'], 'upstreamCommit': manifest['commit'], 'license': 'Apache-2.0',
              'sourceWeightSha256': {name: manifest['files'][name]['sha256'] for name in ['pretrained_models/sRGB/classifier.pth', 'pretrained_models/sRGB/LUTs.pth']},
              'frameworks': {'torch': torch.__version__, 'tensorflow': tf.__version__, 'numpy': np.__version__},
              'input': {'shape': [1, 256, 256, 3], 'layout': 'NHWC', 'dtype': 'float32',
                        'range': [0, 1], 'resize': 'full image bilinear to 256x256; no normalization'},
              'output': {'shape': output_info['shape'].tolist(), 'meaning': '3 unconstrained basis coefficients; no softmax'},
              'parameters': sum(p.numel() for p in author.parameters()), 'operators': ops, 'operatorCount': len(ops),
              'operatorHistogram': {name: ops.count(name) for name in sorted(set(ops))},
              'modelSha256': sha(model), 'modelBytes': len(model), 'basisSha256': sha(binary), 'basisBytes': len(binary),
              'basisLayout': 'ALUT + little endian uint32(version=1,bases=3,size=33,channels=3), then f32[basis,R,G,B,channel]',
              'cases': cases, 'maxAbsTorchVsLiteRt': max(c['maxAbsTorchVsLiteRt'] for c in cases),
              'formalCasesPassed': all(c['maxAbsTorchVsTf'] < .002 and c['maxAbsTorchVsLiteRt'] < .002 for c in cases if c['admittedForPrior']),
              'formalMaxAbsTorchVsLiteRt': max(c['maxAbsTorchVsLiteRt'] for c in cases if c['admittedForPrior']),
              'degenerateInputPolicy': 'Uniform grayscale fixtures are diagnostic only; reject nearly black/flat camera inputs before prior ranking because chained InstanceNorm amplifies backend rounding.',
              'scope': 'numerical conversion only; scene quality and device acceleration require separate validation'}
    (REPORTS / 'conversion_report.json').write_text(json.dumps(report, indent=2) + '\n')
    (ASSETS / 'manifest.json').write_text(json.dumps({key: value for key, value in report.items() if key not in ['cases', 'operators']}, indent=2) + '\n')
    for reference in references:
        reference['lutSamples'] = lut_reference(arrays, np.asarray(reference['pytorchWeights'], np.float32))
    (ASSETS / 'parity_reference.json').write_text(json.dumps({'fixtures': references}, indent=2) + '\n')
    print(json.dumps({key: report[key] for key in ['modelSha256', 'modelBytes', 'basisSha256', 'basisBytes', 'parameters', 'operatorCount', 'maxAbsTorchVsLiteRt']}, indent=2))


if __name__ == '__main__':
    main()
