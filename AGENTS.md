# AICamera 开发入口

先按修改目标选目录。Android 相机在 `app/`，端侧决策在 `modules/camera-b-sdk/src/`，云端决策在 `server/`。手机账号、广场、职员网页与团队云鉴权在 `admin_backend/`。[后台与手机联调](admin_backend/README.md)

评测工具在 `tools/`，报告在 `submission/`。模块接口与数据流见[项目架构](docs/项目架构.md)。

使用 `./scripts/fixed-docker-build.sh` 构建。日常构建自动轮换，交付或冻结基线时用 `--archive`。评测引用脚本打印的构建目录，使用相对软链接。一次性中间文件放在任务临时目录，完成后释放。长期保存的证据放在 `artifacts/`。查代码时从对应源码目录开始。[构建与产物保留](docs/开发环境.md#清理与保留)
