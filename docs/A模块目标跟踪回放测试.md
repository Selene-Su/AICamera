# Agent 相机仿真与回放

项目提供两条 Android 执行路径。用逐帧回放定位识别、光流和坐标误差，用模拟器文件后摄操作正式相机。两条路径可复用固定照片及同一几何轨迹。主机评估和网页原型可独立于设备运行。

## 从红框移到绿框，检查主体跟踪和构图

仓内样例用一张干净的莫雷恩湖雪山照片模拟向右下方移镜并轻微推近。直线和弧线共用相同的首尾取景框和岸边树林点选。辅助样例使用攀岩者，单独标记 `person`，可以检查检测类别。每条序列 64 帧、25 fps，开头 15 帧保持原位，末段持稳。湖景底图为 Gorgo 的公有领域照片，攀岩者底图为 Crystal 的 CC BY 2.0 照片。两张照片均随仓库提供。[轨迹、原图与许可](../tools/tracking_eval/dataset/composition-motion.json)

在仓库根目录生成相机输入、轨迹和便于观看的 H.264 视频。下面的 `work` 是本次运行的独立目录。

```bash
work=$(mktemp -d)
./scripts/run-tracking-eval.sh photo-motion --output "$work/fixtures"
```

打开 `$work/fixtures/lake_curve/motion.mp4`。左半屏在整张原图上画红色起点框、绿色终点框、黄色当前视野和青色主体标注。右半屏播放取景窗中的实际输入。相同位置下的 `camera.mp4` 只包含连续相机画面，`overview.jpg` 可同时查看起点、中途和终点。原图为 1280×960，渲染输入为 1600×960。从有限源像素放大的细节与真机光学变焦有差异。

若要替换成自己的照片，下面用仓内照片演示坐标格式。四个数字依次是转正原图中的左、上、右、下像素边界，原点在左上角。程序根据起始框的画幅输出连续帧。终点框比例有差异时，在原图边界内扩展到同一画幅。首帧点选默认取主体框中心，也可用 `--tap X Y` 指定主体纹理。

```bash
./scripts/run-tracking-eval.sh photo-motion \
  --photo tools/cloud_eval/samples/moraine-lake.jpg \
  --start 93 230 893 710 --end 317 351 1002 762 \
  --subject 579 528 675 624 --label region --output "$work/my-photo"
```

在已启动的模拟器上用两个独立目录回放同一批帧。先通过 `./scripts/adb.sh devices -l` 确认序列号，首次默认构建并安装。如果已有包含当前构图接口的同批 Debug 和 AndroidTest，可对两条回放命令都加上 `--build-dir 对应构建目录`。

```bash
serial=emulator-5554
./scripts/run-tracking-eval.sh --serial "$serial" --fixtures "$work/fixtures" --mode step \
  --device-composition --initial-zoom 1 --run-dir "$work/device"
# 在另一个终端启动云服务，保留该终端。服务端从本机配置读取密钥。
# ./scripts/cloud-sim.sh emulator-5554
./scripts/run-tracking-eval.sh --serial "$serial" --fixtures "$work/fixtures" --mode step \
  --cloud-backend http://127.0.0.1:8787 --initial-zoom 1 --run-dir "$work/cloud"
./scripts/run-tracking-eval.sh overview --fixtures "$work/fixtures" --run "$work/device" \
  --sequence lake_curve --output "$work/device-lake.mp4"
./scripts/run-tracking-eval.sh overview --fixtures "$work/fixtures" --run "$work/cloud" \
  --sequence lake_curve --output "$work/cloud-lake.mp4"
```

对照视频左侧为预设相机轨迹，右侧为 Android 实际运行的评分回放，绿色是真值主体框、粉色是跟踪预测框，青色标出已生成的构图裁框和瞄准点。首尾红绿框是两种模式共用的预设运镜，其中绿框由测试者指定。模型独立给出的最终构图可以与预设绿框不同。每次运行的 `evaluation/summary.md` 给出按序列的指标，`predictions/step/` 保存设备预测，`evaluation/frames/step/` 逐帧对应评分。Android 跟踪器只收到干净帧、首帧点选、拍摄时间和当时实际模拟倍率。完整的主体真值框与运镜坐标分别保存在主机侧 `truth.json`、`viewports.json`。

### 按模型实际选中的裁框走一次

要复现「先对准瞄点，再调到目标倍率」，可用上一轮已评分的端侧或云端方案生成第二段运镜。工具将该方案在参考帧上的成片框反投影回整张照片，作为新轨迹的绿色终点。开头静止段维持上一轮的 JPEG 字节、点选和时间。随后相机保持 1× 沿弧线移至目标中心并停稳，再从中心推至推荐倍率，保留尾段 32 帧观察状态。

