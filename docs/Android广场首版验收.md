# Android 主题广场首版验收

2026-12-07 在 `feat/gallery-android` 验证。手机端从确认的设计提交 `e1a4961` 开发，联调使用 `feat/gallery-backend@47bb354` 的 Django 接口和职员审核表单。两台模拟器分别连接独立的本地 SQLite 测试库。[业务及可见性契约](theme-gallery.md) · [账号与团队服务](admin-backend.md)

## 运行入口

安装 Debug APK 后直接进入原生相机。广场、我的、成片投稿共用团队账号。登录页可填团队 HTTPS 地址。USB 调试可用 `adb -s SERIAL reverse tcp:8787 tcp:HOST_PORT`，登录页使用 `http://127.0.0.1:8787`。发布构建可通过 Gradle 属性 `cloudCameraUrl` 设置团队地址。

回看页点选具体版本。已保存的版本可直接投稿，其他版本先保存为本机副本。确认页和上传共用一份纠正方向、重新编码的 JPEG。草稿归属于团队地址和账号，重试使用原提交编号，主动改图、主题或标题后使用新编号。[成片版本模型](../app/src/main/java/com/example/ai_camera/review/ShotReviewModel.kt) · [确认与我的投稿](../app/src/main/java/com/example/ai_camera/gallery/GalleryActivity.kt)

## 构建

仓库指定的 Docker 容器 `aicamera-build` 在本机不存在。本次在指定工作树用 Windows SDK 37、JDK 25 和仓库的 Gradle 9.6.0 wrapper 构建，未修改依赖版本。运行以下四个目标。

```powershell
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :app:lintDebug
```

| 产物 | SHA-256 |
| --- | --- |
| `app/build/outputs/apk/debug/app-debug.apk` | `9986c951e46b1c2e335554ffcb5db951f03dfa643cdb48684d1a7f13ff29cd7e` |
| `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` | `85032ff7b794e8b13c995f497062923db442e473f36bfb0ab351cb11ef91b257` |

四个目标均通过。47 个 JVM 测试类共运行 337 项，失败、错误和跳过均为 0。全应用 Android Lint 报告为 0 个错误、116 个警告。Debug APK 通过 Android SDK 的 v2 签名校验。

## 设备与证据

- **Android 16 / API 36，x86_64。** 首屏为原生 `MainActivity` 和 `CameraScreen`。CameraX 使用模拟器虚拟后置镜头。测试分辨率为竖屏 720 × 1600、横屏 1600 × 720，密度 280 dpi。相机、广场、我的各有独立的读屏名称和选中状态，竖屏三者的实际触控高度均为 84 px，即 48 dp。横屏展开滤镜后快门和底栏仍可用。冷启动、切广场和我的、返回相机、按快门以及从缩略图打开回看均走应用正常入口。
- **Android 13 / API 33，x86_64。** 客户端直接连接真实 Django 服务，使用 A/B 普通账号和独立职员会话。最初发现该设备上的时间解析器拒绝带微秒和 UTC 偏移的登录到期时间。改用带偏移量的日期时间解析后再验证登录与过期。[双账号仪器用例](../app/src/androidTest/java/com/example/ai_camera/gallery/GalleryLiveInstrumentedTest.kt)

### 成片、账号与审核

