# AICamera 测试图片下载工具

这个工具用于把实施文档列出的固定摄影图片下载成可重复使用的测试输入，并留下字节校验记录。它不调用视觉模型、不渲染滤镜，也不替代手机端验收。

## 环境与运行

在本目录运行以下命令。仓库包含五张固定的 CC0 / CC BY-SA 样片。首次运行下载其余两张 Pexels 原图并核对七张图的 SHA-256。本机校验记录写入 `test-images/`。各图署名见 [测试图片来源](测试图片来源.md)。

要求 Python 3.9 或更高版本，以及 Pillow。Windows PowerShell 和 WSL 都可运行；下面的路径均可改成自己的目录。

```bash
python -m pip install Pillow
python download_test_images.py --manifest manifest.json --output test-images
```

如果系统使用 `python3`，把命令中的 `python` 改成 `python3`。工具默认从脚本旁读取 `manifest.json`。

离线检查已下载的图片：

```bash
python download_test_images.py --manifest manifest.json --output test-images --verify-only
```

仅处理指定图片，ID 来自清单：

```bash
python download_test_images.py --manifest manifest.json --output test-images --ids portrait_window food_restaurant
```

## 清单结构

`schema_version` 为 `1`；`images` 中每项包含 `id`、`filename`、`source_page`、`download_url`、`author`、`license`、`license_url`、`scene`、`checks`。`checks` 是该图片的检查要点字符串数组。可选 `expected_sha256` 可把文件固定到已确认的具体字节版本。

ID 只使用英文字母、数字、下划线和连字符。文件名只使用英文、数字、点、下划线和连字符，并必须是单个文件名。支持 JPEG、PNG、WebP 和 TIFF 单帧图片。下载地址必须使用 HTTPS；原页面和授权信息由维护清单的人核对，工具不会自动判断授权是否适用。

## 校验与复跑行为

- 保留下载的原始字节，不自动改尺寸、不修正 EXIF 方向、不移除 ICC 配置、不重新压缩。图片送进相机回放或渲染前，应在应用输入适配层统一处理方向和色彩空间。
- 校验 HTTP 返回类型、文件可解码性、实际图片格式、实际尺寸、字节数和 SHA-256。默认要求短边至少 480 像素，单文件最多 40 MiB。
- HTML 错误页面、破损文件、动画文件、尺寸不足或文件扩展名与实际编码不符都记为失败，不进入成功清单。
- 下载先写同目录临时文件，校验通过后用原子硬链接创建最终文件。目标已存在时不会覆盖；目标文件系统必须支持硬链接，常见 NTFS、ext4 均支持。若文件系统不支持，工具明确失败，改用支持的目录即可。
- 再次运行会读取 `assets.lock.json`，重新校验已有文件，匹配时跳过网络下载。若文件哈希或下载来源改变，保留现有文件并报错。需要另一个来源或版本时，使用新输出目录。
- 对没有历史校验记录的本地文件，仅证明当前文件可解码并记录哈希，`provenance` 会写为 `local_existing_source_unverified`，不会声称它已从清单网址下载。
- 每次执行生成 `download_errors.json`，其中同时列出本次成功和失败项；有任意图片失败时退出码为 `1`。清单/输出设置错误时退出码为 `2`，全数通过为 `0`。

`assets.lock.json` 保留此前校验记录，失败的项目不会自动删除历史记录。因此判断本次验收是否通过应查看退出码与 `download_errors.json`，不能只看 lock 文件里是否有条目。

## 失败处理

网络限制、403、429 或来源站点不可用会显示为下载失败。换到能正常访问该公开图片站点的网络后重跑即可；不要把网页截图、缩略图或随机照片冒充同一个测试输入。可手动从 `source_page` 下载到清单指定文件名，再运行 `--verify-only`；这种方式会保留“本地来源未验证”的标记，可人工核对来源后补充说明。

公开图库照片可能已被作者后期处理。这套清单用于复现算法行为、发现裁剪/色偏/稳定性问题，不构成原始相机画质或审美提升的标准答案。最终还需要使用目标手机拍摄的、保留原图的测试照片进行检查。
