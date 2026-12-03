# Project-generated filter LUTs

These are experimental project-owned assets, generated from explicit numeric parameters. No external LUTs, photography or third-party image packages are used.

```bash
python3 tools/filter/generate_luts.py
python3 tools/filter/validate_luts.py
python3 -m unittest discover -s tests -v
```

The generator uses deterministic RGBA PNG, filter 0, stored DEFLATE blocks and no timestamps or metadata. N=16 is flattened to 16×256: `x=B, y=16*R+G`, matching `SingleColorLut.createFromBitmap`'s HALD layout. PNG coordinates and CPU indexing use `B + 16*(G + 16*R)`. All channels use encoded sRGB [0,255], clamped with nearest-integer rounding. Both LUT endpoints and the matrix parameter snapshot are SHA256-approved in `golden/sha256.json`.

Ordinary generation refuses changed golden hashes. To change parameters, review the central Kotlin FilterCatalog and this generator together, then explicitly run `python3 tools/filter/generate_luts.py --update-golden`. Review the resulting matrix/PNG/hash changes. The JVM `FilterLutGoldenTest` compares the generator snapshot against all full-strength FilterCatalog matrices, so parameter drift fails the build. The four fixed input images are gray ramps, RGB blocks, highlight/shadow ramps and approximate skin-color blocks; they are numeric test charts, not a skin accuracy or beauty claim.

`LutRepository` SHA-verifies assets and disables density scaling. Its cache holds at most four immutable cubes. `FilterLutResolver` uses one `LutMixer` to cache up to eight mixed cubes with 0.1% strength buckets. `CpuLutCaptureRenderer` uses trilinear interpolation and a reusable row buffer for thumbnails and saved photos. Its `render` method accepts upright inputs up to 2560 pixels on the longest edge. `PhotoStore` uses `renderOwned` at the selected photo resolution. A no-op can return the input Bitmap.

`CameraEngine` enables the GPU LUT preview after device checks for color and throughput pass for the current build fingerprint, renderer revision and LUT catalog. The Media3 shader converts linear BT.709 SDR input to encoded sRGB for the lookup, then converts the result back for display. The basic preview uses `ColorMatrixPreviewRenderer` when those checks are missing or the GPU pipeline fails.

Compatibility research on 2026-11-15 checked the official camera adapter 1.0.0-alpha04 and current stable Media3 1.11.1 source. The adapter accepts `Media3Effect(context, CameraEffect.PREVIEW, executor, Consumer<Throwable>)`; `setEffects` changes filters without rebinding. It calls the six-argument DefaultVideoFrameProcessor.Factory.create, four-argument registerInputStream and setOnInputSurfaceReadyListener, retained by 1.11.1. The [preview renderer](../../app/src/main/java/com/example/ai_camera/filter/render/Media3PreviewRenderer.kt) applies the Media3 effect. Camera owner removes a failed effect, closes it once, and rebinds a basic preview once; fake renderer tests establish fallback control flow only.

Official references:

- [Camera Media3 releases](https://developer.android.com/jetpack/androidx/releases/camera-media3)
- [Media3 releases](https://developer.android.com/jetpack/androidx/releases/media3)
- [SingleColorLut API](https://developer.android.com/reference/androidx/media3/effect/SingleColorLut)
- [Camera adapter 1.0.0-alpha04 source archive](https://dl.google.com/dl/android/maven2/androidx/camera/media3/media3-effect/1.0.0-alpha04/media3-effect-1.0.0-alpha04-sources.jar)
- [Media3 1.11.1 effect source archive](https://dl.google.com/dl/android/maven2/androidx/media3/media3-effect/1.11.1/media3-effect-1.11.1-sources.jar)
