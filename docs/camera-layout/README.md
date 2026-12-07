# 相机取景与拍摄边界

在相机顶部展开快捷设置，点「画幅」可以切换 3:4、1:1 和 9:16。9:16 屏幕选 9:16 时，画面延伸到快门和导航后方。20:9 长屏仍显示完整的 9:16 画面，下方多出的空间可放控件。横屏将快门放在右侧，竖屏的 9:16 随设备转为 16:9。深浅主题均用中性暗底标出画面以外的区域。

## 布局与拍照

旧版先留出顶部工具栏、快门区域和底部导航，剩下的取景区高度又被限制在屏宽的 4/3。即使已经选择 9:16，预览也只能在这块较小的区域里再缩一次。浅色主题的大块底色来自这几层布局，等待相机的提示也曾覆盖整个取景框。

现在先由窗口和所选画幅确定最大等比矩形。预览、网格、对焦与 AI 构图引导共用这个矩形。工具、快门、调色托盘和三个导航图标在其上独立布局，避开系统手势区和挖孔。打开调色不会改变取景范围。快门使用白色拍照面和深色外缘，录像与 AI 状态保留各自的颜色提示。

Pixel 相机将 16:9 称为宽幅裁切，4:3 称为完整图像。这里沿用显式选择拍摄比例的方式，保留应用原有的 3:4 默认值。CameraX 使用实测的 `PreviewView.viewPort`，让预览、分析和 JPEG 对应同一传感器区域。切换比例时，快门会等新会话收到相机帧、预览正在播放后恢复。[Pixel 相机画幅设置](https://support.google.com/pixelcamera/answer/2838995?hl=en) · [CameraX 共享取景区域](https://developer.android.com/media/camera/camerax/configuration)

## 原生截图与成片

![浅色标准屏、深色长屏、横屏、调色盘和方形画幅](native-layout.jpg)

| Android 窗口 | 选择宽幅时的取景框 | 宽幅 JPEG（按 EXIF 转正） |
| --- | --- | --- |
| [720×1280 浅色竖屏](native-9x16-light.webp) | 720×1280 | 720×1280 |
| [720×1600 深色竖屏](native-20x9-dark.webp) | 720×1280 | 720×1280 |
| [1600×720 浅色横屏](native-landscape.webp) | 1280×720 | 1280×720 |

另见[调色盘与快门](native-palette.webp)和[方形取景边界](native-square.webp)。横屏截图来自显示旋转 90° 的模拟器。场景由 Android 模拟器的后置虚拟相机提供，JPEG 经应用真实快门保存。实体手机的镜头、打孔和厂商手势栏留待真机复核。

可以打开同一次 9:16 拍摄的[实时预览帧](captures/720x1280-day/9-16-preview.png)和[原始 JPEG](captures/720x1280-day/9-16-original.jpg)，对照书架、窗框和电视边沿的位置。[九对样本及各组尺寸](captures)均随分支保存，可运行 `python scripts/check-camera-viewport.py docs/camera-layout/captures` 复核。虚拟电视内的色块会移动，两帧的取样时间也略有差异。

9 张照片的画幅和 EXIF 转正后的方向均符合预览。以短边的 2%（14.4 像素）为容差，8 组直接通过特征点核对。深色长屏 3:4 的 95 个匹配点覆盖画面 19.5%，低于预设的 20%。对同一原片用独立网格匹配复核，覆盖率为 31%，95% 的匹配点偏差不超过 1 像素。把这张原片平移 43 像素后，网格检查测得 43.01 像素并判为失败。[逐组几何测量](geometry.json)

随后在深色长屏上重新按快门拍摄三张，三种画幅均直接通过原来的特征点判据。其中 3:4 的 109 个匹配点覆盖约 39% 的画面，95% 的匹配点偏差不超过 1.58 像素。[独立复拍结果](repeat-geometry.json)

[AI 推荐托盘截图](native-recommendation-fixture.webp)使用固定人物样片和受控推荐结果。对应的原生交互用例检查推荐出现、选择、调色、收起，以及快门使用的滤镜配方。该截图用于复核按钮和状态切换，云端模型的推荐质量未在本次评测。

## HTML 原型

[单文件界面对照](../../prototypes/ai-camera-ui-rebuild.html)按拍摄任务、成片与广场、运营后台组织入口。目录中每个页面或操作状态列出 Kotlin 实现或 Django 模板。顶部可打开实际运行截图并按原始尺寸查看。交互部分使用离线图片和样例账号。在模拟手机里可以切换画幅、调色、拍摄并回看样片，或继续投稿并在后台查看同一张分享图。

### 快捷设置的毛玻璃与返回

点取景器上方的展开键会打开八格快捷设置。画幅、照片像素、倒计时和定时连拍各有自己的选择页。点外侧取景区域会收起面板。返回键从选择页回到快捷设置，再返回取景。完整设置保留独立页面。

本次专用模拟器的后摄报告一个照片像素选项，默认值为 1.2M，HTML 采用相同样例。Android 会查询当前镜头支持的尺寸。用这台模拟器点取景空白收起快捷设置后，相册图片列表保持一致，重新展开也正常。

原生面板显示时，从 CameraX 已有的缩略帧取样，将画面按实际取景位置缩小、模糊、叠加浅色或深色底，再裁到面板的圆角边界。长屏和方形画幅之外沿用相机底色。这个边界很重要，把图像扩展到框外会让人误判成片范围。[浅色实屏](quick-settings-light.webp) · [深色实屏](quick-settings-dark.webp) · [画幅选择实屏](quick-settings-ratio.webp)

![专用 Android 模拟器上的浅色快捷设置、深色快捷设置与画幅选择](quick-settings-compare.jpg)

HTML 使用浏览器的背景模糊处理本地样片。弹层中的返回、点外收起和键盘操作都可以离线复测。运行 `python scripts/check-design-directory.py` 可检查逐项导航、来源关联、截图解码和跨角色投稿。运行 `python scripts/check-camera-prototype.py` 可检查不同窗口下的取景、弹层和成片像素。[毛玻璃边界的 Android 仪器用例](../../app/src/androidTest/java/com/example/ai_camera/ui/PaletteGlassInstrumentedTest.kt)

| 同一 360×640 浅色窗口 | 修复前 | 修复后 |
| --- | --- | --- |
| 取景 | 固定布局约 360×389，界面没有 9:16 选项 | 选择 9:16 后为 360×640 |
| 截图 | [旧版](prototype-before.jpg) | [新版](prototype-9x16-light.jpg) |

另见[长屏深色](prototype-20x9-dark.jpg)、[横屏方形画幅](prototype-landscape-square.jpg)和[调色盘](prototype-palette-dark.jpg)。浏览器回归使用 Chrome、Python Playwright 与 Pillow，运行 `python scripts/check-camera-prototype.py` 即可复测。

## 复测原生相机

本轮使用 API 36 的 `sdk_gphone64_x86_64` 专用模拟器、320 dpi 和 CameraX 1.6.2。项目固定 Docker 构建服务当时未运行，Debug 与测试 APK 通过项目 Gradle Wrapper、已有 JDK 25 和 Android SDK 缓存构建。JVM 回归运行 47 个测试类，共 338 项通过。

最终 16 项布局、裁切、导航和调色盘仪器回归全部通过。调色动画用例等折叠界面实际提交到窗口后才点按，记录展开和收起两个方向的中间位置。此轮观测的快门行与托盘间距最小为 22 像素。该记录用于验证按钮避让，动画流畅度需在目标手机单独测量。[窗口绘制记录](palette-motion.json)

构建并安装 Debug APK 和配套测试 APK，向应用授予相机权限。在有纹理的静止场景前，让专用测试设备保持固定位置。下例使用 Bash，`AICAMERA_SERIAL` 指向该测试设备，`adb` 与项目脚本须连接同一个 ADB 服务。

```bash
./scripts/fixed-docker-build.sh
case_name=com.example.ai_camera.camerab.LiveCameraBFlowInstrumentedTest#testPhotoRatiosMatchLiveFinderAndSavedJpeg
./scripts/run-device-tests.sh "$case_name" artifacts/camera-layout/live.txt -e captureUi true
adb -s "$AICAMERA_SERIAL" exec-out run-as com.example.ai_camera \
    tar -C files -cf - camera-viewport | tar -xf - -C artifacts/camera-layout
python scripts/check-camera-viewport.py artifacts/camera-layout/camera-viewport
```

仪器用例切换 9:16、1:1、3:4，等待新预览帧，经过窗口点击快门，再从 Android 媒体库读取原片。分析脚本按 EXIF 方向还原 JPEG，在图像中匹配同一位置的特征，核对取景范围和边缘偏移。构图区域有辨识度且相机保持静止，测量才有意义。[实拍用例](../../app/src/androidTest/java/com/example/ai_camera/camerab/LiveCameraBFlowInstrumentedTest.kt) · [画面比对](../../scripts/check-camera-viewport.py) · [控件与布局回归](../../app/src/androidTest/java/com/example/ai_camera/ui/CameraScreenLayoutInstrumentedTest.kt)
