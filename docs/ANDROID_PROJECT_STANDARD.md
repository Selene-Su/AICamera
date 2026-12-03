# Android 项目搭建与交付规范

本规范用于团队新建 Android 项目。首个提交应让另一位成员从干净检出完成构建、安装和主流程冒烟验证。工程默认从单个 `:app` 模块起步，构建过程可复现，本地只保留当前交付包和正在使用的测试包。

## 工程目录与版本管理

| 路径 | 放什么 |
| --- | --- |
| `README.md` | 项目目标、工具链、环境配置、构建和安装入口、文档索引 |
| `settings.gradle.kts`、`build.gradle.kts`、`gradle.properties` | 模块声明、仓库来源和共享构建配置 |
| `gradlew`、`gradlew.bat`、`gradle/wrapper/`、`gradle/libs.versions.toml` | Gradle Wrapper、分发包校验值和依赖版本 |
| `app/src/main/` | Kotlin 源码、Manifest、资源和应用运行所需的素材 |
| `app/src/test/`、`app/src/androidTest/` | JVM 单测和需要 Android 运行环境的测试 |
| `scripts/`、`tools/` | 团队共用的构建、调试和验证入口，以及按需使用的辅助工具 |
| `docs/` | 架构、接口、开发环境和当前版本验证记录 |
| `artifacts/` | 本地生成的安装包、报告和原始日志，由 `.gitignore` 排除 |

从第一天用 Git 管理代码、文档、Wrapper 文件和构建配置。`.gitignore` 覆盖各模块构建目录、缓存、`local.properties`、本机配置和 `artifacts/`。仓库提供本机配置示例，填写方法写进 `README.md`。密钥、签名文件及密码由约定的安全渠道管理。素材和测试样例保留覆盖应用运行和验收所需的最小集合。大型模型、素材和二进制依赖登记用途、来源、许可证与可核验版本或 SHA-256。

## 模块边界与接口交接

在 `:app` 内先按职责组织包。界面负责展示状态和接收操作，业务逻辑负责规则和状态变化，相机、存储、网络及模型推理等平台能力由各自的实现包管理。先完成一条可运行的主流程，再按独立复用、编译隔离或明确的团队边界拆 Gradle 模块。

跨成员接口在联调前写清以下内容，并由提供方和使用方用同一份样例验收。

- 接口负责人、调用方、版本、输入输出字段、必填条件和一组有效样例。
- 单位、坐标基准、时间戳及数据归属。异步结果需要能关联请求，并定义过期后怎样处理。
- 错误和降级行为、可复现的联调用例及通过条件。需要跨包转换的数据由一处适配，写明维护人。

AICamera 的取景交接约定把算法结果绑定到 `frameId`，坐标以转正后的完整画面为基准，范围为 `0–1`。预览与拍照之间的坐标转换统一由适配层承担。 [AICamera 的 A/B 接口契约](../modules/camera-b-sdk/docs/API_CONTRACT.md)

## 构建入口与环境

每个项目在 `README.md` 登记所用 JDK、Gradle、AGP、Kotlin、Android SDK 及其安装方式，并写明 `minSdk`、`targetSdk`、支持的设备和 ABI。通过 Wrapper 固定 Gradle，依赖版本集中在 `gradle/libs.versions.toml`。升级时验证受影响的测试和设备。仅供调试或测试的依赖声明在对应变体中。引入模型、原生库或新增 ABI 时，记录对交付包大小的影响。

为本地及 CI 提供可复用的命令行入口。对已配置 JDK 和 Android SDK 的单应用工程，基础检查命令如下。Windows 可把 `./gradlew` 换成 `.\gradlew.bat`。

```bash
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug :app:assembleDebugAndroidTest
```

采用 Docker 或 WSL 的项目，在 `README.md` 标明统一入口及环境版本。容器按批次隔离工作目录，SDK 和依赖缓存放在源码树外。构建脚本只传入本次所需源码和配置，导出 APK 及报告时使用唯一批次目录。AICamera 本机入口为 `./scripts/fixed-docker-build.sh`，需要性能采集包时加 `--benchmark`。 [AICamera 开发环境](开发环境.md)

## 验证与交付

| 时机 | 要验证的内容 |
| --- | --- |
| 骨架搭建完成 | 从干净检出执行基础检查，安装到一台受支持的设备或模拟器，走通一条主流程 |
| 功能联调 | JVM 单测覆盖纯逻辑，Android 测试覆盖平台交互，按实际使用场景记录功能验收结果 |
| 正式交付 | 复核版本、签名、权限、目标设备及 ABI、文件大小和 SHA-256。在目标设备安装并验证主流程 |

Debug 供日常安装调试。需要采样时增设 Benchmark 构建。面向用户分发的 Release 使用项目约定的发布签名和包格式。AICamera 的 arm64 Benchmark 使用调试签名，供团队真机验证。验收记录分别写清构建状态、AndroidTest 编译状态、实际运行结果和待验证场景。

每次交付在项目的验证记录里写明 `versionName`、`versionCode`、源码提交、工具链、交付包大小和 SHA-256、目标设备和验收结论。临时构建如果含本地改动，记录源码状态和构建输入指纹。旧版本留验收记录和哈希，版本报告链接指向可长期保留的说明。[AICamera 验证记录](验证记录.md)

## APK 与构建产物保留

| 产物 | 保留标准 |
| --- | --- |
| 当前交付包 | 本地默认只保留一份，放在 `artifacts/releases/<版本>/`。新包完成验收并核对 SHA-256 后，再清理上一版的安装包 |
| Debug、Benchmark 和 AndroidTest | 仅保留当前联调或验收所需的批次。仪器测试期间保留同一批的应用包与测试包，任务结束后清理 |
| 历史验收 | 保留版本说明、结论、关键证据、签名及哈希记录。确需暂存额外 APK 时，记明用途和清理时点 |
| 原始日志、轨迹和研究文件 | 留下能复现问题的时间窗口、摘要或样例。大体积原始数据按实际验证需要保存 |
| 构建目录与缓存 | 导出所需产物和报告后，清理本次构建的临时源码副本和中间产物。复用的 Gradle、SDK 和 Docker 缓存由各环境统一管理 |

每次交付后核对当前包、仍在用的测试批次和占用最大的目录。在 Linux 或 WSL 的项目根目录可用以下命令盘点。

```bash
du -x -h --max-depth=2 . | sort -hr | head -20
if [ -d artifacts ]; then
    find artifacts -type f -name '*.apk' -print
fi
```

## 新项目启动验收清单

- [ ] 从干净检出按 `README.md` 配置环境并运行标准构建，所需凭据可按说明取得。
- [ ] 基础检查通过，应用可以安装，至少一条实际操作路径走通。
- [ ] 分工、接口样例和联调通过条件已登记，另一位成员可以复现验证。
- [ ] 能从提交追溯到验证结果和交付包，历史 APK 按保留标准清理。
