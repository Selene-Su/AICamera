# AICamera 报告修改与复核

本轮将原九章改为八章，先回答拍摄者要决定什么，再解释手机怎样执行建议，以及开发者怎样判断一次修改是否奏效。正文第六章同时保留成功选择与偏离参考目标的输出。[报告主文件](main.tex) · [编译 PDF](build/main.pdf) · [本轮结果入口](../artifacts/report-revision-20261205/index.html)

## 事实与交付基线

| 对象 | 本轮使用及复核入口 |
| --- | --- |
| 工作树 | e519ca84634d73ad472d9e064eaf96f15d985b63 加[运行代码差异](../artifacts/report-revision-20261205/runtime.patch)。任务开始时已有的文档修改见[状态](../artifacts/report-revision-20261205/initial-status.txt)与[差异快照](../artifacts/report-revision-20261205/initial-docs.diff.gz)。 |
| 手机与模拟器安装 | 0.8.1 / 19，通用 Debug；[实际 APK](../artifacts/report-revision-20261205/build/app-debug.apk)。完整 SHA-256 为 21829f8a4786e56e765a915030ae582fa47be28060e5986718af159b0739149b。仪器包 80b63c0d9c2aaa269b3ad24b6084c9b8e0d4b21edd3bf888085f6ad9de4ff579。位于固定构建 20261205-172947-607229，相对软链接已固定；附录和安装命令均使用此批。 |
| SDK / 模型 / 资源 | SDK 3.1.0，JSON 3.0，GAIC MobileNetV2、NIMA MobileNetV1/AVA 通过 ORT Web 1.22.0 WASM。Android 可执行原色与六款目录风格，端侧池 13 张，最多 9 张复评。45 份 LUT 单列为 SDK 资源。[运行文件指纹](../artifacts/report-revision-20261205/build/camera-b-runtime.sha256) · [SDK 整包核验](../artifacts/report-revision-20261205/sdk-check.txt) |
| 服务 | 同一工作树的 Python 服务，最近一次修改可执行服务代码的提交为 e358be0f8331a78f2392a29d5082790c01345876。真实 qwen3-vl-plus，默认顺序流程、场景几何关闭。[实例健康记录](../artifacts/report-revision-20261205/cloud/health.json) · [逐请求记录](../artifacts/report-revision-20261205/cloud/requests.log) |
| 运行入口 | [端侧回放](../tools/cloud_eval/replay-framing-looks.sh) · [云端规划及选片](../tools/core_eval/cloud.py) · [Android 试片与导出](../tools/cloud_eval/round3-device.sh) · [轨迹回放](../scripts/run-tracking-eval.sh)。 |
| 构建与报告 | Android 以 ./scripts/fixed-docker-build.sh --archive 构建并核验。[构建日志](../artifacts/report-revision-20261205/build.log)。报告在 submission 内以 ./scripts/build.sh 和 ./scripts/check-pdf.sh 编译、渲染、检查；源文件包保留随报告使用的图和参考文献。 |
| 历史对照 | 旧 ARM64 包属于 12 月 3 日的演示记录。12 月 5 日早先的通用 Debug（9b27f21e…）是本轮修订前的设备包。两者保留各自的同版本回执；本轮新图和安装入口只引用本轮冻结包。 |

## 章节迁移与取舍

| 原位置 | 现位置 | 修改依据 |
| --- | --- | --- |
| 摘要、原第 1 章 | 摘要、新第 1 章、第 2 章 | 用猫头与整猫引出构图和色彩；压缩产品比较，移走版本清单。把可行性放到需求、约束及技术选择之后。 |
| 原第 3 章需求 | 新第 2 章 | 保留用例、FR-01–10 与 T-01–05 追踪矩阵，把工程验收与摄影效果分开；补模型上游、接入风险、资源与人工成本边界。 |
| 原第 2 章过程、原第 8 章部分维护 | 新第 3 章、第 5 章与第 7 章 | 从迭代与工作包写到实际失败。12 月 1 日三图、3 日配方与非一倍回放、5 日局部意图与强度筛选按记录先后排列。 |
| 原第 4、5 章 | 新第 4、5 章 | 用六模块解释共享相机执行，两条决策路线按模式分支；保留几何、时序、颜色复核及保存事务，压缩 CameraX 通用设置。 |
| 原第 6 章 | 新第 6 章与附录 | 按固定图片、可控轨迹、文件后摄、真机分清待测对象；新四例在正文，历史匿名评审、旧版比较、组件断言和导出计时移到附录。 |
| 原第 7、8、9 章 | 新第 7、8 章 | 部署和维护合章，以唯一安装包收束。总结归纳实际能力、AI 判断的边界和下一步实拍；目录只到节。 |

