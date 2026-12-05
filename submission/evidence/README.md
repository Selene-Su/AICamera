# AICamera 报告证据索引

本次核对日期为 2026 年 12 月 4 日。工作区 `artifacts/` 保存各批次原始材料。第四章的四张取景截图和第六章的三张最终送评拼图已按原字节随报告源码保存。重新克隆仓库后，可按开发文档恢复其余归档。 [材料保留与恢复](../../docs/开发环境.md#清理与保留)

## 版本与交付

| 证据 | 核对结果 | 出处 |
| --- | --- | --- |
| 报告规划基线 | 规划记载的 `3a03845` 对应本地 `origin/main` 引用。核对时本地 `main` 的 `HEAD` 为 `a7bf3efad9903abaed5b55d7daf86ea11c5e4dba`，领先该引用 8 个提交。 | [课程报告规划](../../docs/AICamera_软件工程课程报告规划与准备清单.md) · `git log origin/main..HEAD --oneline` |
| 当前 Android 开发版 | Gradle 配置为 0.8.1，`versionCode` 为 19。ARM64 安装包实物与配套 SHA-256 校验一致。第三轮验收文档记录 APK 对应的功能提交 `ef79112`，以及后续服务和复测提交。 | [应用构建配置](../../app/build.gradle.kts#L59) · [安装包校验文件](../../artifacts/releases/0.8.1/AICamera-0.8.1-arm64.apk.sha256) · [三轮实施包验收](../../docs/三轮实施包验收.md#性能和复现) |
| 历史验收版 | 0.8.0，`versionCode` 为 18，ARM64 安装包为 Android Debug 证书签名。相同构建批次另有通用 Debug 模拟器包及对应 AndroidTest。历史截图来自通用 Debug 模拟器包。 | [0.8.0 交付清单](../../artifacts/releases/0.8.0/release.json) · [模拟器验收记录](../../artifacts/dual-mode-qa/live-camera.md#1745-构建的正式取景复核) |

## 需求、实现与验证

需求编号沿用课程报告规划。源码路径可核对职责和边界，测试记录提供具体版本与环境下的观测。

| 需求 | 实现入口 | 可追溯的验证材料 |
| --- | --- | --- |
| FR-01 普通拍照 | [CameraEngine.kt](../../app/src/main/java/com/example/ai_camera/camera/CameraEngine.kt) · [MainActivity.kt](../../app/src/main/java/com/example/ai_camera/MainActivity.kt#L1502) | [0.8.0 模拟器录像返回后再次拍摄](../../artifacts/dual-mode-qa/release-camera/video-retry/report.json) |
| FR-02 模式选择 | [MainActivity.kt 的 `setAiMode`](../../app/src/main/java/com/example/ai_camera/MainActivity.kt#L1263) | [0.8.0 模式选择界面树](../../artifacts/dual-mode-qa/release-camera/ui-retry/01-mode-picker.xml) · [历史截图](../figures/screenshots/android-mode-picker.png) |
| FR-03、FR-04 主体选择和跟踪 | [GuidanceEngine.kt](../../app/src/main/java/com/example/ai_camera/guidance/GuidanceEngine.kt) · [TrackManager.kt](../../app/src/main/java/com/example/ai_camera/tracking/TrackManager.kt) | [0.8.0 六场景汇总](../../artifacts/dual-mode-qa/release-replay/verified-results.json) · [回放复测入口](../../docs/A模块目标跟踪回放测试.md) |
| FR-05 构图规划 | [端侧 A/B 接口契约](../../modules/camera-b-sdk/docs/API_CONTRACT.md) · [云端请求与响应字段](../../server/README.md#post-v1composition) · [云端 HTTP 路由](../../server/__main__.py) | [0.8.0 端云闭环及逐帧证据](../../artifacts/composition-sim-20261203/README.md) · [0.8.1 第三轮动态回放](../../artifacts/round3/motion/README.md) |
| FR-06、FR-07 取景校准和倍率执行 | [端侧引导](../../app/src/main/java/com/example/ai_camera/camerab/CameraBGuidance.kt) · [云端会话](../../app/src/main/java/com/example/ai_camera/cloud/CloudCameraSession.kt) · [Android 倍率执行](../../app/src/main/java/com/example/ai_camera/MainActivity.kt#L1392) | [0.8.0 端侧取景校准截图](../figures/screenshots/android-guidance.png) · [0.8.1 佩托湖跟随回放运行参数](../../artifacts/round3/motion/follow/run.json) |
| FR-08、FR-09 滤镜预览和保存 | [滤镜控制](../../app/src/main/java/com/example/ai_camera/filter/FilterController.kt) · [照片保存事务](../../app/src/main/java/com/example/ai_camera/camera/PhotoSaveTransaction.kt) | [0.8.0 端侧成片配方与媒体](../../artifacts/dual-mode-qa/release-camera/device-retry/report.json) · [0.8.0 云端成片配方与媒体](../../artifacts/dual-mode-qa/release-camera/cloud-restored/report.json) |
| FR-10 分析降级 | [云端的超时错误与约定](../../server/README.md#耗时错误与验证) · [客户端会话测试](../../app/src/androidTest/java/com/example/ai_camera/cloud/CloudCameraSessionInstrumentedTest.kt) | [0.8.0 分析中按快门](../../artifacts/dual-mode-qa/release-camera/cloud-early-retry/report.json) · [小米 17 Pro 风景回放超时与重跑](../../artifacts/dual-mode-qa/README.md#小米-17-pro-真机) |

软件架构可从[项目架构说明](../../docs/项目架构.md)和[包版本配置](../../gradle/libs.versions.toml)核对。CameraX 对预览、图像分析及拍摄用例的定义见 [Android Developers 文档](https://developer.android.com/media/camera/camerax)。网页原型使用项目自带的固定场景，在浏览器模拟取景和 AI 交互。[网页原型范围](../../prototypes/camera-web/README.md)

## 可引用的验收数据

- **0.8.0 六段模拟器回放。** 端侧与云端逐帧测试均初锁 6/6，两个逐帧组各有 94/377 个可见帧掉线。25 帧/秒实时组有 140/377 个可见帧掉线，调度跳过的 30 帧以 412 帧为总数。三个回放组记录的错换主体帧数均为 0。 [原始汇总](../../artifacts/dual-mode-qa/release-replay/verified-results.json)
- **0.8.0 构建及仪器测试。** 原交付清单记录 312 项 JVM、41 项主机和 12 项后端测试。另一次清理后复验的主机日志记录 44 项。模拟器和小米 17 Pro 的专项日志分别记录 27 项和 25 项通过。真机暗光测试保存原片并打开回看，该次未获得可选滤镜。 [交付清单](../../artifacts/releases/0.8.0/release.json) · [清理后主机日志](../../artifacts/dual-mode-qa/clean-build-host-tests.txt) · [模拟器日志](../../artifacts/dual-mode-qa/clean-build-instrumentation.txt) · [小米专项日志](../../artifacts/dual-mode-qa/release-phone/state-layout-filter.txt) · [暗光记录](../../artifacts/dual-mode-qa/release-phone/device/report.json)
- **三图固定样片比较。** 人像、攀岩、湖景复用同一输入与标注，云端三张共 9 次模型调用。该对照覆盖裁框和渲染，现场曝光、持机移动和物理镜头另有测试入口。 [对照说明以及原始调用和成片索引](../../docs/三图构图与滤镜对比.md)
- **0.8.1 第三轮。** Android 构建保存的 46 份 JVM 测试 XML 共计 323 项，失败、错误和跳过均为 0。后续服务端回归日志记录 40 项通过。最终固定样片盲评记录八组人工评为相当，另有一组输出文件字节相同，结论适用于本批样例。 [JVM 原始结果](../../artifacts/fixed-docker/20261203-194524-6145/checks/test-results/) · [后端回归日志](../../artifacts/round3/blind/tonal-audit/server-tests.txt) · [第三轮验收及固定样片来源](../../docs/三轮实施包验收.md)

## 第四至九章采用的证据

| 报告位置 | 原始记录与复核对象 |
| --- | --- |
| 4.6 界面与交互，6.3 T-04 | 0.8.1 文件后摄露台样例，已采用 [模式菜单](../../artifacts/framing-round2/emulator-terrace-cloud/01-mode-picker.png)、[校准](../../artifacts/framing-round2/emulator-terrace-cloud/04-calibration.png)、[生效风格](../../artifacts/framing-round2/emulator-terrace-cloud/06-live-filters.png)、[回看](../../artifacts/framing-round2/emulator-terrace-cloud/07-review.png)。[云端同次报告](../../artifacts/framing-round2/emulator-terrace-cloud/report.json) · [端侧同场景](../../artifacts/framing-round2/emulator-terrace-auto/report.json) |
| 5.3、5.4、6.4 非 1× 几何与动态状态 | [第二轮小米回归](../../artifacts/framing-round2/phone-tests/verified.txt) · [第三轮独立轨迹与跟随轨迹](../../artifacts/round3/motion/README.md) · [跟随回放逐帧记录](../../artifacts/round3/motion/follow/predictions/step/peyto_pan.json) · [受控会话日志](../../artifacts/round3/motion/session.txt) |
| 6.4 目录保存计时 | 每张附件的报告提供两个计时字段和回看另存的摘要比对结果。[glass](../../artifacts/round3/user-daylight/catalog/glass/render.json) · [parking](../../artifacts/round3/user-daylight/catalog/parking/render.json) · [path](../../artifacts/round3/user-daylight/catalog/path/render.json) · [rice](../../artifacts/round3/user-daylight/catalog/rice/render.json) · [计时入口](../../app/src/androidTest/java/com/example/ai_camera/cloud/LookCatalogReplay.kt) |
| 6.5 盲评图、授权与文件 | [湖面](../../artifacts/round3/blind/final/review/peyto-water.jpg)、[山谷](../../artifacts/round3/blind/final/review/peyto-valley.jpg) 摄影者 Rotem Avi-Tal，CC0 1.0。[餐盘](../../artifacts/round3/blind/final/review/restaurant-dish.jpg) 摄影者 Leongsan Tung，Pexels License。[原图来源清单](../../artifacts/round3/inputs/assets.lock.json) · [匿名列次](../../artifacts/round3/blind/final/answer-key.json) · [27 份导出核验](../../artifacts/round3/blind/final/file-checks.json) · [六组](../../artifacts/round3/blind/final/human-votes-six.json)及[另两组](../../artifacts/round3/blind/final/human-votes-final-two.json)人工记录 |
| 7.2 冻结交付 | [APK 校验文件](../../artifacts/releases/0.8.1/AICamera-0.8.1-arm64.apk.sha256) · [同批签名验证](../../artifacts/fixed-docker/20261203-152004-300623/apk-signature-benchmark.txt) · [构建工具链](../../artifacts/fixed-docker/20261203-152004-300623/toolchain.txt) |
| 8.2 动物几何解析 | [顺序规划失败](../../artifacts/round3/blind/B/plan/cat-full.json) · [联合草案失败](../../artifacts/round3/blind/C/draft/cat-full.json) · [受影响样例复跑](../../artifacts/round3/blind/cat-rerun/) · [最终方案、配方及输出](../../artifacts/round3/blind/final/results.json) |

## 0.8.0 历史截图来源

两图都来自 0.8.0 在 API 37 Medium Phone Android 模拟器上的正式 Android 相机验收。CameraX 文件后摄以项目 `portrait_static` 的固定人像作输入。两张 1080×2400 原始 PNG 均按原字节复制。输入照片为 NASA / Bill Stafford 拍摄的 Jessica Watkins 人像，项目数据清单记载为美国公有领域。 [Android 验收与复跑方法](../../artifacts/dual-mode-qa/live-camera.md) · [照片清单及许可](../../tools/tracking_eval/dataset/README.md) · [NASA 原始照片](https://www.nasa.gov/image-detail/amf-jsc2026e035015_alt/)

| 报告中的文件 | 原始档案 | 所见内容 |
| --- | --- | --- |
| [android-mode-picker.png](../figures/screenshots/android-mode-picker.png) | [01-mode-picker.png](../../artifacts/dual-mode-qa/release-camera/ui-retry/01-mode-picker.png) | AI 菜单显示端侧和云端选项。 |
| [android-guidance.png](../figures/screenshots/android-guidance.png) | [04-calibration.png](../../artifacts/dual-mode-qa/release-camera/offcenter-retry/04-calibration.png) | 端侧构图引导显示彩色目标环、中央白点及对齐提示。 |

## 正式交稿前待补材料

- **成员责任与进度**　核对各工作包的实际负责人、参与人和交接记录。Git 已确认关键提交日期，仍缺各轮计划节点、实际起止日期和交接时间的团队记录。
- **费用与工时**　汇总新增设备和测试材料支出、后端部署费用、模型 API 账单或配额，以及成员投入工时。固定测试的调用记录可佐证用量，实际支出以账单为准。 [固定样片调用及成片索引](../../docs/三图构图与滤镜对比.md)
- **非功能验收目标**　确认目标机型及镜头、画幅组合，以及相应的端到端时延和跟踪失效验收口径。源码配置和已归档的回放指标可用于确定测量方法。
- **现场测试与演示冻结**　仍缺同一台真机在日间、室内及夜间用冻结版完成点选、校准或保留原视野、倍率、快门和回看的录像与成片，也缺冻结版在真机弱网或服务故障时继续拍摄的记录。独立部署还需手机断开 USB 后的 HTTPS 连接及云端辅助证据。现有两张新增日间附件缺机型与原色直出来源记录。现场归档须关联实际 APK 指纹、服务版本和测试条件。 [第三轮现场验收](../../docs/三轮实施包验收.md#现场验收) · [服务启动与部署边界](../../server/README.md)

## 12 月 5 日核心决策专项

固定八图、输入归属及选区以 [清单](../../artifacts/core-decisions/inputs/manifest.json) 为准。两个独立的实验入口分别保留[逐图决策及中间试片](../../artifacts/core-decisions/index.html)和[同一 APK 的回归](../../artifacts/core-decisions/verified/)。成片拼图由 [report_figures.py](../../tools/core_eval/report_figures.py) 从实际 Android 输出生成。报告使用的裁图与滤镜流程图源为 figures/svg/core-framing.svg、figures/svg/core-color.svg，测试表和结论见第六章的专项小节。旧版的实际人工评价保留原分组；本轮尚无独立人工投票。
