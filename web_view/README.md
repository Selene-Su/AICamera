# AICamera 交互原型

用于体验拍照、录像、AI 构图、回看与编辑。原型使用内置示例画面模拟相机和 AI，照片与视频保留在本次浏览会话中。

## 打开原型

1. 解压整个 ZIP，进入包含 `index.html` 的 `原型` 文件夹，在此处打开终端。
2. 使用 Python 3 启动本地预览。Windows 运行 `py -3 -m http.server 4179 --bind 127.0.0.1`，macOS 或 Linux 运行 `python3 -m http.server 4179 --bind 127.0.0.1`。
3. 保持终端打开，在电脑浏览器中打开[交互工作台](http://127.0.0.1:4179/)或[手机尺寸预览](http://127.0.0.1:4179/?view=phone)。所有素材随包附带，断网也能体验。验收结束后按 `Ctrl+C` 停止服务。

验收近期改动可直接打开 [HDR 快捷设置](http://127.0.0.1:4179/?view=phone&state=tools) 查看自动档字标，或打开[录像模式](http://127.0.0.1:4179/?view=phone&state=video) 检查取景对齐、录制并回看成片。

## 云端模式演示

在取景页点 **AI → 云端模式**，再点示例画面中的人物或物体。对齐彩环后点建议倍率，等画面稳定即可预览滤镜并拍摄。工作台的「移动至建议位置」可代替拖动取景，「模拟断网」可检验云端规划及滤镜推荐的暂停、恢复。点 **AI** 退出本次辅助，再次点开可改选端侧模式。演示使用浏览器内置场景，无需 API Key。[直接体验云端点选](http://127.0.0.1:4179/?view=phone&state=guiding&ai=cloud) · [查看滤镜卡片](http://127.0.0.1:4179/?view=phone&state=ready&ai=cloud)

## 文件分区

| 位置 | 用途 |
| --- | --- |
| [index.html](index.html) · [app.js](app.js) | 页面入口与交互状态 |
| [ai-films.js](ai-films.js) · [scene-subjects.js](scene-subjects.js) | AI 滤镜推荐与场景主体识别模拟 |
| [styles.css](styles.css) · `camera-*.css` · [composition.css](composition.css) | 工作台、相机控件与构图辅助的样式 |
| [assets/](assets/) | 场景素材、相机控件与图标，附[图标许可](assets/icons/LICENSE) |
