# 云端构图与滤镜接口 v1

Android 负责选定主体、稳定跟踪、变焦及用本机滤镜生成预览。服务端接收 JPEG，以 `qwen3-vl-plus` 比较实际候选，在内存中保留方案绑定。模型请求采用非思考模式、JSON Object 和显式 JSON 提示词。模型每个阶段只调用一次。[阿里云视觉理解](https://help.aliyun.com/zh/model-studio/vision/) · [结构化输出](https://help.aliyun.com/zh/model-studio/qwen-structured-output)

顺序构图可接收整数 `capture_short_side`，表示参考倍率折算前的拍照视口短边。字段存在时，服务按真实可用短边约束裁切，并保留原取景。相机可为至多三种色调生成试片，原色和所有强度合计至多五张。逐图示例见[专项复盘](../docs/核心决策专项复盘.md)。

## 本机运行

在项目根目录执行下列命令，Python 需要 3.10 或更高版本。服务启动时读取平台工作空间的兼容地址和密钥。

```bash
python3 -m venv ~/.venvs/aicamera-cloud
source ~/.venvs/aicamera-cloud/bin/activate
python -m pip install -r server/requirements.txt
export DASHSCOPE_BASE_URL='https://llm-g7414wx2skr10yo2.cn-beijing.maas.aliyuncs.com/compatible-mode/v1'
read -rs -p '阿里云 API Key: ' DASHSCOPE_API_KEY
export DASHSCOPE_API_KEY
python -m server --port 8787
```

默认监听 `127.0.0.1`。另一终端运行 `curl -fsS http://127.0.0.1:8787/health` 检查服务。USB 调试用 `./scripts/adb.sh reverse tcp:8787 tcp:8787` 把手机的本机端口转发给此服务。这个开发服务的 HTTP 接口可由有网络访问权的客户端直接调用，公网部署时须在前置网关配置 HTTPS 与访问控制。

## POST /v1/composition

Content-Type 为 `application/json`。请求中的 `image_jpeg` 是完整视场、未加滤镜、已转正并按最终照片镜像设置处理的 sRGB JPEG 的标准 Base64 字符串。图像已按最终照片的 ViewPort 画幅裁好。前摄预览与自拍成片镜像不同时，Android 同步翻转图像、主体框和锚点，回传的裁框再映射回预览。所有几何均相对于这张图，原点在左上角。框是 `[left,top,right,bottom]`，点是 `[x,y]`，范围均为 0 到 1。

| 字段 | 示例 | 含义 |
| --- | --- | --- |
| session_id / request_id / revision | `"camera-1"` / `"call-6"` / `6` | 新客户端一并提交。重规划提高版本，滤镜请求沿用方案版本并使用新请求 ID |
| subject_id | `"track_17"` | 当前选定主体的标识 |
| reference_frame_id | `"101"` | 规划参考帧的唯一标识 |
| geometry_version | `"front-rot90-3x4-7"` | 当前镜头、画幅、方向和镜像对应的几何版本 |
| subject_box | `[0.12,0.2,0.32,0.39]` | 此次点选的主体框 |
| anchor | `[0.21,0.27]` | 此帧中实际跟踪的稳定锚点 |
| reference_zoom / zoom_range | `1.8` / `[0.6,6.0]` | 参考帧实际绝对倍率和可用范围 |
| photo_aspect | `0.75` | 转正照片的宽除以高 |
| subject_label / intent | `"person"` / `"保留左边的窗户"` | 可选主体类型与用户意图 |
| selection_source / selection_scope | `"region"` / `"part"` | 来源为检测对象或手选区域，范围为 `whole`、`part` 或 `uncertain` |
| image_width / image_height / image_orientation / mirrored | `960` / `1280` / `"upright"` / `false` | 同组图像元数据，尺寸与 JPEG 一致 |
| render_capabilities | `{"renderer_version":"android-srgb-matrix-v2","recipe_version":2,"filters":[{"filter_id":"WARM_LIGHT","look_id":"warm_soft","family":"warm","default_strength":0.70,"strength_min":0.001,"strength_max":1,"strength_step":0.001}]}` | Android 声明可渲染的非原色配方和强度步进，原色默认支持 |
| required_regions | `[[0.05,0.12,0.18,0.6]]` | 可选的显式保护区域，所有可执行候选均完整包含这些区域 |
| image_jpeg | JPEG 字节的 Base64 | 最长 8 MiB 编码文本，解码图像最多 1600 万像素 |

首轮在同一次模型请求中看完整参考图和定位图，较小或有歧义的点选可附局部。服务保留 `subject_context`，生成多尺度合法裁框，再让第二轮比较真实裁图和各图内的主体坐标。只有原图时跳过第二轮，以 `DEVICE_LIMITED` 或 `NO_BETTER_FEASIBLE_CROP` 保留当前取景。

响应回显绑定和请求身份，并返回 `plan_id`、`decision`、`reason_code`、`reason`、`metrics` 与已校验的 `filter_proposals`。原图 ID 为 `c0`。对可执行裁框 `[l,t,r,b]`，`center` 是框中心，`target_anchor=[(x-l)/(r-l),(y-t)/(b-t)]`，`target_zoom=reference_zoom/(r-l)`。无可执行建议时返回 `need_reframe`，候选 ID 和几何置空。诊断中的 `candidate_audit`、`candidates`、`compared_candidate_ids` 记录生成来源、取舍原因和实际送审集合。

### 水平结构候选实验

候选默认关闭。用 `python -m server --port 8787 --scene-geometry` 在测试实例启用，用 `--no-scene-geometry` 或省略参数并重启即可回到原候选池。开关作用于服务进程，和构图模式一起进入幂等指纹。对照测试应使用独立进程或请求身份。服务重启后，手机从当前参考帧获取新方案。

实验在原候选池生成后读取同一张转正参考帧。只在低分辨率图里找到跨画面、方向一致且足够明显的水平亮度边界时，尝试用同画幅的轴对齐窗口让该边界更靠近三分线。点选主体和保护区继续约束窗口。实验候选要求裁后短边至少 480 个源像素，并为主体留出裁框边长至少 4% 的边距。`c0` 和模型提案保留。候选池满时，只允许替换最后一个规则备选。第二轮按原有提示比较真实裁图。

在 `candidate_audit` 中查 `source=scene_geometry`。`geometry_type`、`confidence` 与 `evidence` 说明观察到的结构，`status` 和 `reason` 记录新增、替换或拒绝。满额替换同时记录旧规则候选。`elapsed_ms` 是几何求解用时，`metrics.stages` 仍只统计模型调用阶段。

固定样片回放使用同一张 JPEG 和同一份首轮提案，在本机生成两组真实裁图和指纹。输出目录需为空。

```bash
python -m tools.cloud_eval.compare_geometry --output artifacts/geometry-replay
```

配置已有的 Qwen 服务环境后，可给命令加上 `--live --max-live-calls 8 --reverse-case building --reverse-case horizon`。脚本仅对候选发生变化的组请求模型，并在指定组中复跑反序。此对照锁定首轮回复，避免把首轮提案的随机变化算在几何候选上。

## POST /v1/composition/select

手机开启实验性联合比较时，在构图请求中设置 `selection_strategy="joint"` 并声明渲染能力。若收到 `decision="compare"`，手机按草案中的裁框和配方渲染试片，以新的 `request_id` 提交本接口。请求沿用原会话、版本和主体绑定，带上草案的 `plan_id`、`source_sha256`、渲染器和配方版本，以及最多六张组合试片。候选须覆盖每个草案裁框并包含整图原色。

服务校验来源和配方，将选中的匿名编号还原为 `candidate_id`、`filter_id` 与 `crop_rect`。手机核对返回的 `draft_id` 和获选组合后执行对齐与变焦，随后仍可用稳定的新帧复核滤镜。[手机请求与回执检查](../app/src/main/java/com/example/ai_camera/cloud/CloudCameraApi.kt) · [服务端联合比较](joint.py)

## POST /v1/filters

构图和实际倍率稳定后传入 `plan_id` 及原方案绑定和版本，再传新 `frame_id`、新帧 `subject_box`、`actual_zoom`、`stable=true`、`source_frame_sha256` 和 `renderer_version`。Android 从同帧生成原色，并优先覆盖至多三种不同的草案风格，有剩余名额时再尝试提议强度的 55%，含原色最多五张实际试片。每张含 `candidate_id`、`filter_id`、`strength`、`image_jpeg`、`image_sha256` 及相同的源帧指纹和渲染器版本。服务核对同帧、版本、实际倍率、渲染参数和 JPEG 字节指纹。原色固定 `NATURAL`、强度 0。比较时附同一主体语义和新帧框，按匿名编号送审并反查实际配方。

响应回显请求及方案绑定。`selected` 是按优先顺序排列的候选数组。不确定或降级时为空，由手机提供原色和手动选择。以下为字段示意，配方参数均查请求内的候选表取得。

```json
{"candidate_id":"warm","filter_id":"WARM_LIGHT","strength":0.7,"reason":"肤色自然，背景高光有层次。"}
```

单进程保留最近 1024 个可执行方案，每个最多有效 30 分钟。服务重启、绑定不符或方案过期返回 409 `PLAN_STALE`，旧版本返回 `REQUEST_SUPERSEDED`。客户端还按本地会话丢弃延迟结果。相同请求 ID 的相同请求可复用结果，缓存命中记为零次实际模型调用。普通拍照可在任何阶段执行。

## 耗时、错误与验证

`metrics.calls` 是实际模型调用次数，`elapsed_ms` 为服务端业务时间，`stages` 记录各轮的用时。版本化请求遇到上游超时、限流、不可用或非法输出时，返回结构化降级原因，并保留原图或原色。参数错误返回 400，JSON 超过 24 MiB 返回 413，超出服务并发返回 503。旧版无请求身份客户端仍可接入，模型错误返回 502。

服务默认给整次构图 36 秒、滤镜 24 秒的预算，同请求的各轮共享预算。可用 `AICAMERA_COMPOSITION_TIMEOUT`、`AICAMERA_FILTERS_TIMEOUT` 调整，需与客户端总时限配合。默认并发为 8，可用 `AICAMERA_HTTP_CONCURRENCY` 调整。日志记录绑定、阶段时间及失败种类。模型密钥和图片保留在必要的处理路径中。

部署用一个 Python 实例承载进程内方案，HTTPS 网关转发到它的 loopback 并实施访问控制。公网 APK 构建时指定 `AICAMERA_CLOUD_URL`，并用脱离 USB 的真机验证计划、变焦、滤镜和保存。

```bash
python -m unittest discover -s server/tests -v
```

测试通过程序生成的色块和固定模型响应验证几何、ID 查表与 HTTP 编解码。真实视觉判断的样例和采样结果由仓库的云端评测记录提供。

## USB 动态回放

使用包含本次 Android 测试源码的构建，提前开启本机服务和 ADB 端口转发。以下命令在小米上以 1.6× 初始倍率回放树冠曲线运镜。可添加 `--build-dir <已验证构建目录>` 复用 APK。多个设备在线时，把 `serial` 替换成 `./scripts/adb.sh devices -l` 列出的目标设备序列号。

```bash
work=$(mktemp -d)
serial=8034feb4
./scripts/run-tracking-eval.sh fixtures --dataset tools/tracking_eval/dataset/curve.json \
  --profile camera --overview --output "$work/fixtures"
./scripts/adb.sh -s "$serial" reverse tcp:8787 tcp:8787
./scripts/run-tracking-eval.sh --serial "$serial" --fixtures "$work/fixtures" --mode step \
  --cloud-backend http://127.0.0.1:8787 --cloud-initial-zoom 1.6 --run-dir "$work/cloud-run"
```

回放在首个连续稳定的同帧 LK 锚点请求一次真实构图；逐帧推进时采用轨迹生成的实际倍率和生产代码的取景框投影，缺少观测时暂停。HTTP 等待期间冻结回放的源时间。后台延迟、硬件变焦延迟及曝光等真实相机行为需通过实拍测量。主机只向设备额外传每帧倍率，独立使用原始轨迹计算取景中心误差。

在 `predictions/step/landscape_curve.json` 查看方案绑定、请求耗时和 `cloud.geometryScore`。每个 `frames[].cloud` 记录可见锚点、虚拟取景中心、实际及目标绝对倍率、暂停原因、方案失效状态及主机误差。在 `evaluation/replay/step/landscape_curve.mp4` 可对照白点、彩环和目标矩形。普通跟踪回放保持原有参数和报告。

2026-12-01 小米 17 Pro 在 64 帧曲线素材上，第 4 帧获得云端方案。两次模型调用分别耗时 6064、3430 ms，手机侧整次 HTTP 请求耗时 9656 ms。在 1.6× 参考帧中，目标中心为 (0.60, 0.40)，LK 锚点约为 (0.734, 0.578)，目标绝对倍率为 2×。取景轨迹变至 1.719×，后续 60 帧虚拟中心与主机独立轨迹的归一化坐标均方根误差为 0.000548，最大为 0.000862。预设轨迹终点仍需校准，所以此次回放验证到引导阶段。[逐帧与方案数据](../artifacts/cloud-eval/curve-replay/predictions/step/landscape_curve.json) · [叠加取景画面的视频](../artifacts/cloud-eval/curve-replay/evaluation/replay/step/landscape_curve.mp4)
