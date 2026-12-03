# B 模块接入指南 · SDK 3.1.0

B 用 `analyzePhoto` 分析一张相机参考帧，返回可执行的倍率及各档的配方。用户选定倍率和滤镜后，A 用 `renderLook` 从未调色像素生成预览或待保存画面。SDK 包版本为 3.1.0，推荐请求与响应的 `schemaVersion` 仍为 `'3.0'`。模块在支持 ES modules、Canvas 2D、WebAssembly SIMD 与 Web Crypto 的浏览器或 Android WebView 中运行。

## 最小调用

保留包内目录结构，将整个包挂载在宿主可访问的安全同源地址。下面假设挂载点是 `/camera-b/`。入口为 `dist/index.js`，TypeScript 声明位于 `dist/index.d.ts`。

```js
import { analyzePhoto } from '/camera-b/dist/index.js'

// frame 来自 A，包含一次采样的当前倍率下的原始像素和同帧元数据。
export async function recommend(frame, subject, supportedZoomRatios) {
  const pixels = { width: frame.width, height: frame.height, data: frame.rgba }
  const request = {
    schemaVersion: '3.0',
    frameId: frame.id,
    timestampMs: frame.timestampMs,
    image: {
      width: pixels.width, height: pixels.height,
      orientation: 'upright', colorSpace: 'sRGB', zoomRatio: frame.zoomRatio,
      supportedZoomRatios
    },
    subject // 例 { trackId: 'p7', label: 'person', bbox: { x: .42, y: .30, width: .16, height: .40 } }
  }
  return await analyzePhoto(pixels, request)
}
```

| 输入 | 约定 |
| --- | --- |
| 图像 | 可传 `ImageData`、`HTMLCanvasElement` 或 `{width,height,data}`。原始缓冲用 `Uint8Array` / `Uint8ClampedArray`，每个像素依次为 RGBA 四字节，按行连续，无额外行填充。A 先转正并转换成 sRGB。 |
| 主体 | 传同帧的 `trackId`、`label` 和归一化 `bbox`。坐标原点在转正画面左上方。 |
| 设备 | 相机连续变焦可传 `image.continuousZoom: true` 和 `image.maxZoomRatio`。仅支持离散档位时传 `image.supportedZoomRatios`。 |

传入像素的宽高必须与请求完全一致，面积上限为 1 亿像素。调用时先固定当前像素、帧号、主体和倍率条件，之后 A 可以复用相机输入缓冲区。评分使用最长边至多 1600 像素的内部预览，较小分析帧需覆盖完整参考视野。`image.sourceShortSide` 指定该视野降采样前的有效短边，用于检查裁后 480 像素下限。省略时使用传入像素的短边。

## 读取结果

先检查 `status` 和 `sourceFrameId`。成功时，`compositions` 是按构图分排列的 1–3 档倍率，`recommendedCompositionId` 指向首推。每档的 `looks` 包含原色和最多两款滤镜；`recommendedLookId` 标识该档推荐的配方。

```js
const response = await recommend(frame, subject, [1, 1.25, 1.5, 2])
if (response.status === 'ok' && response.sourceFrameId === frame.id) {
  const choice = response.compositions[0]
  const look = choice.looks.find(item => item.lookId === choice.recommendedLookId)
  // 给 A 的相机控制层：choice.zoomRatio
  // 给 A 的调色层：look.config
  // 如需在参考帧上复现预览：choice.crop
}
```

`compositionScore` 比较同一帧的原色倍率，范围 0–100；`lookScore` 评价已调色试片，范围 1–10，美学缺测为 `null`。中心固定时，较高倍率可能截断主体，此时单独保留参考倍率 是正常结果。真实相机已变焦时只需上色，再对画面应用 `crop` 将重复放大。每个失败结果使用 `status` 与 `reason` 描述原因。

## 渲染所选滤镜