| 操作 | 实测结果 |
| --- | --- |
| A 拍摄并保存两份调色，再切回第一份 | 系统相册中的原片为 106，暖调柔和为 107，自然清透为 108。回看重新选中 107 后，确认图为 960 × 1280 JPEG。将三图缩至 96 × 96 后逐 RGB 通道计算平均绝对误差，确认图与 107 为 0.190，与 108 为 5.564。通道取值范围为 0–255。 |
| A 旋转、会话到期、用原账号重新登录 | 确认页恢复相同的源 URI、分享文件、主题、标题和客户端提交编号。横屏整图实测 240 × 320 px，保持 3:4，图像下缘与底栏按钮相距 20 px。分享 JPEG 中未检出 EXIF 条目。 |
| A 提交，B 在审核前访问 | A 在「我的投稿」看到作品 1 为待审核。B 访问详情、缩略图、大图，三次均为 HTTP 404。 |
| 职员审核并精选，B 从手机打开详情 | B 在精选筛选下看到作品。服务端展示图同为 960 × 1280，和 A 的确认图按同样口径比较误差为 0.158。 |
| A 确认撤回，B 重访 | A 看到「已撤回」，B 刷新主题后看不到作品，先前可访问的详情、缩略图及大图均返回 404。设备相册中的 107 和 108 仍可读。 |
| 登录过期后改登 B | 设备显示 B 的本人主页。A 草稿的标题、URI、提交编号及私有分享 JPEG 均已清除。 |
| A 查看处置原因 | 用第二份成片 108 创建两条审核记录。A 在自己的详情页分别看到作品 2 的驳回原因与作品 3 的下架原因，B 读取这两件作品的详情和原展示图均为 404。 |
| 飞行模式下按快门并立即点广场 | 交付 APK 在 API 33 启用飞行模式后完成拍摄，访客进入广场登录页。相册新增原片 1000000120，回到相机可从缩略图打开回看。验后恢复设备网络。 |

在 API 33 上，交付 APK 连续跑通四阶段真实接口测试。暖色作品 4 经审核、精选、撤回，冷色作品 5 被驳回，A 可读处置原因。相同编号和内容重试得到同一作品，改内容沿用原编号返回冲突，截止主题拒绝新投稿。B 尝试撤回 A 的作品及访问撤回后的旧图均返回 404。强制终止进程后能够从 Android Keystore 保护的本地存储恢复会话，服务端提前到期后收到 401，清理令牌并可重新登录。

同一套 APK 在 API 33 上另通过 12 项设备回归，耗时 23.327 秒。范围包含七项回看测试、两项原相机布局与调色手势测试，以及导航、草稿隔离、分享图方向与元数据各一项。带 90° 方向、GPS 和动态尾部的源文件生成直立的 800 × 1600 静态 JPEG。删除选中成片后，回看页提示重新选择。

本地工作树的 `artifacts/gallery-android/` 留有原始证据。`verified-build.log` 记录最终构建，`gallery-e2e.json` 记录界面主流程与图像比对，`gallery-live-api33-final.log` 记录四阶段及审核流水，`review-and-camera-instrumentation-delivery.txt` 记录 12 项回归，`offline-capture.json` 记录飞行模式成片。仓库按既有约定忽略本机测试图片和日志。

### 复跑

设备布局、照片版本、分享图与草稿用例在 `app/src/androidTest`。安装同批应用和测试 APK 后，通过仓库的前台仪器运行器执行。[运行器](../scripts/run-device-tests.sh) · [回看测试](../app/src/androidTest/java/com/example/ai_camera/ui/ShotReviewInstrumentedTest.kt) · [分享图测试](../app/src/androidTest/java/com/example/ai_camera/gallery/GalleryShareImageInstrumentedTest.kt)

真实接口用例需要两名专用普通账号、一个征集中的主题、一个已截止主题，以及能执行审核和精选的职员。以下命令在 Bash 下运行，凭证由测试环境传入。每批指定唯一的 `RUN_NAME`，同一批的各阶段沿用它。

```bash
AICAMERA_SERIAL="$SERIAL" ./scripts/run-device-tests.sh \
  com.example.ai_camera.gallery.GalleryLiveInstrumentedTest "$LOG" \
  -e galleryStage "$STAGE" -e galleryAddress "$TEAM_URL" \
  -e userA "$USER_A" -e passA "$PASS_A" -e userB "$USER_B" -e passB "$PASS_B" \
  -e theme "$OPEN_ID" -e closedTheme "$CLOSED_ID" -e runName "$RUN_NAME"
```

先运行 `pending`。在职员网页通过并精选 `<RUN_NAME>-warm`，驳回 `<RUN_NAME>-cool` 并填写原因，再运行 `published`。运行 `prepare-expiry` 后，在独立测试库将 A 当前会话的到期时间调至当前时间，再运行 `expired`。普通相机、相册和本机相片版本无需登录。

本次使用模拟器虚拟镜头和本机真实服务。尚待在物理手机上验证真实镜头切换、持续取景、拍后系统相册回读，并在团队部署的 HTTPS 地址上联合复验账号、审核和撤回。公网网关、正式签名包和供应商模型调用未纳入本次实测。
