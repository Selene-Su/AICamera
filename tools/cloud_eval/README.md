# 固定照片对比

三轮固定样片的准备命令见 [素材与校验](fixtures/round3/README.md)。

[samples/manifest.json](samples/manifest.json) 固定了 20 张不同实拍照片的来源、作者、许可、图像 SHA-256、主体框、锚点和画幅。前六张取自项目的跟踪评测照片，其余来自 Wikimedia Commons。这里保存的是裁成 3:4 或 4:3、转正并缩小的派生 JPEG。单张照片沿用清单指定的原许可。梳理对比图和结果时保留同名照片的署名和来源。

三种方法共用同一份 JPEG 和主体标注。为了让原有 B 能参与，初始倍率固定为 1×，最大 3×。旧方法在 Android WebView 内运行打包的 GAIC/NIMA，再走 Android 的 CameraBZoomPolicy。单次 VLM 用一个独立请求直接输出框，保留原始长宽，即使设备无法按该画幅执行。两次调用通过手机使用的 HTTP 接口完成。每张四联图的顺序为原图、旧 B、直接出框、候选比较。

在仓库根目录启动[构图服务](../../server/README.md)。先安装与当前代码匹配的 Debug 和 AndroidTest APK。新实验用新的输出目录；脚本保留已完成的模型请求以便断点续跑。构图比较输出中的错误也会保留，复测失败项可指定新的输出目录。

```bash
out=artifacts/cloud-eval
# 具备服务端环境变量 DASHSCOPE_API_KEY / DASHSCOPE_BASE_URL 的 Python 环境
python -m tools.cloud_eval.compare --output "$out"
tools/cloud_eval/replay-legacy.sh SERIAL "$out"
python -m tools.cloud_eval.compare --mode render --output "$out"
tools/cloud_eval/render-trials.sh SERIAL "$out"
python -m tools.cloud_eval.select_filters --output "$out"
```

滤镜静态实验先按照选中框从输入照片取像素，再由 Android 用原色、云端草案及强度邻域生成最多五张实渲染试片。同一个服务进程在方案有效期内处理选片。`trials/<照片>/options.json` 记录 JPEG、滤镜、强度和指纹，`frame.json` 记录模拟新帧的坐标和倍率，`filters/` 保存选片及耗时。静态实验用同图裁片模拟变焦后的视野。实时拍摄使用变焦和曝光稳定后的新采集帧。

若已有原始试片、希望仅核对最新选片逻辑，可以用同一批 JPEG 直接运行生产选片函数。此模式仍调用真实模型，不依赖旧方案的缓存期限。

```bash
python -m tools.cloud_eval.select_filters --replay-rendered --result-dir artifacts/cloud-eval/filters-retest
```

[本次 20 组的输入指纹与新旧选片](../../artifacts/cloud-eval/filter-comparison.json)

## 复现三张原片的端侧成片

使用同一构建目录内的 Debug 应用和仪器 APK。将 `build` 设为 `./scripts/fixed-docker-build.sh` 输出的 `Validated artifacts` 路径，或填入仍保留同批两包的构建目录。以下示例运行 NASA 全身人像、攀岩和莫雷恩湖。先选择一个可用的 Android 模拟器或调试设备。工具会核对已安装两包的 SHA-256，暂存并在结束后恢复设备上原有的固定照片评测目录。

```bash
serial=emulator-5554
: "${build:?请填写同批 Debug 与 AndroidTest 的构建目录}"
./scripts/adb.sh -s "$serial" install -r -t "$build/app-debug.apk"
./scripts/adb.sh -s "$serial" install -r -t "$build/app-debug-androidTest.apk"
tools/cloud_eval/replay-device-looks.sh "$serial" "$build" /tmp/three-device-looks \
    portrait rock-climbing moraine-lake
```

每张都从清单校验原 JPEG 的 SHA-256，使用相同的固定主体框、1× 起始倍率和最高 3×。Android WebView 内的生产 Camera B SDK 调用 GAIC 和 NIMA 比较同中心变焦及滤镜效果，应用以 CameraBZoomPolicy 选择实际倍率。输出的每个滤镜配置由成片页的 PhotoStore 和 CameraBFilters 渲染为 JPEG。原色项保留 SDK 的完整配置，并单独记录实际调色强度 0。此流程直接给入固定标注，测量静态构图与成片，不测点选跟踪、相机电机或重新曝光。

新输出目录中的 `summary.json` 提供每张首选框、倍率、滤镜、强度和相对图像路径；`frames/<照片>/render.json` 关联全部返回候选、原始配置、NIMA 分数及各自的真实 JPEG。`analysis.jsonl` 保留仪器获得的构图和滤镜分组，两份仪器日志分别记录推理和端侧渲染结果。