## 本轮实测与修订

四份[运行前锁定卡片](../artifacts/report-revision-20261205/locked-cards/)先于设备回放生成。[案例及全尺寸结果清单](evidence/public-cases/case_manifest.json)分别连接源图、候选、配方、原生试片、端侧和云端成片。每例在每条路线各有一次本轮最终自动结果；云端各两次规划调用和一次试色调用。只有静态回放的目标倍率，没有真实镜头确认值。四例均无用户手动改选、无独立人工投票。分歧包括池鸭的喙前空间及长椅的环境色；云端猫头保留整图，山湖收紧后减少了倒影。旧八份人工“相当”是另一批次的一位评审者针对各自文件所作的评价。

唯一产品改动发生在端侧试片排序。在同一渲染池内先检查新增剪切通道，再给不同风格和强度分配复评预算。山湖强档剪切占 3.518%，轻档占 0.702%；轻档重新进入排序并通过原生复核。没有改变构图、检测模型、评分门槛、最大复评数或云端服务。双苹果依然只保护单一选区，保留关系不足；本轮没有为单图新增专用条件。

测试入口补出同一次 C/R 的四格 JPEG，统一走 Android PhotoStore.renderReview；同时修正首次回放缺少 files 父目录、打包输入软链接时设备拿不到 JPEG 两个实际遇到的准备问题。[软链接输入复测](../artifacts/report-revision-20261205/transfer-retest.txt) 的山湖成片与正式回放字节一致。

[八图回归](../artifacts/report-revision-20261205/regression-summary.json)对照了每例的获选视野与固定一倍视野：208 张原生试片逐字节相同，所有最终裁框相同，每种视野复评总数均为 72。两种视野都仅山湖的获选 JPEG 变化。JVM 323 项通过，Lint 成功，构图/会话/试片/存储仪器回归 29 项通过。[机器可读基线](../artifacts/report-revision-20261205/baseline.json) · [Android 回执](../artifacts/report-revision-20261205/integration.txt)

同批 APK 另跑通了端侧 CameraX 文件后摄的自动首选拍摄。露台从点选到可选卡片 11.359 秒，快门未手动改选，实际保存层次黑白 100% 和原片，并回到相机。[同次状态](../artifacts/report-revision-20261205/file-camera/report.json) · [原片和副本摘要](../artifacts/report-revision-20261205/file-camera/files.json)。

## 图版与待补证据

历史露台底图的独立分发授权待核，PDF 的界面图改用注明 NASA 来源的历史文件后摄截图。F01 已有猫头三格，F02 和 F04 提供核过数据的底稿，F03 为文字占位，三者优先交人工精排。F05 是真实强弱试片，F06 是固定 C/R 的原生四格。F07 的 C01、C02 待用户实拍。成员责任、工时、账单和跨设备性能没有虚填。现场镜头、独立网络与人类审美偏好分别登记。[逐图说明](figure_briefs.md) · [图片署名与许可](assets_attribution.md) · [校园实拍交接](campus_capture_brief.md)

## 交付文件

[定稿 PDF](build/main.pdf) · [可重编译的 LaTeX 源文件包](../artifacts/report-delivery-20261205/AICamera-report-source.zip) · [公开案例与回归证据包](../artifacts/report-delivery-20261205/AICamera-case-evidence.zip) · [两个压缩包的 SHA-256](../artifacts/report-delivery-20261205/SHA256SUMS)。两个包可以解到同一目录以保留交叉链接。案例包在 artifacts/report-revision-20261205/index.html 提供离线看图入口。露台输入、截图和导出照片只保留在项目工作区，证据包内提供操作记录与文件指纹。[此次测试的 APK](../artifacts/report-revision-20261205/build/app-debug.apk) 单独交付。
