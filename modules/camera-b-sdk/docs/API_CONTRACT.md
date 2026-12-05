# A / B 接口契约 · SDK 3.1.0

A 从包内 `dist/index.js` 导入两个本地函数。先用 `analyzePhoto` 获取倍率与滤镜推荐，再用 `renderLook` 把选中的配方画到 Canvas。SDK 包版本为 3.1.0，`analyzePhoto` 的 JSON 契约仍为 3.0，两个函数的 TypeScript 声明均由 `dist/index.d.ts` 导出。

宿主可通过 `subject.scope` 传递已确认的点选范围（`whole` 整体或 `part` 局部）；省略时沿用整体取景逻辑。Android 用 `rankRenderedLooks` 比较原生试片，先检验画质、去除相近像素，再送至多九张进入 NIMA；均衡模式以 0.045 的相对原色分差决定是否自动切换。诊断回调按调用启用，正常拍摄默认关闭。


## A → B 请求

公开入口为 `await analyzePhoto(pixels, request, options?)`。第一个参数接受转正的 sRGB 像素：`ImageData`、`HTMLCanvasElement` 或 `{ width, height, data }`，其中 `data` 是行优先、紧密排列的 RGBA8 字节数组。第二个参数描述同一帧，第三个可选参数提供资源目录和取消信号。返回值是可序列化的 `BPhotoResponse`；函数由宿主直接调用。

```json
{
  "schemaVersion": "3.0",
  "frameId": "frame-042",
  "timestampMs": 18420,
  "image": {
    "width": 1600, "height": 1200, "orientation": "upright", "colorSpace": "sRGB",
    "zoomRatio": 1, "supportedZoomRatios": [1, 1.25, 1.5, 2], "maxZoomRatio": 2
  },
  "subject": {
    "trackId": "p7", "label": "person",
    "bbox": { "x": 0.42, "y": 0.30, "width": 0.16, "height": 0.40 }
  }
}
```

- `frameId`、转正后正整数宽高必须与实传帧一致。使用同会话的单调毫秒时间戳。输入是当前取景的转正 sRGB 参考帧。传入采集这一帧时的实际 `image.zoomRatio`。
- `bbox` 以转正原图左上角为原点，是归一化的 `x,y,width,height`。主体必须完整在帧内。
- `image.supportedZoomRatios` 指定可用的离散绝对倍率。连续变焦设备传 `image.continuousZoom: true` 和 `image.maxZoomRatio`，以主体占画面比例、留边和像素预算产生候选。两者同时提供时采用离散档位。B 始终保留参考倍率。
- 较小分析图需覆盖同一完整 ViewPort。可选正整数 `image.sourceShortSide` 表示其降采样前的有效短边，缺省使用输入图的短边。
- 一次请求绑定一个主体。用户切换镜头、主体或画幅时使旧分析失效；异步返回还需核对帧 ID 与本次请求标识。

## B → A 一次返回

下面是说明字段的示例分数。两个可见区域均来自同一张 1600 × 1200 的 1× 输入。

```json
{
  "schemaVersion": "3.0", "sourceFrameId": "frame-042", "status": "ok",
  "aspectRatio": "4:3", "recommendedCompositionId": "z2",
  "compositions": [
    {
      "id": "z2", "zoomRatio": 2,
      "crop": { "x": 0.25, "y": 0.25, "width": 0.5, "height": 0.5 },
      "compositionScore": 86.4, "reason": "主体完整，人物更突出。",
      "recommendedLookId": "rose_gold",
      "looks": [
        { "lookId": "standard", "role": "original", "lookScore": 5.12,
          "config": { "presetId": "standard", "paletteX": 0.5, "paletteY": 0.5, "intensity": 0 } },
        { "lookId": "rose_gold", "role": "filter", "lookScore": 5.38,
          "config": { "presetId": "rose_gold", "paletteX": 0.5, "paletteY": 0.5, "intensity": 0.8 } }
      ]
    },
    {
      "id": "z1", "zoomRatio": 1,
      "crop": { "x": 0, "y": 0, "width": 1, "height": 1 },
      "compositionScore": 79, "reason": "保留完整环境。", "recommendedLookId": "standard",
      "looks": [
        { "lookId": "standard", "role": "original", "lookScore": 5.02,
          "config": { "presetId": "standard", "paletteX": 0.5, "paletteY": 0.5, "intensity": 0 } }
      ]
    }
  ]
}
```

| 字段 | A 应怎样使用 |
| --- | --- |
| `sourceFrameId`、`aspectRatio` | 标识帧与拍摄比例，关联本次预览。 |
| `compositions`、`recommendedCompositionId` | 有效结果含 1–3 个不同倍率，首项即首推。ID 只在本响应中引用，按数值字段执行倍率。 |
| `zoomRatio` | 相对于当前相机 1× 的绝对倍率。相机从 2× 切回 1.25× 时设置 1.25，不与当前值相乘。 |
| `crop` | 严格由倍率推导。归一化宽高均为参考倍率除以目标绝对倍率。中心候选左上均为 `(1-width)/2`。在参考帧上制作静态预览或数字裁切导出。 |
| `compositionScore` | 同帧内对原色倍率的构图评分，范围 0–100。对外按返回顺序展示。 |
| `looks`、`recommendedLookId` | 原色固定在第一格，然后最多两款入选滤镜。推荐 ID 可指向原色或滤镜。按当前组的实际浓度应用整份 `config`。 |
| `lookScore` | 对该倍率下实际配方试片的 NIMA 期望分，范围 1–10。缺测为 `null`。模型加载失败时仍可展示几何推荐及原色。 |

## 手机执行与异常