A 先准备好**当前倍率下未调色的像素**。静态照片按所选组的 `crop` 从参考帧裁一次。相机已经执行 `zoomRatio` 时，直接传这一倍率下的未调色帧。预览可用较小的图，保存时传当前视野的原尺寸照片；每次使用独立、可取得 2D 上下文的目标画布。渲染输入面积上限为 1 亿像素，设备内存和画布尺寸也可能限制可处理的分辨率。输出的像素宽高与此次传入的源图一致。

下面的函数直接使用 `group.looks` 中用户点选的 `look`。A 在换滤镜或换源图时重新绑定，保留完整配方，使外部滤镜的 `lookId` 和推荐浓度随同使用。

```js
import { renderLook } from '/camera-b/dist/index.js'

export function bindLook(look, previewSource, previewCanvas, lutBaseUrl) {
  const initial = { ...look.config }
  let current = { ...initial }
  const options = { lutBaseUrl }
  const refresh = () => renderLook(previewSource, current, previewCanvas, options)

  return {
    refresh, // 首次选中滤镜时调用
    move(x, y) {
      current = { ...current, paletteX: x, paletteY: y }
      return refresh()
    },
    setIntensity(value) {
      current = { ...current, intensity: value }
      return refresh()
    },
    reset() {
      current = { ...initial }
      return refresh()
    },
    async renderForSave(captureSource, outputCanvas) {
      await renderLook(captureSource, { ...current }, outputCanvas, options)
      return outputCanvas // A 编码像素并写入相册
    }
  }
}
```

拖动坐标和浓度均为 0–1，向右增加彩度，向上（Y 变小）提亮。浓度为 0 时显示当前倍率的原色。渲染可独立调用，已有完整配方时可以直接从这一步开始。

所有渲染动作返回 Promise。手势更新同一目标时，新的请求取代旧请求。A 应处理返回的 Promise，忽略名称为 `AbortError` 的过期或已取消请求，并把其他错误提示给用户重试。A 在调用完成前保持源图内容和尺寸稳定，使用独立的目标画布。切换来源或退出页面时，也可向 `renderLook` 的第四个参数传入 `signal` 来取消在途操作。

若同一宿主也会加载历史 3.0.0 包，改用 `import * as cameraB from '/camera-b/dist/index.js'`，检测 `typeof cameraB.renderLook === 'function'` 后再启用调色盘。

## 资源与手机宿主

`assets/photo-models/` 提供 GAIC、NIMA 和配套 WASM，`assets/luts/` 提供滤镜查找表。默认随 ES 模块入口定位。移动资源后，在 `analyzePhoto` 第三个参数中设置 `modelBaseUrl` 和 `lutBaseUrl`，例如 `{modelBaseUrl: '/b-models/', lutBaseUrl: '/b-luts/'}`。调用 `renderLook` 时在第四个参数中传同一个 `lutBaseUrl`。目录内保留原文件名。通过 HTTPS、本机回环地址或 Android 内置静态资源的安全源提供这些文件时，照片可在设备上完成推荐与调色。

Android 原生项目可以用 WebView 做 JS 执行容器，将转正后的像素与请求送入上述函数，接收可 JSON 序列化的结果。相机预览、拍照保存、像素传输方式和镜头控制由宿主 A 管理。若采用直接 Kotlin / JNI 调用，需另行提供针对该运行时的适配。

完整的字段表、异常和可核对的 JSON 示例随包放在 `docs/API_CONTRACT.md`。

## 使用随包源码

直接集成时保留 `dist/` 和 `assets/` 的相对位置即可。需要修改算法时，从包内 `src/sdk/index.ts` 进入，使用 Node 22.12 或更高版本，在解压目录执行 `npm ci` 和 `npm run build` 重新生成 `dist/`。安装构建依赖需要可用的软件包源或已有本地缓存。运行预编译模块所需的模型、滤镜和 WASM 已随包提供。各资源的版本、来源、许可及摘要见 `ASSETS.json`，全部交接文件的校验清单为 `SHA256SUMS`。
