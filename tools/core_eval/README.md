# 固定图构图、试色与回归

三轮固定样片的准备命令见 [素材与校验](../cloud_eval/fixtures/round3/README.md)。

交付目录的 `index.html` 可直接在浏览器打开。点击场景名称能展开生成、淘汰、评分、排序、原生复核、模型理由和照片。每轮的 `android/<id>/fixed` 表示构图锁在原视野；同级的 `result.json` 表示采用获选构图后实际导出。端侧空间裁框使用归一化 x/y/width/height，结果文件的 crop 是 left/top/right/bottom。NIMA 的 1–10 分和最终构图的 0–100 分属于不同量表。

从仓库根目录运行以下命令。主机 Python 需要 Pillow；云端使用项目服务依赖。桌面额外需要 Playwright 和对应 Chromium。设备回放需要安装由同一构建产生的应用及仪器 APK，可用环境变量 AICAMERA_DEVICE_ADB 指向 ADB。每个版本使用新的输出目录，云端会话须在同一服务进程内完成。

```bash
root="$PWD/artifacts/core-decisions"
serial=emulator-5578
python -m tools.core_eval.inputs "$root/inputs"
(cd modules/camera-b-sdk && npm ci && npm run build)
bash scripts/fixed-docker-build.sh
# 记录本轮使用的具体批次。
build=$(realpath artifacts/fixed-docker/latest)
mkdir -p "$root/builds"
ln -srT "$build" "$root/builds/replay"
adb -s "$serial" install -r -g "$build/app-debug.apk"
adb -s "$serial" install -r -g "$build/app-debug-androidTest.apk"
AICAMERA_DECISION_TRACE=true bash tools/cloud_eval/replay-framing-looks.sh "$serial" "$root/inputs" "$root/replay/android"
python -m tools.core_eval.gallery "$root" replay
python -m tools.core_eval.desktop "$root" replay
```

需要保留 APK 的 baseline、final 和 verified 在构建时加 `--archive`，并将示例中的 replay 换成对应轮次。中间轮次轮换后可用结果和指纹复查。

云端实验用新的目录运行。服务启动方式见 `scripts/cloud-sim.sh --help`。重放基线用冻结服务及 APK，并给规划命令加 `--legacy-request`；最终使用新服务及 APK。基线与最终均使用默认关闭的场景几何开关。静态回放从固定照片及裁框模拟对齐后的取景，真实传感器与手持运动另行回归。

```bash
work="$root/replay/cloud"
mkdir -p "$work"
ln -s "$root/inputs" "$work/inputs"
python -m tools.core_eval.cloud "$work" plan --url http://127.0.0.1:8787
bash tools/cloud_eval/round3-device.sh "$serial" "$work" B trials "$build"
python -m tools.core_eval.cloud "$work" select --url http://127.0.0.1:8787
python -m tools.core_eval.cloud_gallery "$work"
bash tools/cloud_eval/round3-device.sh "$serial" "$work" B final "$build"
```

交付的 `baseline` 是冻结源码、实际 APK 的回放和旧版云端，`trace` 是同输出、增加只读诊断的基线，`r2`、`final` 是两次算法修改。两个中间版本的源文件覆盖包分别位于 `trace/instrumented-source.tar.gz` 和 `r2/decision-source.tar.gz`，包含相应时点的决策代码。构建针对当前工作树，包括既有未提交改动。生成完整对照页使用已保存的各轮数据：

```bash
mkdir -p "$root/baseline/replay-source"
tar -xzf "$root/baseline/source.tar.gz" -C "$root/baseline/replay-source" modules/camera-b-sdk/src
node tools/core_eval/ablate.mjs "$root" final
python -m tools.core_eval.gallery "$root" final --blind-with baseline
python -m tools.core_eval.report_figures "$root" submission/figures/comparisons
python -m tools.core_eval.inventory "$root"
python -m tools.core_eval.quality "$root"
python -m tools.core_eval.stages "$root"
python -m tools.core_eval.results "$root"
```

人工评价时只发 `blind/`，其中第一格是参考图，A/B 左右顺序按组打乱。`blind-key.json` 留给汇总者。端侧阶段耗时是模拟器单次观测，跨版计时边界也有差异；用模型实际处理的裁框和试片数比较计算预算。

最终会话修复使用单独的 `verified` 构建；将它的八图诊断输出放入 `verified/android` 后运行 `python -m tools.core_eval.verify_release "$root"`，可对照第二次决策迭代的 JPEG、PNG、配方及逐项模型分数。