1. 收到同帧的成功响应后，用原始参考帧与每组的 `crop` 绘制倍率缩略图，初始显示原色。
2. 用户选一个倍率，A 向该相机设置绝对 `zoomRatio` 并等待执行结果。设备拒绝或切镜时，读取实际支持范围，用新基准重新分析。相机已应用变焦后只应用所选组的滤镜。再次应用 `crop` 会造成二次放大。
3. 单纯切滤镜只改变 `config`，无需再次变焦或推理。切回 1× 时显式设置 1。工作台静态导出则从原始像素裁一次、上色一次。
4. 输入错误返回 `invalid_input`，分析整体失败返回 `analysis_failed`。A 读取 `reason` 和可获得的 `sourceFrameId`，清除对应请求的旧展示。失败响应 `compositions=[]`、`recommendedCompositionId=null`。主体贴边但原视野可用是正常的单组成功结果。

3.0 替代 2.0 的自由裁框语义。实体相机联调时核对横竖屏、前置镜像、切镜、防抖裁切与最终拍照保存。

## 手动调色和成片渲染

调用 `await renderLook(source, config, targetCanvas, options?)`。成功时 Promise 完成为 `void`，颜色结果在传入的目标画布上。A 可以直接用当前预览源试色，也可以传入原尺寸的未调色拍摄源，将输出交给自己的编码和保存流程。

| 参数 | 调用约定 |
| --- | --- |
| `source: PhotoPixels` | 传转正、未调色的 sRGB 画面，接受 Canvas、ImageData 或紧密排列的 RGBA8 字节，形式与推荐接口相同。宽高须为正整数，面积上限为 1 亿像素。调用前准备好所选倍率的视野，保持源内容稳定直至完成。 |
| `config: FilterConfig` | 复制选中项的 `looks[].config`，保留 `presetId` 及可选的 `lookId`。外部滤镜以 `lookId` 标识具体色表。手调时只覆盖需要修改的数值。 |
| `targetCanvas: HTMLCanvasElement` | 提供独立、可取得 2D 上下文的输出画布。已创建 2D 上下文的画布可以复用；用于 WebGL 或 bitmaprenderer 的画布需另建目标。成功后画布的像素宽高等于 `source.width` 和 `source.height`。预览与保存可各用一个目标。 |
| `options?: {lutBaseUrl?, signal?}` | 色表目录由 `lutBaseUrl` 指定，类型为 `string \| URL`；默认从包内 `assets/luts/` 加载。可传 `AbortSignal` 取消。已有完整配方时可直接渲染。 |

`paletteX`、`paletteY`、`intensity` 均为 0–1 的数值。向右增加彩度，向上减小 Y 并提亮。浓度用于混合原色和调色效果，0 对应未调色画面。恢复推荐时使用该滤镜最初返回的完整配置。手调后，原 `lookScore` 仍只对应推荐的那份配方。

对同一目标画布，只提交最新请求。同一目标上的旧调用或已取消调用以名称为 `AbortError` 的异常拒绝；不同目标各自更新。无效输入、未知滤镜、加载或绘制失败均拒绝 Promise，A 保留已有画面并处理该错误。预览调用与保存调用分别使用自己的画布，A 在点击保存时固定源和配方。

同时支持旧包的宿主可通过模块命名空间检测能力。加载后先判断 `typeof cameraB.renderLook === 'function'` 再启用调色盘，3.0.0 的宿主仍能使用推荐函数。

## 自动选定成片

Android 端侧拍摄向 `analyzePhoto` 提交 `enableGuidance: true`。SDK 在同一张转正参考帧上比较原视野、居中裁框和可移动裁框。移动候选把主体放在三分线附近，也比较保留参考帧留白比例的取景。候选须保留主体边缘、满足设备倍率和裁后分辨率；原图保留为基线。GAIC、NIMA 和主体取景评分共同决定排序。分数相等时优先保留机位。

`compositions` 继续列出原机位倍率及对应滤镜。可选的 `guidance` 包含 `targetBox: [x,y,width,height]`、绝对 `targetZoomRatio`、主轴移动 `direction`、同尺度的 `compositionScore` 与相对最佳中心方案的 `scoreGain`，以及在该偏移裁框上实际评估的 `composition.looks`。只要偏移框的最终分数更高就选择该框。中心方案胜出时 `guidance` 为 null；缺少可信模型评分时自动流程保留参考倍率。`framingStatus` 取 `model` 表示本次构图已完成 GAIC 与 NIMA 评分，`geometry-fallback` 表示使用原位保底。省略开关可使用原有中心取景接口。

A 将选定裁框与同一传感器帧、同一主体的跟踪锚点绑定。保持参考倍率调整取景，把裁框中心对到预览中心。两个轴的偏差各在裁框宽高的 3% 内，实际变焦视野仍能安全容纳主体并连续持稳 450 毫秒后，显示采用倍率的按钮。用户仍可随时按快门。跟踪、镜头回执与当前画面不一致时暂停指引或重新取帧。


## Android 原生配方

正式 Android 宿主使用 `analyzePhoto(..., {framingOnly: true})` 先选取景。宿主从同一未调色裁图调用与成片相同的渲染器生成原色及各风格默认强度的 55% 和 100% 试片。桥接层用 `rankRenderedLooks` 对逐像素对齐的 sRGB RGBA 试片检查新增剪切、饱和度、肤色和中性色变化，并用本地 NIMA 复评。单色风格检查明暗。所选行携带 `recipe`（`look_id`、`strength`、`recipe_version`、`renderer_version`），由 Android 按实际试片配方保存。试片或评分失败时保留构图和原色，并记录 `lookError`。

独立 SDK 的默认调用继续返回 `config`，Android 的 `CloudBaselineReplayTest` 用此入口复测旧版本。
