# 团队后台与手机联调

从仓库根目录运行。一个 Waitress 进程同时提供手机 API、六页职员工作台、静态资源和团队 AI。账号、主题、审核与两份投稿图存于同一份 SQLite。团队 AI 首次收到已放行的推理请求时才初始化供应商客户端。

## 启动

下面是 Windows PowerShell 的首次启动命令。安装 Python 3.10 或更高版本。本次验证环境为 Python 3.13、Django 5.2、SQLite 和 Waitress 3。

```powershell
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r admin_backend/requirements.txt
.\.venv\Scripts\python.exe manage.py migrate
.\.venv\Scripts\python.exe manage.py createoperator gallery-staff accounts themes review audit
.\.venv\Scripts\python.exe -m admin_backend --port 8787
```

创建职员时按提示输入密码。可只选择需要的角色，比如 `createoperator reviewer review`。项目负责人也可用 `manage.py createsuperuser` 单独创建自己的账号。以后启动只需最后一条命令。用 Ctrl+C 停止前台进程。每份数据库同时只运行一个团队实例。

1. 打开 [职员管理后台](http://127.0.0.1:8787/admin/)，在「用户管理」开通 A、B 两个普通账号，在「主题管理」保存主题草稿、预览后发布。
2. USB 调试手机执行 `adb reverse tcp:8787 tcp:8787`。多设备用 `adb -s <序列号> reverse tcp:8787 tcp:8787`。手机团队服务地址填写 `http://127.0.0.1:8787`。[健康检查](http://127.0.0.1:8787/health)返回 200 表示服务可达。
3. A 登录并选一张本地静态 JPEG 投稿。B 用自己的令牌直接访问缩略图应得到 404。在职员网页打开待审图并通过，B 刷新主题后应能打开缩略图和大图。A 撤回，B 刷新并访问刚刚可用的两条旧链接，两次应均为 404。

### 在电脑验证手机接口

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
curl.exe -sS -H "Authorization: $($auth.Authorization)" -F "theme_id=$($theme.id)" -F "title=Campus" -F "image=@$file;type=image/jpeg" -F "client_submission_id=$submission" "$base/v1/gallery/works"
Invoke-RestMethod "$base/v1/gallery/me/works" -Headers $auth
```

用同一账号、编号、标题、主题和同一文件重复执行 `curl.exe` 行即可重试。首次返回 201；重试返回 200 和这件作品的当前状态，改动内容返回 409。退出本次手机会话用 `Invoke-RestMethod "$base/v1/auth/logout" -Method Post -Headers $auth`。

## 路由

| 方法 | 路径 | 联调约定 |
| --- | --- | --- |
| GET | `/health` | 匿名探活，含模型名称 |
| POST | `/v1/auth/login`、`/v1/auth/logout` | 登录 JSON 使用 `username,password`，得到 7 天 Bearer；登出撤销当前令牌 |
| GET | `/v1/auth/me` | 返回 `user.id, username, cloud_enabled` |
| GET | `/v1/gallery/themes`、`/v1/gallery/works` | 登录后读取；作品支持 `theme_id,featured=true,cursor`，每页 20 件 |
| POST | `/v1/gallery/works` | multipart 包含 `theme_id,title,image,client_submission_id`；静态 JPEG ≤ 2 MiB、≤ 800 万像素 |
| GET | `/v1/gallery/works/{id}`、`/v1/gallery/works/{id}/image?size=thumb` 或 `size=display` | 用团队服务的基址解析返回的相对路径，每次读图都鉴权，缓存指令为 `private, no-store` |
| GET / POST | `/v1/gallery/me/works` / `/v1/gallery/works/{id}/withdraw` | GET 查看自己各状态投稿，POST 撤回自己的作品 |
| POST | `/v1/composition`、`/v1/composition/select`、`/v1/filters` | Bearer 加现有相机 JSON，必须有 `session_id, request_id, revision`；服务端按令牌归属账号 |
| GET / POST | `/admin/` | 职员使用同源 Cookie，写操作需要 CSRF；在「概览」可按北京时间自然日点进请求记录 |

手机错误 JSON 含 `error,reason_code`。令牌过期返回 401 并重新登录；停用团队云返回 403 `CLOUD_DISABLED`，同一令牌仍可使用广场；缺少模型密钥时，携带完整请求标识的推理返回 503 `CLOUD_UNAVAILABLE`。图片列表字段、状态、完整错误码和 AI 载荷分别见[主题广场契约](../docs/theme-gallery.md)、[账号与统计设计](../docs/admin-backend.md)和[相机 AI 协议](../server/README.md)。

## 运行配置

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

### 首版实测记录

2026-12-07 在 Windows 的目标工作树验证了以下结果。

| 检查 | 观察结果 |
| --- | --- |
| Django 与已有 Python 服务 | 32 项后台测试、41 项原服务测试全部通过；迁移与模型一致，依赖检查通过。 |
| 真实 HTTP 和网页 | Edge 桌面 1440 × 900 操作职员登录、开通 A/B、发布主题、浏览六页、查看待审图、通过、精选和停启云权限。390 × 844 窄屏可打开详情；最后一轮浏览器控制台无警告或错误。 |
| 一张本地 JPEG | A 首次提交 201、同号重试 200。B 在审核前读两种图片均为 404，通过后均为 200。A 撤回后，B 的列表和主题封面清除，两条旧图地址均为 404。 |
| 云权限和计数 | 停用后同一令牌推理 403，仍能读图。恢复权限后，本机缺密钥返回 503。固定模型专项中，两次相同构图 HTTP 尝试合计调用模型两次，第二次命中缓存且实际调用为零。 |
| 重启与并发 | 独立数据库连接并发审核只成功一次；撤回与审核竞争以撤回结束。真实 Waitress 进程中断并换 PID 后，已发布图、会话和审计保留，中断流水显示未知、旧 AI 方案返回 409。 |

真实供应商推理、Android 真机从回看投稿、换号清理草稿、旋转后保持所选照片和断网拍摄仍待联合验收。公网 HTTPS 网关的证书、上传超时及错误转发需在部署环境验证。
