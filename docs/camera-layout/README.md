# 相机取景与拍摄边界

相机顶部直接显示当前照片画幅。轻点比例可在同一行选择三个画幅，选完即回取景。也可以从「快捷设置 → 画幅」进入，选完同样收起快设。「设置 → 默认照片画幅」只修改以后打开相机的默认值。旋转设备时，3:4 和 9:16 分别显示为 4:3 和 16:9。

![同一机位的 Android 3:4、1:1 和 9:16 取景对照](ratio-review.jpg)

## 布局与拍照

**照片里保留哪些内容。** 本应用优先请求 4:3 相机流。以同一镜头、倍率、机位拍摄，竖持时 3:4 保留基准画幅，1:1 从上下等量裁去，9:16 从左右等量裁去。横持时以 4:3 为基准，1:1 裁左右，16:9 裁上下。原片中心的主体随各画幅保留，边缘元素可能消失。镜头、设备支持的分辨率和数字变焦决定实际像素。Pixel 官方将 4:3 标为完整图像、16:9 标为宽幅裁切。[Pixel 相机画幅设置](https://support.google.com/pixelcamera/answer/2838995?hl=en)

**取景框摆在屏幕哪里。** 三个画幅都在窗口内等比放到最大，共用最大 9:16 取景框的中心（横持时为最大 16:9 的中心）。例如 720×1600 竖屏中，中心固定为 (360, 640)。以下为基准流恰为 3:4 时的几何关系。

| 竖持画幅 | 保留基准图像的宽 × 高 | 屏幕上的取景框 | 上边距 |
| --- | --- | --- | --- |
| 3:4 | 100% × 100% | 720×960 | 160 px |
| 1:1 | 100% × 75% | 720×720 | 280 px |
| 9:16 | 75% × 100% | 720×1280 | 0 px |

由 3:4 切到 1:1，屏幕中主体大小保持一致，上下边缘收拢。切到 9:16 时，裁出的较窄图像放大到相同屏宽，中央主体变大并保留原来的位置。这里固定的是取景框在屏幕中的几何中心，照片对比另行检验各裁切是否保留了同一场景中心。镜头光轴落在传感器上的精确位置需要相机标定。20:9 长屏多出的区域留给控件，取景框之外使用中性暗色。预览、网格、对焦与 AI 指引随同一个框移动，快门、调色盘和底栏按窗口安全区布局。

**设备竖立时把应用窗口拉宽。** 此时窗口可以横向排列，镜头数据转正后仍是纵向。横窗的 4:3 本身已经从纵向图像裁去上下两端。为让方形保持在这个 4:3 画面以内，应用根据当次镜头、实际预览/分析/拍摄流的公共区域及旋转角度计算额外裁切。取景、选主体、测光和成片都按同一最终边界工作，用户选择的 1× 或 2× 仍作为快门倍率记录。[画幅转换](../../app/src/main/java/com/example/ai_camera/camera/PhotoFraming.kt) · [相机流与保存](../../app/src/main/java/com/example/ai_camera/camera/CameraEngine.kt)

**什么时候可以按快门。** 选择画幅后，Android 先重新测量 `PreviewView`，再把它的 `viewPort` 交给同一组预览、分析与 JPEG 用例。CameraX 让三者指向传感器的同一区域。快门等待新的预览帧和播放状态，之前用过非默认倍率时，还会等待对应的倍率请求完成。这避免切换后马上拍到旧画幅或默认倍率的帧。[CameraX 共享取景区域](https://developer.android.com/media/camera/camerax/configuration) · [相机绑定与拍摄](../../app/src/main/java/com/example/ai_camera/camera/CameraEngine.kt)

## 同机位实拍测量

在专用 Android 模拟器上保持同一后摄观察位置，用应用的顶栏选画幅、按真实快门，再从媒体库读回 JPEG。以下三种窗口的原片、预览、顶部三联图和下节的拍后回看图来自本轮第一版 APK（SHA-256 前缀 `4c5e25b36549`）。第一张表为 720×1280 浅色窗口的结果，两组各自保持同一倍率。预览尺寸按屏幕像素计，JPEG 尺寸已按 EXIF 转正。虚拟相机启动后会模拟轻微运动，下文另列 2× 下观察到的影响。

| 倍率 | 选中画幅 | 实际取景框 | 保存的 JPEG | 取景帧对 JPEG 特征偏差 P95 | 与同倍率 3:4 中心裁切的特征偏差 P95 |
| --- | --- | --- | --- | --- | --- |
| 1× | 3:4 | 720×960 | 960×1280 | 1.31 px | 基准原片 |
| 1× | 1:1 | 720×720 | 960×960 | 1.29 px | 0.04 px |
| 1× | 9:16 | 720×1280 | 720×1280 | 1.63 px | 0.04 px |
| 2× | 3:4 | 720×960 | 480×640 | 2.69 px | 基准原片 |
| 2× | 1:1 | 720×720 | 480×480 | 2.32 px | 0.63 px |
| 2× | 9:16 | 720×1280 | 360×640 | 3.29 px | 4.66 px |

P95 指 95% 的有效匹配点偏差不超过表中数值。测试从三张 2× 照片的拍摄记录读回快门倍率，导出的 `metrics.json` 中三项 `shutterZoom` 均为 2。这台虚拟后摄在 2× 输出的像素宽、高各为 1× 的一半。六组取景与成片、四组跨画幅中心裁切的像素比对都在各自短边的 2% 容差内。

在 1× 下由 3:4 切到方形、宽幅时，旧版 539c5bf 中同一中央场景点在屏幕上的纵向位移分别为 −120.1 px、+160.1 px。当前版本分别为 0.0 px、+0.1 px，三个取景框的屏幕中心均为 (360, 640)。可以对保存的原始文件运行 `python scripts/check-camera-viewport.py docs/camera-layout/ratio-review-captures`，复核预览与成片以及不同成片之间的像素关系。[本轮像素与中心测量](ratio-review-check.json) · [CameraX 取景帧、原始 JPEG 和快门记录](ratio-review-captures)

另在长屏竖持、旋转设备后的横持窗口上，以 1× 各拍三张。两组各有五项像素比对通过，表中 P95 的顺序均为完整画幅、方形、宽幅。

| Android 窗口与朝向 | 三种取景框的共同中心 | 取景帧对 JPEG 的 P95 | 方形、宽幅对基准中裁的 P95 |
| --- | --- | --- | --- |
| 720×1600 竖屏 | (360, 640) | 1.31 / 1.37 / 1.55 px | 0.04 / 0.04 px |
| 1600×720 横屏，显示旋转 270° | (640, 360) | 1.16 / 5.18 / 1.47 px | 5.23 / 0.05 px |

长屏竖持时，9:16 取景框下方留出 320 px。旋转后的横屏以 4:3 为完整画幅，三张 JPEG 分别为 1280×960、960×960、1280×720。[长屏样本](ratio-review-captures/portrait-20x9-1x) · [旋转后的横屏样本](ratio-review-captures/landscape-20x9-1x)

最终 APK（`eb05ad87c6a1`）另测了同样是 1600×720、显示旋转仍为 0° 的逻辑宽窗。镜头转正后保持纵向，这次 4:3 原片是 960×720。在 1× 下，修正前的方形原片为 960×960，和 4:3 的中心裁切相比，特征偏差 P95 达 85.18 px。修正后的方形原片为 720×720，同一项偏差降到 0.04 px。新方形取景帧与自身 JPEG 的 P95 为 1.51 px，三组取景对照片、两组跨画幅比对均通过。[原来宽窗下的 4:3 与方形 JPEG](ratio-review-captures/logical-window-before) · [最终宽窗 1× 预览与成片](ratio-review-captures/logical-landscape-1x)

在同一逻辑宽窗切至 2×，包含动态棋盘屏幕的虚拟房间拍了两组。两组方形、宽幅 JPEG 相对 4:3 的中心裁切均通过。取景对 JPEG 的特征匹配首次有一项越界（方形右上角 14.63 px，限值 14.4 px），复拍三项越界。低分辨率原片、重复棋格以及两帧取样时刻不同都会影响匹配。单独按 JPEG 原始尺寸比较静态细节、故意平移图像做反证的测量见汇总。运行 `python scripts/check-camera-viewport.py docs/camera-layout/ratio-review-failures` 可复现原判据的失败结果。[首次原始帧与成片](ratio-review-failures/animated-2x-first) · [复拍原始帧与成片](ratio-review-failures/animated-2x-repeat) · [独立匹配与负对照](ratio-review-check.json)

换为纹理充足的静态湖景海报后，五项比对仍有四项越界。方形和宽幅原片各有超过一千个一致匹配点，均显示整个场景发生位移。随后保持同一画幅、2×、同一海报，连续取帧。两次帧对的位移 P95 分别为 16.14、26.12 px，期间无人移动相机或操作画幅。读取模拟器物理参数发现，相机打开时环境运动从 0 变为 0.005，位置和速度随时间变化。尝试置零后 20 秒内采集的 184 个读数仍为 0.005。静态海报组因此保留为机位有漂移的严格失败记录。[海报组原始样本](ratio-review-failures/static-poster-2x) · [本轮诊断](ratio-review-check.json) · [Android 模拟相机与传感器](https://developer.android.com/studio/run/emulator-use-camera)

为固定输入，又在专用模拟器上把同一静态图像直接提供给后摄。系统打开了相机 ID 10，等待 130 秒后模拟相机设备层 Ranchu 仍显示 `UNCONFIGURED`，预览、分析、拍摄三路均为 0 帧。该项停在取帧预检，正式拍摄样本为零。**逻辑宽窗 2× 下预览到 JPEG 的逐像素精度仍待固定真机复验**。复验时可将手机或平板固定在支架上，保持设备不旋转，展开横向窗口，用同一静止标靶依次拍摄三种画幅。标准竖屏 1×/2×、长屏与物理旋转横屏 1×、逻辑宽窗 1× 的通过结果和拍后调色实证见上表及下节。[验证记录](ratio-review-check.json)

## 拍完以后

从相机缩略图进入成片回看。AI 正在分析时拍摄单张，保存成功后会自动进入回看。可先选原图、拍摄效果或已有的推荐版本，再用「手动调色」调整明暗、彩度与强度。取消可回到进入本次调整时的设置，保存副本会保留原文件。[回看界面](../../app/src/main/java/com/example/ai_camera/ShotReviewActivity.kt) · [版本、调色与保存逻辑](../../app/src/main/java/com/example/ai_camera/review/ShotReviewModel.kt)

![同一张成片的 Android 回看界面和手动调色界面](after-shot-grade.jpg)

本次实拍从回看调色后保存副本。系统媒体库的原片（ID 33）和副本（ID 34）均为 720×1280。保存前后原片的 SHA-256 相同。副本使用独立媒体记录，逐像素比较显示调色已作用于照片，红、绿、蓝三通道的平均绝对差分别为 70.04、43.02、16.88（各通道取值 0–255）。[原始 JPEG](ratio-review-captures/review/original.jpg) · [调色后的 JPEG](ratio-review-captures/review/graded.jpg) · [校验值和像素测量](ratio-review-check.json)

回看顶部的「相册」交给 Android 系统图片选择器。用户选择的那张图片成为新的回看来源，取消选择会留在原图。可见清单由设备安装的图片提供方决定。Android API 24–28 上，本应用早期存入应用专属目录的照片可能不会出现在系统选择器中。

## 历史取景证据（55a34d2）

![浅色标准屏、深色长屏、横屏、调色盘和方形画幅](native-layout.jpg)

| Android 窗口 | 选择宽幅时的取景框 | 宽幅 JPEG（按 EXIF 转正） |
| --- | --- | --- |
| [720×1280 浅色竖屏](native-9x16-light.webp) | 720×1280 | 720×1280 |
| [720×1600 深色竖屏](native-20x9-dark.webp) | 720×1280 | 720×1280 |
| [1600×720 浅色横屏](native-landscape.webp) | 1280×720 | 1280×720 |

这些截图记录了当时较小画幅沿上边或左边放置的界面。另见[调色盘与快门](native-palette.webp)和[方形取景边界](native-square.webp)。横屏截图来自显示旋转 90° 的模拟器。场景由 Android 模拟器的后置虚拟相机提供，JPEG 经应用真实快门保存。实体手机的镜头、打孔和厂商手势栏仍需真机复核。

可以打开同一次 9:16 拍摄的[实时预览帧](captures/720x1280-day/9-16-preview.png)和[原始 JPEG](captures/720x1280-day/9-16-original.jpg)，对照书架、窗框和电视边沿的位置。[九对样本及各组尺寸](captures)均随分支保存，可运行 `python scripts/check-camera-viewport.py docs/camera-layout/captures` 复核。虚拟电视内的色块会移动，两帧的取样时间也略有差异。

9 张照片的画幅和 EXIF 转正后的方向均符合预览。以短边的 2%（14.4 像素）为容差，8 组直接通过特征点核对。深色长屏 3:4 的 95 个匹配点覆盖画面 19.5%，低于预设的 20%。对同一原片用独立网格匹配复核，覆盖率为 31%，95% 的匹配点偏差不超过 1 像素。把这张原片平移 43 像素后，网格检查测得 43.01 像素并判为失败。[逐组几何测量](geometry.json)

随后在深色长屏上重新按快门拍摄三张，三种画幅均直接通过原来的特征点判据。其中 3:4 的 109 个匹配点覆盖约 39% 的画面，95% 的匹配点偏差不超过 1.58 像素。[独立复拍结果](repeat-geometry.json)

[AI 推荐托盘截图](native-recommendation-fixture.webp)使用固定人物样片和受控推荐结果。对应的原生交互用例检查推荐出现、选择、调色、收起，以及快门使用的滤镜配方。该截图用于复核按钮和状态切换，云端模型的推荐质量未在本次评测。

## HTML 原型

[单文件界面对照](../../prototypes/ai-camera-ui-rebuild.html)按拍摄任务、成片与广场、运营后台组织入口。目录中每个页面或操作状态列出 Kotlin 实现或 Django 模板。顶部可打开实际运行截图并按原始尺寸查看。交互部分使用离线图片和样例账号。在模拟手机里可以切换画幅、调色、拍摄并回看样片，或继续投稿并在后台查看同一张分享图。

### 快捷设置的毛玻璃验证（539c5bf）

539c5bf 的八格快捷设置已支持外点收起、键盘返回、浅深两种毛玻璃背景。下图展示当时的画幅选择层级。当前版本在顶栏也能直达画幅，选中当前拍摄画幅会直接回到取景，从选择页按返回键仍回到上一级。

本次专用模拟器的后摄报告一个照片像素选项，默认值为 1.2M，HTML 采用相同样例。Android 会查询当前镜头支持的尺寸。用这台模拟器点取景空白收起快捷设置后，相册图片列表保持一致，重新展开也正常。

原生面板显示时，从 CameraX 已有的缩略帧取样，将画面按实际取景位置缩小、模糊、叠加浅色或深色底，再裁到面板的圆角边界。长屏和方形画幅之外沿用相机底色。这个边界很重要，把图像扩展到框外会让人误判成片范围。[浅色实屏](quick-settings-light.webp) · [深色实屏](quick-settings-dark.webp) · [画幅选择实屏](quick-settings-ratio.webp)

![专用 Android 模拟器上的浅色快捷设置、深色快捷设置与画幅选择](quick-settings-compare.jpg)

HTML 使用浏览器的背景模糊处理本地样片。弹层中的返回、点外收起和键盘操作都可以离线复测。运行 `python scripts/check-design-directory.py` 可检查逐项导航、来源关联、截图解码和跨角色投稿。运行 `python scripts/check-camera-prototype.py` 可检查不同窗口下的取景、弹层和成片像素。[毛玻璃边界的 Android 仪器用例](../../app/src/androidTest/java/com/example/ai_camera/ui/PaletteGlassInstrumentedTest.kt)

| 同一 360×640 浅色窗口 | 修复前 | 修复后 |
| --- | --- | --- |
| 取景 | 固定布局约 360×389，界面没有 9:16 选项 | 选择 9:16 后为 360×640 |
| 截图 | [旧版](prototype-before.jpg) | [新版](prototype-9x16-light.jpg) |

旧版图记录改版前的固定布局。表中新版图及[长屏深色](prototype-20x9-dark.jpg)、[横屏方形画幅](prototype-landscape-square.jpg)、[调色盘](prototype-palette-dark.jpg)均取自当前单文件 HTML。浏览器回归使用 Chrome、Python Playwright 与 Pillow，运行 `python scripts/check-camera-prototype.py` 即可复测。

## 复测原生相机

最终 Debug APK（SHA-256 前缀 `eb05ad87c6a1`）的 JVM 回归覆盖 48 个套件、341 项测试，全部通过。新增三项画幅几何测试覆盖传感器方向与窗口一致、两者方向不一致、相机选择不同后备分辨率三种情况。专用模拟器运行 API 36，实拍仪器分别在 1×、2× 下切换画幅并保存照片。拍后回看仪器用例另行验证手动调色保留原片，并能重新打开已保存的副本。[本轮验证记录及 APK 校验值](ratio-review-check.json) · [画幅几何单元测试](../../app/src/test/java/com/example/ai_camera/camera/PhotoFramingTest.kt) · [回看仪器用例](../../app/src/androidTest/java/com/example/ai_camera/ui/ShotReviewInstrumentedTest.kt)

55a34d2 的历史验证使用 API 36 的 `sdk_gphone64_x86_64` 专用模拟器、320 dpi 和 CameraX 1.6.2。项目固定 Docker 构建服务当时未运行，Debug 与测试 APK 通过项目 Gradle Wrapper、已有 JDK 25 和 Android SDK 缓存构建。那次 JVM 回归运行 47 个测试类，共 338 项通过。

该历史版本的 16 项布局、裁切、导航和调色盘仪器回归通过。调色动画用例记录展开和收起两个方向的中间位置；当时观测到的快门行与托盘间距最小为 22 像素。动画流畅度需在目标手机单独测量。[历史窗口绘制记录](palette-motion.json)

构建并安装 Debug APK 和配套测试 APK，向应用授予相机权限。在有纹理的静止场景前，让专用测试设备保持固定位置。下例使用 Bash，`AICAMERA_SERIAL` 指向该测试设备，`adb` 与项目脚本须连接同一个 ADB 服务。

```bash
./scripts/fixed-docker-build.sh
case_name=com.example.ai_camera.camerab.LiveCameraBFlowInstrumentedTest#testPhotoRatiosMatchLiveFinderAndSavedJpeg
./scripts/run-device-tests.sh "$case_name" artifacts/camera-layout/live.txt -e captureUi true
adb -s "$AICAMERA_SERIAL" exec-out run-as com.example.ai_camera \
    tar -C files -cf - camera-viewport | tar -xf - -C artifacts/camera-layout
python scripts/check-camera-viewport.py artifacts/camera-layout/camera-viewport
```

当前仪器用例从顶栏切换三个画幅，检查固定的屏幕中心和快门过渡状态，等待新预览帧后实际点击快门，从 Android 媒体库读取原片。测试给冷启动的模拟器最多 120 秒来打开相机，之后每次改画幅仍要求 25 秒内恢复就绪。支持 2× 的设备还可在测试命令末尾加入 `-e ratioZoom 2`，检验换画幅后首次允许拍摄时的倍率。每台设备、每种倍率的输出应保存在独立目录。

像素分析先按 EXIF 还原方向，在每一对取景帧和 JPEG 之间匹配特征，再把同组 3:4 原片按中心裁切，与 1:1、9:16 两次独立拍摄的 JPEG 比对。从而能区分控件位置变化、成片与预览错位、实际视场改变。场景需要有辨识度，整个三次拍摄期间机位应保持静止。上述脚本已在随库保存的历史三组照片上复算：9 组预览/成片比对和 6 组跨画幅比对通过，跨画幅中心偏差为 0.00–1.32 像素。[实拍用例](../../app/src/androidTest/java/com/example/ai_camera/camerab/LiveCameraBFlowInstrumentedTest.kt) · [画面比对](../../scripts/check-camera-viewport.py) · [控件与布局回归](../../app/src/androidTest/java/com/example/ai_camera/ui/CameraScreenLayoutInstrumentedTest.kt)
