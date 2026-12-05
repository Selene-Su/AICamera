# Image-Adaptive-3DLUT Android conversion

This directory reproduces the author's published sRGB enhancement classifier and three 33³ basis LUTs from commit `b491f6df64a588864739a157db271e5c848e1805` of [HuiZeng/Image-Adaptive-3DLUT](https://github.com/HuiZeng/Image-Adaptive-3DLUT/tree/b491f6df64a588864739a157db271e5c848e1805). The repository code and published weights are distributed under its Apache-2.0 license, retained in `source/LICENSE` and the app asset bundle. The source weights are real pretrained coefficients, not regenerated/random models.

`source_manifest.json` pins every source URL, byte count and SHA256. `fetch_sources.py` restores the upstream source and weights into the ignored conversion cache and verifies their bytes. Android builds use the converted assets already in the app. The paired training implementation uses FiveK `expertC` targets; the published `.pth` files do not contain a training-run manifest, so the exact training epoch is unknown. Dataset photos have independent rights. No FiveK sample photo is packaged in the app; one downloaded author example is retained only under the research artifacts directory.

## Isolated reproduction

The successful conversion used Python 3.10, CPU PyTorch `2.8.0+cpu`, TensorFlow CPU `2.20.0` and NumPy `2.2.6`. Full installed versions are in `environment.lock.txt`. No Android dependencies or global Python packages were changed.

```bash
python3 -m venv --without-pip /tmp/aicamera-adaptive-lut-venv
curl -L --fail https://bootstrap.pypa.io/get-pip.py -o /tmp/aicamera-adaptive-get-pip.py
/tmp/aicamera-adaptive-lut-venv/bin/python /tmp/aicamera-adaptive-get-pip.py
/tmp/aicamera-adaptive-lut-venv/bin/python -m pip install --extra-index-url https://download.pytorch.org/whl/cpu -r tools/adaptive_lut/environment.lock.txt
/tmp/aicamera-adaptive-lut-venv/bin/python tools/adaptive_lut/fetch_sources.py
/tmp/aicamera-adaptive-lut-venv/bin/python tools/adaptive_lut/convert.py
/tmp/aicamera-adaptive-lut-venv/bin/python tools/adaptive_lut/validate_quantization.py
```

The original classifier's internal bilinear 256×256 resize becomes an explicit caller-side resize. LiteRT accepts static NHWC `[1,256,256,3]` RGB float32 `[0,1]`; output is three unrestricted coefficients. It contains six Conv2D layers, LeakyReLU and four InstanceNorm layers. InstanceNorm is exported as standard MEAN/SQUARED_DIFFERENCE/ADD/RSQRT/SUB/MUL operations with epsilon `1e-5`, retaining affine gamma and beta. Stride-two convolutions use explicit symmetric padding; TensorFlow `SAME` would shift samples and is deliberately avoided. Dropout is disabled in evaluation. There are 270,083 parameters and 53 standard LiteRT operators, with no Flex/custom op.

`convert.py` loads author state dictionaries with strict key matching, evaluates the same tensors through PyTorch, the standard TensorFlow graph and the converted LiteRT graph, and verifies basis RGB axes. The TFLite conversion is FP32; no quantization or precision claim is implied by conversion success.

## Files and numerical evidence

| Artifact | Bytes | SHA256 |
|---|---:|---|
| Author `classifier.pth` | 1,083,261 | `bae9865395625ecae58cfe86147e521093bb1e29e7b2544e02adb238b8035021` |
| Author `LUTs.pth` | 1,294,452 | `c1bb2bc4b7239c1a7e96159f5923123ba796b1fceb0b8c3132b423ea825b821a` |
| App `classifier_fp32.tflite` | 1,089,984 | `cc015e871ee8927a134cc57eaf5ad7c2105cf7ca31be8bd0ffc190ab97b8274f` |
| App `basis_rgb33.f32` | 1,293,752 | `56bea1d629377fd8313bb993ee6a74a31d6d552a9d27ada6f350053432a8bd68` |

The eight formal fixtures are a generated RGB chart, six deterministic random RGB arrays, and the public-domain Grace Hopper portrait already used in the project's device tests. Their maximum PyTorch/LiteRT coefficient error is **0.000005245208740234375**. PyTorch/TensorFlow and PyTorch/LiteRT both pass the fixed `0.002` coefficient-error threshold for these eight fixtures.

Five constant grayscale fixtures are reported separately as degenerate diagnostics. Chained InstanceNorm amplifies reduction rounding on constant inputs: the black fixture has PyTorch/TensorFlow error `0.04670048` and PyTorch/LiteRT error `0.00419140`. This is explicitly retained in the report. Nearly black/flat camera frames must be rejected before applying a model prior; the host numerical results are not a claim that all image inputs have identical backend output. See [conversion_report.json](../../artifacts/adaptive-lut-conversion/conversion_report.json).

The app bundle's generated 256² chart and `parity_reference.json` allow `AdaptiveLutInstrumentedTest` to compare actual Android inference coefficients and independently check LUT samples against the author's basis. Device CPU/GPU/QNN execution, partition counts, latency and real scene quality require their own test results.

## Basis and app behavior

The binary layout is `ALUT`, followed by four little-endian uint32 fields `(version=1,bases=3,size=33,channels=3)` and float32 data `[basis,R,G,B,outputChannel]`, with B-fastest nodes. The source tensors are `[outputChannel,B,G,R]`; the converter verifies the permutation against original tensors at boundary and interior coordinates.

`AdaptiveLutModel` verifies both hashes, runs one classifier for the whole frame, linearly mixes the floating-point basis with the three predicted coefficients, then clamps and quantizes the combined LUT. Coefficients may be negative and are never softmaxed; clipping bases before mixing would change the learned model. `clippedChannelRatio` exposes out-of-range mixed channels for safety gating.

The adapter compares the predicted enhancement LUT with the seven existing presets at their default intensity on a fixed 9³ RGB grid. `presetDistances` are normalized RGB RMSE; `presetScores=exp(-distance/0.08)` are nearest-style similarities. This is a mapping from a learned enhancement model to the existing user-selectable catalog, not a trained seven-class preference model or calibrated aesthetic confidence. User selection, NIMA/scene safety checks and the local comparison head remain separate controls. No image, embedding or training photograph is uploaded.

The source float LUT interpolates before output clipping; canonical `LutCube` clips/quantizes nodes before interpolation. This deliberate approximation was measured separately over 10,000 deterministic RGB colors for each formal fixture: maximum channel differences are 3–6/255, mean differences 0.132–0.137 of one 8-bit code value. See `canonical_quantization_report.json`; this is not part of the classifier coefficient error. The float basis remains intact for future float-texture rendering.
