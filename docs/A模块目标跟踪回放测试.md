# Agent 相机仿真与回放

项目提供两条 Android 执行路径。用逐帧回放定位识别、光流和坐标误差，用模拟器文件后摄操作正式相机。两条路径可复用固定照片及同一几何轨迹。主机评估和网页原型可独立于设备运行。

## 从固定照片复现运镜

有 6 个标准场景，包括风景平移、建筑变焦抖动、稳定人像、静物遮挡、低纹理天空和同类物体出画返回。曲线运镜用树冠局部纹理，轨迹先平移、后推近并停稳。主机将真值和渲染输入分开，仅把干净画面、时间戳、首帧点选和可选实际倍率传给 Android。[输入照片、署名与许可](../tools/tracking_eval/dataset/README.md)

```bash
work=$(mktemp -d)
./scripts/run-tracking-eval.sh fixtures --profile camera --overview --output "$work/fixtures"
# 曲线单例可额外指定 --dataset tools/tracking_eval/dataset/curve.json
./scripts/adb.sh devices -l
serial=emulator-5554  # 用实际序列号
./scripts/run-tracking-eval.sh --serial "$serial" --fixtures "$work/fixtures" \
  --mode step --initial-zoom 1.6 --run-dir "$work/device-step"
```

默认构建并安装配套 APK。已有同批 Debug 和 AndroidTest 时，加 `--build-dir <构建批次>`。使用多个设备时总是显式选定序列号。使用已生成的 [0.8.0 固定素材](../artifacts/dual-mode-qa/fixtures/manifest.json) 时，可把 `--fixtures` 指到该目录。

- `step` 等待检测、光流与主线程状态后再送下一帧，适合找出第一次位置出错。
- `realtime` 用 25 Hz 墙钟节奏送帧并记录丢帧与延迟，适合测试负载。初始准备时间独立记录。
- 云端回放先开启 Python 服务，再执行 `./scripts/adb.sh -s "$serial" reverse tcp:8787 tcp:8787`。在 `step` 运行命令增加 `--cloud-backend http://127.0.0.1:8787`。第一次稳定锁定后发起真实构图，后续帧沿独立相机轨迹验证同一裁框的投影。模型等待期间，素材时间冻结。
- 结果见 `run.json`、`predictions/`、`instrumentation/` 和 `evaluation/summary.md`。按失败帧反查 `evaluation/frames/`、`evaluation/failures/` 和叠加视频。失败的请求会保存诊断与不完整结果。
- 用 `--compare <基线 JSON>` 对比同素材的两版结果。[标准档基线](../tools/tracking_eval/baselines/0.7.0-xiaomi17pro-standard.json) · [高清档基线](../tools/tracking_eval/baselines/0.7.0-xiaomi17pro-camera.json)

## 用文件后摄走正式相机

用已配置且支持文件源的 Android Emulator。现成的全身人像 MP4 可直接作为后摄。要从其他序列生成视频，执行下面的工具帮助，按实际取景尺寸生成不含真值标注的 MP4。

```bash
./scripts/run-tracking-eval.sh camera-video --help
./scripts/run-tracking-eval.sh overview --help
```

启动 Emulator 时加 `-camera-back videofile:<后摄视频的宿主绝对路径>`，使用独立只读实例，关闭不需要的前摄。Windows Emulator 需要 Windows 路径，可用 `wslpath -w` 转换。本机选用后台的 API 37 Medium Phone AVD。[已有文件后摄输入](../artifacts/dual-mode-qa/portrait-camera.mp4)

```bash
build=artifacts/fixed-docker/20261201-203339-539686
./scripts/adb.sh -s "$serial" install -r -t "$build/app-debug.apk"
./scripts/adb.sh -s "$serial" install -r -t "$build/app-debug-androidTest.apk"
./scripts/adb.sh -s "$serial" shell pm grant com.example.ai_camera android.permission.CAMERA
./scripts/adb.sh -s "$serial" reverse tcp:8787 tcp:8787
export AICAMERA_CAPTURE_UI=false
bash tools/cloud_eval/live-evidence.sh "$serial" device "$work/camera-device" \
  -e tapX .5278 -e tapY .4917 -e requireReady true -e diagnostics true
bash tools/cloud_eval/live-evidence.sh "$serial" cloud "$work/camera-cloud" \
  -e tapX .49 -e tapY .33 -e requireReady true -e diagnostics true
```

严格拍摄测试要求卡片可见、可点、真实被选中、实际拍到照片并验证配方。测试可选导出屏幕 PNG，性能验证用独立的截图或低开销录屏。固定后摄通常只报告 1×，云端手持对齐与实际镜头切换由真机验证。[正式取景源码](../app/src/androidTest/java/com/example/ai_camera/camerab/LiveCameraBFlowInstrumentedTest.kt) · [实测及失败证据](../artifacts/dual-mode-qa/live-camera.md)

## 仅测试静态构图和滤镜

`tools/cloud_eval/` 保存固定实拍照片、已标注主体框与脚本。端侧利用 Android 的模型和成片管线，云端通过 HTTP 和同一 Android 渲染器试片。该路径便于审美对比，也便于定位滤镜 ID、强度或候选排序错误。[静态照片工具](../tools/cloud_eval/README.md) · [三图效果](三图构图与滤镜对比.md)
