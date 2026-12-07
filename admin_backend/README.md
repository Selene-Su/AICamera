# 团队后台与手机联调

普通拍照、保存到相册和端侧 AI 都在手机上运行。游客可联网浏览已审核且公开的作品。投稿、撤回、查看自己的记录及调用团队 AI 需要相机账号。职员在电脑浏览器打开 `/admin/` 管理账号和审核作品。

Android → Django 是第一段连接，承载账号、广场和团队 AI 接口。Django → 模型供应商是第二段连接，仅在调用团队 AI 时使用。开发机运行 `python -m admin_backend` 即可提供完整的第一段。单独运行 `python -m server` 提供 AI 开发接口。两种服务都有 `/health`，用 `/v1/gallery/themes` 返回的 JSON 确认连上了 Django。[后端逻辑图](../docs/admin-backend.md#1-系统边界与选型) · [新模块的接入位置](../docs/admin-backend.md#新模块的接入位置)

## 启动

在目标仓库根目录打开 Windows PowerShell。全新联调用以下命令创建隔离数据目录。若要升级原后台，先停止使用该库的实例，备份整个数据目录，再将 `AICAMERA_DATA_DIR` 指向原目录执行迁移。已有职员可跳过创建账号。

```powershell
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r admin_backend/requirements.txt
$env:AICAMERA_DATA_DIR = Join-Path $env:LOCALAPPDATA 'AICamera\account-dev'
.\.venv\Scripts\python.exe manage.py migrate
.\.venv\Scripts\python.exe manage.py createoperator gallery-staff accounts themes review audit
.\.venv\Scripts\python.exe -m admin_backend --port 8787
```

按提示设置职员密码，在管理后台「用户管理」开通普通相机账号，再在「主题管理」发布主题。相机用户忘记密码时，有账号管理权限的职员可在用户详情的「重置登录密码」里输入两次新密码。提交后该账号在各台手机上的旧凭证全部失效，职员操作记入审计。以后每次打开新终端，先设置相同的数据目录，再执行启动命令。Ctrl+C 停止服务。迁移后旧作品保持仅登录可见，新版手机在投稿确认页说明公开范围。

### 用 USB 真机或 Android Studio 模拟器连接

电脑浏览器打开 [职员管理后台](http://127.0.0.1:8787/admin/)。另开 PowerShell，连接已开启 USB 调试的手机并在手机上授权，或启动模拟器。下面的 SDK 和 JDK 路径适用于本开发机，换电脑时改为本机安装位置。安装包使用仓库的 Gradle wrapper、SDK 37 和 JDK 25。

```powershell
$base = 'http://127.0.0.1:8787'
Invoke-RestMethod "$base/health"
Invoke-RestMethod "$base/v1/gallery/themes"
$env:ANDROID_HOME = 'D:\Software\AndroidStudioPanda2\sdk'
$env:JAVA_HOME = Join-Path $env:USERPROFILE '.gradle\jdks\eclipse_adoptium-25-amd64-windows.2'
.\gradlew.bat :app:assembleDebug
$adb = Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe'
$adbPort = 5049   # 本机专用 SDK ADB 服务端口。标准安装一般为 5037。
& $adb -P $adbPort devices -l
$serial = Read-Host '输入上面列出的目标设备序列号'
& $adb -P $adbPort -s $serial install -r .\app\build\outputs\apk\debug\app-debug.apk
& $adb -P $adbPort -s $serial reverse tcp:8787 tcp:8787
& $adb -P $adbPort -s $serial reverse --list
```

手机里的 `127.0.0.1` 指手机自身。上面的 `reverse` 把设备端 8787 接到运行 ADB 服务的开发机端口。若开发机 8787 已占用，另用隔离库启动 `--port 18787`，电脑探活与网页改用 18787，映射改为 `reverse tcp:8787 tcp:18787`，手机仍填 `http://127.0.0.1:8787`。结束联调用 `& $adb -P $adbPort -s $serial reverse --remove tcp:8787`。断线重连后用 `reverse --list` 复查。

Debug 包默认使用上述回环地址。若需修改，在「广场 → 设置广场地址」或「登录相机账号 → 连接设置」填团队服务根地址，再打开主题检查列表。模拟器也走相同的 ADB 转发。Android 的地址校验和网络策略仅允许 `127.0.0.1`、`localhost` 使用 HTTP，直接填 `http://10.0.2.2` 或局域网 IP 会被拒绝。手机浏览器能访问只证明网络通路，最后还需在 App 内打开广场核对作品。

### 脱离开发机使用 HTTPS 与团队 AI

正式服务使用可信证书的 HTTPS 网关，保留原始 Host，将流量转发到服务器本机的 Django 端口。后端进程设置 `AICAMERA_HTTPS=1` 和 `AICAMERA_ALLOWED_HOSTS=实际团队域名`。已有 APK 可在广场或登录页的「连接设置」填写团队 HTTPS 根地址。预置到包内可在 PowerShell 运行 `.\gradlew.bat "-PcloudCameraUrl=https://camera.example.org" :app:assembleDebug`，将示例域名换成团队实际部署的域名。固定 Docker 构建使用环境变量 `AICAMERA_CLOUD_URL`。[构建入口](../docs/开发环境.md)

要验证团队推理，后端进程还需配置 `DASHSCOPE_API_KEY`，然后重启。普通远端版默认使用当前团队地址。在相机选「AI → 云端模式」，手机先用 `GET /v1/auth/me` 检查账号。游客进入登录页，成功后回到取景器，再点选当前主体发起分析。此时去后台「近期请求」核对账号、路由、结果和模型调用次数。若账号团队云权限已停用，手机提示原因，广场和本机拍照仍可使用。独立 AI 开发服务对账号接口返回 404，手机会再检查其 `/health`。自定义的其他 AI 地址不会收到团队令牌，个人云构建有独立的内置推理入口。[相机云端模式](../docs/云端相机.md)

<details>
<summary>用电脑代替手机测试登录、投稿及接口返回</summary>

在第二个 PowerShell 窗口执行。输入相机账号，密码仅用来向本机服务登录。

```powershell
$base = 'http://127.0.0.1:8787'
$camera = Get-Credential -Message '输入相机账号'
$login = @{username=$camera.UserName; password=$camera.GetNetworkCredential().Password} | ConvertTo-Json
$session = Invoke-RestMethod "$base/v1/auth/login" -Method Post -ContentType 'application/json' -Body ([Text.Encoding]::UTF8.GetBytes($login))
$auth = @{Authorization="Bearer $($session.access_token)"}
Invoke-RestMethod "$base/v1/auth/me" -Headers $auth
$themes = (Invoke-RestMethod "$base/v1/gallery/themes" -Headers $auth).items
$theme = $themes | Where-Object status -eq open | Select-Object -First 1
$file = Read-Host '输入本地 JPEG 的完整路径'
$submission = [guid]::NewGuid().ToString()
curl.exe -sS -H "Authorization: $($auth.Authorization)" -F "theme_id=$($theme.id)" -F "title=Campus" -F "audience=public" -F "image=@$file;type=image/jpeg" -F "client_submission_id=$submission" "$base/v1/gallery/works"
Invoke-RestMethod "$base/v1/gallery/me/works" -Headers $auth
```

用同一账号、编号、标题、主题和同一文件重复执行 `curl.exe` 行即可重试。首次返回 201；重试返回 200 和这件作品的当前状态，改动内容返回 409。退出本次手机会话用 `Invoke-RestMethod "$base/v1/auth/logout" -Method Post -Headers $auth`。

## 路由

| 方法 | 路径 | 联调约定 |
| --- | --- | --- |
| GET | `/health` | 匿名探活，含模型名称 |
| POST | `/v1/auth/login`、`/v1/auth/logout` | 登录 JSON 使用 `username,password`，得到 7 天 Bearer；登出撤销当前令牌 |
| GET | `/v1/auth/me` | 返回 `user.id, username, cloud_enabled` |
| GET | `/v1/gallery/themes`、`/v1/gallery/works` | 游客可浏览公开作品，登录后也可浏览仅成员可见的已发布作品。作品列表每页 20 件 |
| POST | `/v1/gallery/works` | 登录后上传 `theme_id,title,image,client_submission_id`。显式传 `audience=public` 表示审核后向游客公开，省略时仅登录成员可见。静态 JPEG ≤ 2 MiB、≤ 800 万像素 |
| GET | `/v1/gallery/works/{id}`、`/v1/gallery/works/{id}/image?size=thumb` 或 `size=display` | 详情、缩略图、展示图沿用各作品的可见范围，撤回后旧图片链接返回 404。缓存指令为 `private, no-store` |
| GET / POST | `/v1/gallery/me/works` / `/v1/gallery/works/{id}/withdraw` | GET 查看自己各状态投稿，POST 撤回自己的作品 |
| POST | `/v1/composition`、`/v1/composition/select`、`/v1/filters` | Bearer 加现有相机 JSON，必须有 `session_id, request_id, revision`；服务端按令牌归属账号 |
| GET / POST | `/admin/` | 职员使用同源 Cookie，写操作需要 CSRF；在「概览」可按北京时间自然日点进请求记录 |

</details>

### 联不通时查哪里

| 现象 | 下一步 |
| --- | --- |
| `/health` 成功，`/v1/gallery/themes` 返回 404 | 核对启动模块与网关路由，连接运行 `admin_backend` 的主机端口。 |
| 登录返回 401 `INVALID_CREDENTIALS` | 核对相机账号、密码和团队地址。职员账号使用网页入口。 |
| 其他请求返回 401 `AUTH_REQUIRED` | 公开页刷新为游客范围。私有页用原账号重新登录可回到原投稿或详情，提交和撤回仍由用户确认。换账号会清除前一账号的私有草稿。云推理需重新点选当前主体。 |
| 推理返回 403 `CLOUD_DISABLED` 或 503 `CLOUD_UNAVAILABLE` | 403 在管理后台检查该账号的团队云权限。503 查看返回的 `error` 并核查模型密钥、服务日志。账号与广场可以独立联调。 |

<details>
<summary>服务运行参数及完整回归命令</summary>

- `AICAMERA_DATA_DIR` 指定持久目录，默认是仓库根目录的 `.gallery-data`。该目录保存数据库、Django 签名密钥、进程锁和收集的网页静态资源。备份时停服务并保护整个目录。
- `DASHSCOPE_API_KEY` 与可选的 `DASHSCOPE_BASE_URL` 供团队推理进程读取。启用后重新启动，在「用户管理 → 账号详情」或「概览 → 近期请求」核对路由、结果、耗时、缓存命中和实际模型次数。每个已识别账号的请求尝试各记一行；中断后无法确认的模型次数显示为未知。
- 默认地址为 loopback，AI 容量由 `AICAMERA_HTTP_CONCURRENCY` 控制，默认 8。Waitress 另留 4 个请求线程供管理页等请求使用。同一数据库的第二个团队实例会退出。
- HTTPS 部署由网关终结 TLS 并转发至此 loopback 端口。设置 `AICAMERA_HTTPS=1` 和 `AICAMERA_ALLOWED_HOSTS=团队域名`，保留原始 Host，按真实客户端地址在网关限流。服务端手机登录另按来源和账号限制连续失败。公网只转发团队入口 `python -m admin_backend`。
- 网关与上游按 24 MiB AI JSON 上限和各阶段超时配置。Waitress 在将请求交给 Django 前会缓冲请求体，超限或未传完的请求可能在传输层返回普通 413 或断连，手机应能处理非 JSON 响应。尚未到达 Django 鉴权的请求没有账号流水。应用层会记录进入该层、可归属到账号的请求。
- 手机只发送主动投稿的分享图和用户发起的云推理请求。后台展示的云流水仅保存白名单元数据。撤回在同一数据库事务里删除展示图和缩略图，已经保存在收件手机上的副本须由该用户管理。

## 回归

```powershell
.\.venv\Scripts\python.exe manage.py test admin_backend
.\.venv\Scripts\python.exe -m unittest discover -s server/tests -q
.\.venv\Scripts\python.exe manage.py makemigrations --check --dry-run
```

后台测试覆盖双账号发布与撤回、受控读图、幂等重试、真实 SQLite 并发、职员表单和权限、团队 AI 隔离与统计。重启测试在临时目录运行 Waitress，使用固定模型响应，在处理中终止进程，再验证会话与作品持久化、遗留请求结算和旧方案失效。Android 的回看选图、端上草稿和断网拍摄由手机联调验证。

</details>

## 后端扩展边界实测（2026-12-08）

在临时 SQLite 库上，40 项 Django 测试和 41 项独立 AI 服务测试通过。新进程屏蔽 Pillow 和推理实现后，探活和公开主题列表仍可读取，受保护接口仍要求登录。图片库不可用时，新投稿返回 503，旧图片仍可读取。

用真实本机 HTTP 服务复查手机登录与登出、职员登录与主题发布、游客可见性和团队云缺密钥等行为，结果与重构前一致。另在 WSGI 层用固定模型验证了部署前缀：同一构图输入在根路径和 `/camera` 下均返回 200，各记录一次模型调用，审计路由均为 `/v1/composition`。本轮线上模型和正式 HTTPS 未实测。

## 账号与连接实测（2026-12-07）

本轮账号改动在隔离数据目录验证。37 项 Django 测试和 41 项 AI 服务测试通过。临时旧库升级至 0003 后，原账号运营职员获得重置权限，原有密码和手机凭证仍有效。另用真实 Waitress、网页 Cookie 与 CSRF 表单重置一个有两次手机登录的账号。两枚旧令牌和旧密码均返回 401，新密码登录返回 200，新增一条重置审计。

API 33 模拟器通过 ADB 将设备 8787 映射到测试后台 18887。游客点「云端模式」可以取消回到相机，也可登录并回到云端取景。尚未点选主体时，后台未收到构图或滤镜 POST。职员随后在浏览器重置该账号密码，手机打开个人记录会提示登录已过期。旧密码显示错误，新密码恢复个人记录访问。本机截图在 `artifacts/account-login/`。

在最终包上以游客身份拍照，设备相册新增一张。打开这张成片并选「投稿到主题」，登录后确认页显示原照片、联调主题和「提交审核」按钮。使用停用团队云的账号时，手机显示「团队云已停用，可继续使用本机拍照」，仍可打开「我的」。

最终 Debug APK 在 Windows SDK 37 和 JDK 25 上构建，338 项 JVM 单测通过，Lint 为 0 错误、117 项警告。更新安装后，设备测试走过团队游客、启用云账号、停用云账号、独立 AI 开发服务四种访问情形，草稿、外观、导航和分享图四项设备测试通过。另在隔离设备配置中模拟无预置地址，经「配置云端 → 团队后台（相机账号）」保存团队地址、登录并回到相机。APK SHA-256 为 `a1221de892cf85fde6b3adaabc33edbcc0288204c672db4bcd15c96fae25995e`。

以下表格记录此前在同一分支完成的账号与广场联调。

| 环境 | 可复核的结果 |
| --- | --- |
| Windows 后台 | 从空虚拟环境安装依赖，`pip check`、迁移一致性检查通过。34 项 Django 测试、41 项 AI 服务测试通过。用含成员作品的临时旧库升级到 0002，原账号仍可登录，图片字节一致，游客无法读旧图。未迁移的服务启动时提示执行 `manage.py migrate`。 |
| 本机 HTTP 与 Edge | Waitress 在 18787 提供服务。匿名取公开列表、详情及两种 JPEG 返回 200，取成员作品为 404，投稿和个人记录为 401。成员登录成功、登出为 204，旧令牌访问为 401。无供应商密钥时团队 AI 返回 503。职员登录后回到起初打开的主题管理页，普通账号被网页拒绝。 |
| Android 构建 | 本机 Docker 构建引擎不可用，使用 Windows SDK 37、JDK 25 和仓库 Gradle 9.6 wrapper。Debug APK、仪器测试 APK 构建成功。338 项 JVM 单测通过，Lint 为 0 错误、113 项警告。修复打包任务的配置缓存后，连续两次执行 `:app:assembleDebug` 均成功，第二次复用了缓存。 |
| Android Studio 模拟器 | API 33 的设备回环 8787 转发到电脑 18787。App 中游客打开主题和大图，按快门后 MediaStore 的照片数从 47 增至 48。用新照片投稿，输错密码后重试，成功回到带原照片和原主题的确认页。服务器令该会话过期后，「我的」提示重新登录。登录后可见成员作品，登出后广场仅显示公开作品。 |
| 最终安装包 | 草稿、外观、导航、分享图 4 项设备测试通过。两阶段联网测试验证了投稿、审核前隐藏、审批后游客读图及撤回后旧图返回 404。撤除 ADB 转发后，广场显示重试，返回相机仍能以游客身份拍摄并保存，相册照片数从 48 增至 49。 |

本轮使用模拟器虚拟相机和隔离 SQLite 数据库。物理手机 USB、脱离 USB 的公网 HTTPS 和真实供应商推理留待部署环境验证。登录、错误提示及投稿回流截图在本机工作树的 `artifacts/account-connectivity/`。

<details>
<summary>首版实测记录（历史）</summary>

2026-12-07 在 Windows 的目标工作树验证了以下结果。

| 检查 | 观察结果 |
| --- | --- |
| Django 与已有 Python 服务 | 32 项后台测试、41 项原服务测试全部通过；迁移与模型一致，依赖检查通过。 |
| 真实 HTTP 和网页 | Edge 桌面 1440 × 900 操作职员登录、开通 A/B、发布主题、浏览六页、查看待审图、通过、精选和停启云权限。390 × 844 窄屏可打开详情；最后一轮浏览器控制台无警告或错误。 |
| 一张本地 JPEG | A 首次提交 201、同号重试 200。B 在审核前读两种图片均为 404，通过后均为 200。A 撤回后，B 的列表和主题封面清除，两条旧图地址均为 404。 |
| 云权限和计数 | 停用后同一令牌推理 403，仍能读图。恢复权限后，本机缺密钥返回 503。固定模型专项中，两次相同构图 HTTP 尝试合计调用模型两次，第二次命中缓存且实际调用为零。 |
| 重启与并发 | 独立数据库连接并发审核只成功一次；撤回与审核竞争以撤回结束。真实 Waitress 进程中断并换 PID 后，已发布图、会话和审计保留，中断流水显示未知、旧 AI 方案返回 409。 |

真实供应商推理、Android 真机从回看投稿、换号清理草稿、旋转后保持所选照片和断网拍摄仍待联合验收。公网 HTTPS 网关的证书、上传超时及错误转发需在部署环境验证。

</details>