```bash
ridge=tools/tracking_eval/dataset/lake-ridge-focus.json
./scripts/run-tracking-eval.sh photo-motion --dataset "$ridge" --output "$work/ridge"
./scripts/run-tracking-eval.sh --serial "$serial" --fixtures "$work/ridge" --mode step \
  --device-composition --initial-zoom 1 --run-dir "$work/ridge-plan"
./scripts/run-tracking-eval.sh photo-motion --dataset "$ridge" --follow-run "$work/ridge-plan" \
  --sequence lake_ridge --output "$work/follow-fixtures"
./scripts/run-tracking-eval.sh --serial "$serial" --fixtures "$work/follow-fixtures" --mode step \
  --device-composition --initial-zoom 1 --run-dir "$work/follow-device"
./scripts/run-tracking-eval.sh overview --fixtures "$work/follow-fixtures" --run "$work/follow-device" \
  --sequence lake_ridge --output "$work/follow-device.mp4"
```

选取有 `referenceCrop` 的序列运行。使用自有图片时重复上次的 `--photo`、三个框及点选参数，使用其他清单时重复 `--dataset`。原素材移动后可以用 `--reference-fixtures` 定位。`--pan-frames`、`--zoom-frames` 分别设置移镜与推近的帧数。在这条 25 fps 的山岩路线中，使用 `--zoom-frames 8 --tail-frames 64`，可将推近从 1.6 秒改成 0.32 秒，同时保持首帧、终点及 139 帧总时长。在原图边缘缺乏像素、无法于 1× 平移到目标中心时，需要换成视野更宽的底图。

上例点选莫雷恩湖上方的山岩。跟随其他素材的云端建议时，将 `--follow-run` 指向它的云端运行目录，在复跑命令中选用 `--cloud-backend http://127.0.0.1:8787`。第二次仍由 Android 和真实规划器独立计算。核验时先比对 `followed-plan.json` 和这一次返回的 `referenceCrop`、目标倍率，再查最后几帧的 `phase` 和 `alignmentError`。云端两次选框可能不同。[山岩点选与轨迹](../tools/tracking_eval/dataset/lake-ridge-focus.json)

跟随方案时，回放先显示变焦建议，再根据实际输入倍率的变化模拟采用建议。变焦期间继续计算同一主体的光流，倍率到位并收到两次新检测帧后再使用外观识别和对齐结果。可以在逐帧记录中依次核对 `ZOOM`、`SETTLING` 和最终状态。真实快门、相册及滤镜由文件后摄测试单独覆盖。

三轮实施包的佩托湖和泰姬陵有可复跑的平移与短暂遮挡轨迹。把上文的 `--dataset` 换为 `tools/tracking_eval/dataset/round3-pack-motion.json`，第一次规划和跟随回放都使用同一 `--initial-zoom`。实测佩托湖从 1.60× 起步建议 1.78×，按获选裁框生成运镜后连续 16 帧对齐。泰姬陵的遮挡用例记录了旧锚点失效和主体框偏大的条件。[轨迹与原图出处](../tools/tracking_eval/dataset/round3-pack-motion.json) · [完整命令和逐帧结果](../artifacts/round3/motion/README.md) · [佩托湖实测对照视频](../artifacts/round3/motion/follow/peyto_pan.mp4)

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
- `realtime` 在 25 Hz 墙钟开始前，把逐帧模式使用的同一解码结果写入设备缓存。播放时复用一帧 RGBA 缓冲区，按时间跳过已过期输入，Android 的检测器和光流仍实时运行。原始预测文件的 `inputPreparationMs` 记录准备耗时，`inputCacheBytes` 记录临时空间，`decodeMs` 和 `cacheReadMs` 分别记录每帧的预解码及播放读取耗时。一次 64 帧的 1600×960 输入约占 375 MiB 临时存储，回放结束即释放。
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

将 `build` 设为 `./scripts/fixed-docker-build.sh` 输出的 `Validated artifacts` 路径，或填入仍保留同批 Debug 与 AndroidTest APK 的构建目录。

```bash
: "${build:?请填写同批 Debug 与 AndroidTest 的构建目录}"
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

`tools/cloud_eval/` 保存固定实拍照片、已标注主体框与脚本。端侧利用 Android 的模型和成片管线，云端通过 HTTP 和同一 Android 渲染器试片。该路径便于审美对比，也便于定位滤镜 ID、强度或候选排序错误。[静态照片工具](../tools/cloud_eval/README.md) · [三图效果](验证记录.md#三图静态对照)
