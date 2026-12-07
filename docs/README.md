# AICamera 开发文档

从[项目架构](项目架构.md)查目录和功能归属，沿一次拍摄找到 Android、端侧 SDK 和云端服务之间的调用关系。手机操作见[项目首页](../README.md)。

## 开发与联调

| 要做什么 | 入口 |
| --- | --- |
| 构建、安装、冻结 APK 或恢复旧批次 | [开发环境](开发环境.md) |
| 修改点选后的构图、对齐或变焦 | [构图算法](构图算法.md) · [A/B 接口契约](../modules/camera-b-sdk/docs/API_CONTRACT.md) |
| 修改滤镜评分、实际试片或成片配方 | [滤镜算法](滤镜算法.md) · [Android 风格目录](../app/src/main/java/com/example/ai_camera/filter/LookCatalog.kt) |
| 单独调试 AI 推理或核对构图、滤镜请求字段 | [云端相机](云端相机.md) · [AI 服务 HTTP 接口](../server/README.md) |
| 让手机或模拟器连接 Django，开通账号、审核投稿或使用团队云 | [启动与联调](../admin_backend/README.md) · [后端逻辑图与权限](admin-backend.md#1-系统边界与选型) |
| 查主题投稿、审核与撤回的交互设计 | [手机与职员网页原型（HTML）](../prototypes/ai-camera-ui-rebuild.html) · [广场接口与导航约定](theme-gallery.md) |
| 复现主体掉线、瞄点漂移或选片差异 | [跟踪回放](A模块目标跟踪回放测试.md) · [固定照片对比](../tools/cloud_eval/README.md) · [端云决策回归](../tools/core_eval/README.md) |
| 查团队新建 Android 项目的约定 | [Android 项目搭建与交付规范](ANDROID_PROJECT_STANDARD.md) |

## 验收与报告

| 批次 | 记录 |
| --- | --- |
| 2026-12-07 · 手机账号与团队后台 | [登录、密码重置与连接实测](../admin_backend/README.md#账号与连接实测2026-12-07)含游客拍照、投稿回流和团队云权限。此前的[Android 广场首版验收](Android广场首版验收.md)记录了首版安装包与两台模拟器的结果。 |
| 2026-12-07 · 原生取景画幅 | [布局截图与成片对照](camera-layout/README.md)可核对取景区域、屏幕方向和保存照片的画幅。 |
| 2026-12-05 · 0.8.1 决策复测 | [核心决策专项复盘](核心决策专项复盘.md) 记录固定样片的端云选框、滤镜排序、交付包复跑及尚未解决的问题。 |
| 2026-12-03 · 0.8.1 三轮实施 | [三轮实施包验收](三轮实施包验收.md) 汇总原生渲染一致性、联合选片、动态回放、用户盲评和现场覆盖范围。 |
| 0.8.0 基线与后续动态回放 | [验证记录](验证记录.md) 收录文件后摄、USB 真机、逐帧跟踪和三图静态对照。 |

课程报告的[章节规划](../submission/REPORT_PLAN.md)和[证据索引](../submission/evidence/README.md)随报告维护。验收页中的 `artifacts/` 链接指向开发机保存的原始材料，存放位置见[清理与保留](开发环境.md#清理与保留)。
