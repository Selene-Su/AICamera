package com.example.ai_camera.gallery

import com.example.ai_camera.ui.Appearance
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.view.doOnLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

class GalleryActivity : ComponentActivity() {
    private val api by lazy { GalleryApi(applicationContext) }
    private val post by lazy { androidx.lifecycle.ViewModelProvider(this)[GalleryPost::class.java] }
    private val accountRequest by lazy { androidx.lifecycle.ViewModelProvider(this)[GalleryAccountRequest::class.java] }
    private val draft by lazy { GalleryDraft(applicationContext) }
    private val ui by lazy { GalleryWidgets(this) }
    private val requests = Executors.newSingleThreadExecutor()
    private val photos = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())
    private lateinit var root: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var body: LinearLayout
    private var front = false
    @Volatile private var epoch = 0
    private var busy = false
    private var galleryHadSession = false
    private var tab = "gallery"
    private var owner: String? = null
    private var publicDetail: String? = null
    private var privateDetail: String? = null
    private var themeId: String? = null
    private var showMine = false
    private var showSettings = false
    private var featured = false
    private var incoming: Uri? = null
    private var themePages = 1
    private var myPages = 1
    private var positions = Bundle()
    private var currentPositionKey: String? = null
    private var message = ""
    private var loginName = ""
    private var loginFailure: String? = null
    private var addressDialog: AlertDialog? = null
    private val expire = Runnable {
        if (front) {
            if (api.user == null) message = if (tab == "gallery") "登录已过期，现在只显示公开作品。"
                else "登录已过期，请重新登录后继续。"
            reload()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Appearance.applyTheme(this)
        super.onCreate(savedInstanceState)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        root = ui.column().apply { setBackgroundColor(Appearance.navigationColor(this@GalleryActivity)) }
        setContentView(root)
        WindowInsetsControllerCompat(window, root).apply {
            isAppearanceLightStatusBars = !ui.dark
            isAppearanceLightNavigationBars = !ui.dark
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            v.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
        val state = savedInstanceState ?: lastVisit
        owner = state?.getString("owner")
        themeId = state?.getString("theme")
        publicDetail = state?.getString("publicDetail")
        privateDetail = state?.getString("privateDetail")
        featured = state?.getBoolean("featured") ?: false
        showMine = state?.getBoolean("showMine") ?: false
        showSettings = state?.getBoolean("showSettings") ?: false
        themePages = state?.getInt("themePages", 1) ?: 1
        myPages = state?.getInt("myPages", 1) ?: 1
        positions = state?.getBundle("positions") ?: Bundle()
        tab = savedInstanceState?.getString("tab") ?: intent.getStringExtra("tab") ?: "gallery"
        incoming = if (savedInstanceState != null) savedInstanceState.getString("incoming")?.let(Uri::parse)
            else if (tab == "submit") intent.data else null
        loginName = savedInstanceState?.getString("loginName").orEmpty()
        loginFailure = savedInstanceState?.getString("loginFailure")
        savedInstanceState?.getString("editingAddress")?.let { connectionSettings(it) }
        post.completion.observe(this) { if (it != null) finishPost() }
        accountRequest.completion.observe(this) { if (it != null) finishAccountRequest() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = back()
        })
    }

    override fun onStart() {
        super.onStart()
        if (ui.dark != Appearance.isDark(this)) { recreate(); return }
        front = true
        busy = false
        reload()
    }

    override fun onStop() {
        rememberPosition()
        if (owner != null && tab != TEAM_CLOUD_LOGIN) lastVisit = snapshot()
        front = false
        epoch++
        main.removeCallbacks(expire)
        root.removeAllViews()
        super.onStop()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        rememberPosition()
        out.putAll(snapshot())
        out.putString("incoming", incoming?.toString())
        out.putString("loginName", loginName)
        out.putString("loginFailure", loginFailure)
        val addressInput = addressDialog?.findViewById<EditText>(android.R.id.edit)
        out.putString("editingAddress", addressInput?.text?.toString())
    }

    private fun rememberPosition() {
        currentPositionKey?.let { positions.putInt(it, scroll.scrollY) }
        currentPositionKey = null
    }

    private fun restorePosition(key: String) {
        currentPositionKey = key
        val y = positions.getInt(key)
        val target = scroll
        target.post { target.scrollTo(0, y) }
    }

    private fun snapshot() = Bundle().apply {
        putString("owner", owner)
        putString("tab", tab)
        putString("theme", themeId)
        putString("publicDetail", publicDetail)
        putString("privateDetail", privateDetail)
        putBoolean("featured", featured)
        putBoolean("showMine", showMine)
        putBoolean("showSettings", showSettings)
        putInt("themePages", themePages)
        putInt("myPages", myPages)
        putBundle("positions", Bundle(positions))
    }

    private fun resetVisit() {
        lastVisit = null
        themeId = null
        publicDetail = null
        privateDetail = null
        showMine = false
        showSettings = false
        featured = false
        themePages = 1
        myPages = 1
        currentPositionKey = null
        positions = Bundle()
    }

    private fun frame() {
        epoch++
        root.removeAllViews()
        body = ui.column().apply {
            setPadding(ui.dp(18), ui.dp(6), ui.dp(18), ui.dp(22))
            isFocusableInTouchMode = true
        }
        scroll = ScrollView(this).apply { isFillViewport = true; setBackgroundColor(ui.background); addView(body) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        if (tab != TEAM_CLOUD_LOGIN) {
            root.addView(GalleryNavigation(this, if (tab == "submit") "camera" else tab, ::chooseTab))
        }
    }

    private fun reload() {
        rememberPosition()
        main.removeCallbacks(expire)
        busy = post.running || accountRequest.pending != null
        frame()
        if (post.running) { notice("正在提交…"); return }
        when (accountRequest.pending) {
            GalleryAccountRequest.Action.LOGIN -> { notice("正在登录…"); return }
            GalleryAccountRequest.Action.LOGOUT -> { notice("正在退出…"); return }
            null -> Unit
        }
        if (tab == "me" && showSettings) { settings(); return }
        val user = api.user
        if (user != null) {
            val account = api.baseUrl + "\n" + user.id
            if (owner != null && owner != account) {
                resetVisit()
                // A freshly selected camera image may start a new draft under the new account.
                if (tab == "submit" && incoming == null) tab = "me"
                frame()
            }
            if (draft.owner != null && draft.owner != account) draft.clear()
            owner = account
            if (tab == TEAM_CLOUD_LOGIN) {
                setResult(Activity.RESULT_OK)
                finish()
                return
            }
            api.expiresAtMillis?.let {
                main.postDelayed(expire, (it - System.currentTimeMillis() + 1).coerceAtLeast(1))
            }
        }
        if (tab == "gallery") {
            if (message.isNotBlank()) notice(message)
            val client = api.forGallery()
            galleryHadSession = user != null
            when {
                publicDetail != null -> detail(client, publicDetail!!, false)
                themeId != null -> theme(client, themeId!!)
                else -> themes(client)
            }
            return
        }
        if (user == null) {
            if (owner != null && message.isBlank()) message = "登录已过期，请重新登录后继续。"
            login()
            return
        }
        if (tab == "submit") {
            incoming?.let { draft.select(checkNotNull(owner), it) }
            incoming = null
            if (draft.uri == null) {
                tab = "me"
                frame()
            }
        }
        val client = api.forCurrentUser()
        if (message.isNotBlank()) notice(message)
        if (tab == "submit") confirm(client)
        else if (privateDetail != null) detail(client, privateDetail!!, true)
        else mine(client, user)
    }

    private fun chooseTab(next: String) {
        if (busy || next == tab) return
        if (next == "camera") { camera(); return }
        tab = next
        message = ""
        loginFailure = null
        reload()
    }

    private fun camera() {
        setResult(Activity.RESULT_OK, Intent().putExtra("tab", "camera"))
        finish()
    }

    private fun back() {
        if (busy) return
        if (tab == TEAM_CLOUD_LOGIN) { finish(); return }
        message = ""
        if (tab == "me" && showSettings) { showSettings = false; reload(); return }
        if (tab != "gallery" && api.user == null) {
            if (tab == "submit") finish() else camera()
            return
        }
        when {
            tab == "submit" -> {
                dialog("放弃这次投稿？", "本机相册会保留成片。", "放弃投稿") {
                    draft.clear()
                    if (intent.getStringExtra("tab") == "submit") finish()
                    else { tab = "me"; reload() }
                }
                return
            }
            tab == "me" && privateDetail != null -> privateDetail = null
            tab == "me" && showMine -> showMine = false
            tab == "gallery" && publicDetail != null -> publicDetail = null
            tab == "gallery" && themeId != null -> { themeId = null; featured = false; themePages = 1 }
            else -> { camera(); return }
        }
        reload()
    }

    private fun dialog(title: String, copy: String, confirm: String, action: () -> Unit) {
        AlertDialog.Builder(this)
            .setTitle(title).setMessage(copy).setNegativeButton("取消", null)
            .setPositiveButton(confirm) { _, _ -> action() }.show()
    }

    private fun notice(value: String) = ui.text(value, 14, color = ui.muted).also {
        it.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        ui.add(body, it)
    }

    private fun toolbar(label: String? = null) {
        val row = ui.row()
        if (label != null) {
            row.addView(ui.button("‹  " + label) { back() })
        }
        ui.flex(row, Space(this))
        row.addView(ui.button("刷新") { if (!busy) { message = ""; reload() } })
        ui.add(body, row, top = 0)
    }

    private fun <T> request(work: () -> T, error: (Exception) -> Unit = ::failure, ok: (T) -> Unit) {
        val token = epoch
        requests.execute {
            val result = runCatching { work() }
            main.post {
                if (front && epoch == token && !isFinishing) {
                    result.fold(ok) { t -> if (t is Exception) error(t) else throw t }
                }
            }
        }
    }

    private fun failure(err: Exception) {
        busy = false
        if (err is GalleryException && err.status == 401 && (tab != "gallery" || galleryHadSession)) {
            message = if (tab == "gallery") "登录已过期，现在只显示公开作品。" else "登录已过期，请重新登录后继续。"
            reload()
            return
        }
        notice(if (tab == "gallery" && err is GalleryException && err.status == 401)
            "此地址的后台要求登录才能浏览广场，请检查团队地址或后台版本。" else connectionError(err))
        ui.add(body, ui.button("重试") { message = ""; reload() })
    }

    private fun connectionError(err: Exception): String = when (err) {
        is java.net.ConnectException -> "连不上团队服务，请检查服务地址和后台是否已启动。"
        is java.net.SocketTimeoutException -> "团队服务响应超时，请稍后重试。"
        is java.net.UnknownHostException -> "找不到团队服务，请检查地址和网络。"
        is javax.net.ssl.SSLException -> "HTTPS 证书验证失败，请检查团队服务地址和证书。"
        else -> err.localizedMessage ?: "连接失败，请重试。"
    }

    private fun login() {
        if (tab == TEAM_CLOUD_LOGIN) {
            val header = ui.row().apply { addView(ui.button("返回相机") { back() }) }
            ui.add(body, header, top = 0)
        }
        ui.heading(body, "登录相机账号", when (tab) {
            TEAM_CLOUD_LOGIN -> "登录后返回相机，点选当前主体开始团队云分析。"
            "submit" -> "登录后继续为刚选的照片填写投稿信息。"
            else -> "登录后查看自己的投稿和审核结果。"
        })
        if (message.isNotBlank()) notice(message)
        ui.add(body, ui.text("账号", 13, color = ui.muted))
        val name = ui.field("账号", loginName).apply { imeOptions = EditorInfo.IME_ACTION_NEXT }
        ui.add(body, name, top = 4)
        ui.add(body, ui.text("密码", 13, color = ui.muted))
        val pass = ui.field("密码").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            imeOptions = EditorInfo.IME_ACTION_DONE
            isSaveEnabled = false
        }
        ui.add(body, pass, top = 4)
        loginFailure?.let {
            val color = if (ui.dark) 0xffffb4ab.toInt() else 0xffa62118.toInt()
            val feedback = ui.text(it, 14, color = color)
            feedback.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            ui.add(body, feedback, top = 4)
        }
        name.onEdit { loginName = it }
        val submit = ui.button("登录", true) {
            if (busy) return@button
            val endpointAtClick = api.baseUrl
            if (endpointAtClick.isBlank()) { connectionSettings(); return@button }
            val username = name.text.toString().trim()
            val password = pass.text.toString()
            if (username.isEmpty()) { name.error = "请填写账号"; name.requestFocus(); return@button }
            if (password.isEmpty()) { pass.error = "请填写密码"; pass.requestFocus(); return@button }
            pass.setText("")
            loginFailure = null
            val client = api
            accountRequest.start(GalleryAccountRequest.Action.LOGIN) { client.login(username, password, endpointAtClick) }
            reload()
        }
        ui.add(body, submit)
        pass.setOnEditorActionListener { _, action, _ -> action == EditorInfo.IME_ACTION_DONE && submit.performClick() }
        notice("需要领取账号或重置密码，请联系项目管理员。")
        if (api.baseUrl.isBlank()) notice("首次连接请填写团队提供的服务地址。")
        ui.add(body, ui.button("连接设置") { connectionSettings() })
        if (tab == "me") settingsEntry()
    }

    private fun saveAddress(input: EditText): Boolean = try {
        val value = input.text.toString().trim()
        require(value.isNotEmpty()) { "请填写团队服务根地址。" }
        if (value != api.baseUrl) api.setBaseUrl(value)
        true
    } catch (e: IllegalArgumentException) {
        input.error = e.message ?: "请检查团队服务地址。"
        input.requestFocus()
        false
    }

    private fun finishAccountRequest() {
        val done = accountRequest.consume() ?: return
        val err = done.error
        if (done.action == GalleryAccountRequest.Action.LOGOUT) {
            tab = "me"
            message = if (err == null || err is GalleryException && err.status == 401) "已退出登录。"
                else "已退出本机，远端会话撤销尚未确认。"
        } else if (err == null) {
            loginName = ""
            loginFailure = null
            message = ""
        } else {
            message = ""
            loginFailure = if (err is GalleryException && err.status == 401 && err.code != "AUTH_REQUIRED")
                "相机账号或密码有误，请重新输入。" else connectionError(err)
        }
        if (front) reload()
    }

    private fun EditText.onEdit(change: (String) -> Unit) {
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = change(s.toString())
            override fun afterTextChanged(s: Editable?) = Unit
        })
    }

    private fun themes(client: GalleryApi) {
        toolbar()
        ui.heading(body, "主题广场", "选一个主题，看看大家如何观察这个世界。")
        if (api.user == null) ui.add(body, ui.button("设置广场地址") { connectionSettings() })
        load({ client.themes() }) { themes ->
            if (themes.isEmpty()) notice("还没有已发布的主题。")
            for (item in themes) {
                val card = ui.card()
                cover(card, client, item, 142)
                val copy = ui.column().apply { setPadding(ui.dp(14), 0, ui.dp(14), ui.dp(14)) }
                val head = ui.row()
                ui.flex(head, ui.text(item.name, 18, true))
                head.addView(pill(if (item.status == "open") "征集中" else "已截止", item.status == "open"))
                ui.add(copy, head)
                if (item.description.isNotBlank()) ui.add(copy, ui.text(item.description, 13, color = ui.muted), top = 5)
                card.addView(copy)
                clickable(card) {
                    themeId = item.id
                    featured = false
                    themePages = 1
                    reload()
                }
                ui.add(body, card, top = 14)
            }
            restorePosition("themes")
        }
    }

    private fun connectionSettings(initialAddress: String = api.baseUrl) {
        val field = ui.field("团队服务地址", initialAddress).apply {
            id = android.R.id.edit
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSelectAllOnFocus(true)
        }
        val form = ui.column().apply {
            setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0)
            ui.add(this, ui.text("团队服务地址", 14))
            ui.add(this, field)
        }
        val dialog = AlertDialog.Builder(this).setTitle("连接设置").setView(form)
            .setNegativeButton("取消", null).setPositiveButton("保存", null).create()
        addressDialog = dialog
        dialog.setOnDismissListener { addressDialog = null }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (saveAddress(field)) {
                    loginFailure = null
                    message = ""
                    dialog.dismiss()
                    reload()
                }
            }
        }
        dialog.show()
    }

    private fun pill(title: String, active: Boolean = false) =
        ui.text(title, 12, color = if (active) ui.background else ui.muted).apply {
            setPadding(ui.dp(10), ui.dp(5), ui.dp(10), ui.dp(5))
            background = ui.box(if (active) ui.ink else ui.inset, 15)
        }

    private fun cover(parent: LinearLayout, client: GalleryApi, theme: GalleryTheme, height: Int) {
        val frame = FrameLayout(this).apply { setBackgroundColor(ui.inset) }
        frame.addView(ui.text(theme.name, 20, true, ui.muted).apply { gravity = Gravity.CENTER })
        val image = ui.picture(theme.name + "封面", true).apply { background = null }
        frame.addView(image, FrameLayout.LayoutParams(-1, -1))
        ui.add(parent, frame, height, 0)
        theme.coverThumbnailUrl?.let { fetchImage(client, it, image) }
    }

    private fun clickable(view: View, action: () -> Unit) {
        view.isFocusable = true
        view.setOnClickListener { if (!busy) action() }
    }

    private fun <T> load(work: () -> T, error: (Exception) -> Unit = ::failure, ok: (T) -> Unit) {
        val waiting = notice("正在加载…")
        request(work, { e -> body.removeView(waiting); error(e) }) {
            body.removeView(waiting)
            ok(it)
        }
    }

    private fun fetchImage(client: GalleryApi, url: String, target: ImageView,
                           failed: ((Exception) -> Unit)? = null) {
        val token = epoch
        photos.execute {
            if (epoch != token) return@execute
            val result = runCatching {
                val bytes = client.image(url)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: throw IOException("图片无法解码")
            }
            main.post {
                if (front && epoch == token && !isFinishing) result.fold(target::setImageBitmap) {
                    val e = it as? Exception ?: throw it
                    if (e is GalleryException && e.status == 401) failure(e) else failed?.invoke(e)
                }
            }
        }
    }

    private data class Works(val items: List<GalleryWork>, val cursor: String?)
    private fun pages(count: Int, fetch: (String?) -> GalleryPage): Works {
        val items = linkedMapOf<String, GalleryWork>()
        val seenCursors = mutableSetOf<String>()
        var cursor: String? = null
        repeat(count) {
            val page = fetch(cursor)
            page.items.forEach { items[it.id] = it }
            cursor = page.nextCursor
            val next = cursor
            if (next == null || !seenCursors.add(next)) return Works(items.values.toList(), null)
        }
        return Works(items.values.toList(), cursor)
    }

    private fun theme(client: GalleryApi, id: String) {
        toolbar("主题广场")
        val onlyFeatured = featured
        val pageCount = themePages
        load({
            val theme = client.themes().find { it.id == id }
            theme to if (theme == null) null else pages(pageCount) { client.works(id, onlyFeatured, it) }
        }) { (theme, page) ->
            if (theme == null || page == null) {
                themeId = null
                message = "该主题已无法浏览。"
                reload()
                return@load
            }
            cover(body, client, theme, 142)
            ui.heading(body, theme.name, theme.description)
            ui.add(body, pill(if (theme.status == "open") "征集中" else "已截止"))
            val filters = ui.row()
            listOf("全部", "精选").forEachIndexed { index, title ->
                val choice = index == 1
                val button = ui.button(title, choice == featured) {
                    if (featured != choice) { featured = choice; themePages = 1; reload() }
                }.apply { isSelected = choice == featured }
                ui.flex(filters, button, if (choice) 6 else 0)
            }
            ui.add(body, filters)
            if (page.items.isEmpty()) {
                notice(if (featured) "这个主题还没有精选作品。" else "这个主题还没有已发布的作品。")
                ui.add(body, if (theme.status == "open") ui.button("去拍照", true, ::camera)
                    else ui.button("返回主题列表") { back() })
            }
            val grid = ui.column()
            ui.add(body, grid)
            workGrid(grid, page.items, client)
            page.cursor?.let { next ->
                more(next, { client.works(id, onlyFeatured, it) }) {
                    workGrid(grid, it, client)
                    themePages++
                }
            }
            restorePosition("works/" + id + "/" + onlyFeatured)
        }
    }

    private fun workGrid(grid: LinearLayout, items: List<GalleryWork>, client: GalleryApi) {
        items.chunked(2).forEach { pair ->
            val row = ui.row()
            pair.forEachIndexed { index, work ->
                val card = ui.card()
                val image = ui.picture(work.title, true)
                ui.add(card, image, 126, 0)
                work.thumbnailUrl?.let { fetchImage(client, it, image) }
                ui.add(card, ui.text(work.title, 15, true).apply {
                    setPadding(ui.dp(10), 0, ui.dp(10), ui.dp(10))
                })
                if (work.featured) ui.add(card, pill("精选"), top = 0)
                clickable(card) { publicDetail = work.id; reload() }
                ui.flex(row, card, if (index > 0) 10 else 0)
            }
            if (pair.size == 1) ui.flex(row, Space(this), 10)
            ui.add(grid, row, top = 10)
        }
    }

    private fun more(cursor: String, fetch: (String) -> GalleryPage, append: (List<GalleryWork>) -> Unit) {
        var next: String? = cursor
        lateinit var button: Button
        button = ui.button("加载更多") {
            val key = next ?: return@button
            button.isEnabled = false
            button.text = "正在加载…"
            request({ fetch(key) }, { err ->
                button.isEnabled = true
                button.text = "重试加载更多"
                if (err is GalleryException && err.status == 401) failure(err)
                else notice(err.localizedMessage ?: "加载失败")
            }) { page ->
                append(page.items)
                next = page.nextCursor?.takeIf { it != key }
                button.isEnabled = true
                button.text = "加载更多"
                if (next == null) button.visibility = View.GONE
            }
        }
        ui.add(body, button)
    }

    private fun mine(client: GalleryApi, user: GalleryUser) {
        toolbar(if (showMine) "我的" else null)
        ui.heading(body, if (showMine) "我的投稿" else "我的")
        if (!showMine) {
            val account = ui.card().apply { setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(14)) }
            ui.add(account, ui.text(user.username, 20, true), top = 0)
            ui.add(account, ui.text("团队账号 · AI Camera", 13, color = ui.muted), top = 4)
            ui.add(body, account)
            if (draft.owner == owner && draft.uri != null) ui.add(body, ui.button("继续编辑投稿") {
                tab = "submit"
                reload()
            })
            val heading = ui.row()
            ui.flex(heading, ui.text("我的投稿", 19, true))
            heading.addView(ui.button("查看全部") { showMine = true; reload() })
            ui.add(body, heading)
        }
        val rows = ui.column()
        ui.add(body, rows, top = 0)
        val count = if (showMine) myPages else 1
        load({ client.themes().associateBy { it.id } to pages(count, client::myWorks) }) { (themes, page) ->
            val first = if (showMine) page.items else page.items.take(3)
            if (first.isEmpty()) ui.add(rows, ui.text("还没有投稿。拍照后可从成片回看选择版本投稿。", 14, color = ui.muted))
            fun append(items: List<GalleryWork>) {
                for (work in items) {
                    val row = ui.row().apply {
                        background = ui.box(ui.surface, 14, true)
                        setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(10))
                    }
                    val thumbnail = ui.picture(work.title, true)
                    row.addView(thumbnail, LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)))
                    work.thumbnailUrl?.let { fetchImage(client, it, thumbnail) }
                    val copy = ui.column()
                    copy.addView(ui.text(work.title, 15, true))
                    val info = listOfNotNull(themes[work.themeId]?.name, work.createdAt?.take(10))
                    copy.addView(ui.text(info.joinToString(" · "), 12, color = ui.muted))
                    ui.flex(row, copy, gap = 8)
                    row.addView(pill(status(work.status)))
                    clickable(row) { privateDetail = work.id; reload() }
                    ui.add(rows, row, top = 6)
                }
            }
            append(first)
            if (showMine) page.cursor?.let { next -> more(next, { client.myWorks(it) }) { append(it); myPages++ } }
            restorePosition(if (showMine) "myWorks" else "me")
        }
        if (!showMine) settingsEntry()
        if (!showMine) ui.add(body, ui.button("退出登录") {
            dialog("退出团队账号？", "这台设备上的投稿草稿会清除，已保存的照片保留在相册。", "退出登录") {
                draft.clear()
                incoming = null
                owner = null
                resetVisit()
                accountRequest.start(GalleryAccountRequest.Action.LOGOUT) { client.logout() }
                reload()
            }
        })
    }

    private fun settingsEntry() {
        ui.add(body, ui.button("外观设置") {
            if (!busy) { showSettings = true; reload() }
        })
    }

    private fun settings() {
        val header = ui.row()
        header.addView(ui.button("‹  我的") { back() })
        ui.add(body, header, top = 0)
        ui.heading(body, "外观设置")
        val section = ui.card().apply { setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(14)) }
        ui.add(section, ui.text("主题外观", 17, true), top = 0)
        val options = ui.row()
        val current = Appearance.mode(this)
        Appearance.Mode.entries.forEachIndexed { index, choice ->
            val select = ui.button(choice.label, primary = choice == current) {
                if (current != choice) {
                    Appearance.setMode(this, choice)
                    if (ui.dark != Appearance.isDark(this)) recreate() else reload()
                }
            }
            select.isSelected = choice == current
            ui.flex(options, select, gap = if (index == 0) 0 else 4)
        }
        ui.add(section, options)
        ui.add(body, section)
    }

    private fun status(value: String?) = when (value) {
        "pending" -> "待审核"
        "published" -> "已发布"
        "rejected" -> "未通过"
        "removed" -> "已下架"
        "withdrawn" -> "已撤回"
        else -> "状态待更新"
    }

    private fun fullImage(image: ImageView, preferredHeight: Int) {
        val viewport = scroll
        ui.add(body, image, preferredHeight)
        image.doOnLayout { view ->
            val available = viewport.height - view.top - ui.dp(6)
            if (available in ui.dp(80) until view.height) {
                view.post { view.layoutParams = view.layoutParams.apply { height = available } }
            }
        }
    }

    private fun detail(client: GalleryApi, id: String, mine: Boolean) {
        toolbar(if (mine) "我的投稿" else "返回主题")
        val missing: (Exception) -> Unit = { e ->
            if (e is GalleryException && e.status == 404) inaccessible(mine) else failure(e)
        }
        load({
            val work = client.detail(id)
            work to client.themes().find { it.id == work.themeId }?.name
        }, missing) { (work, themeName) ->
            if (!mine && work.status != null && work.status != "published") {
                inaccessible(false)
                return@load
            }
            ui.heading(body, work.title, themeName?.let { "所属主题 · " + it })
            if (mine) ui.add(body, pill(status(work.status)))
            if (work.featured) ui.add(body, pill("精选"))
            work.displayUrl?.let { url ->
                val image = ui.picture(work.title, false)
                fullImage(image, 330)
                fetchImage(client, url, image, missing)
            }
            if (mine) {
                if (!work.reason.isNullOrBlank()) notice("处理原因　" + work.reason)
                work.createdAt?.let { notice("投稿日期　" + it.take(10)) }
                if (work.status in setOf("pending", "published", "rejected", "removed")) {
                    ui.add(body, ui.button("撤回投稿") {
                        dialog("撤回这件作品？", "撤回后，其他同学将无法查看这件作品。本机相册保留成片。", "确认撤回") {
                            busy = true
                            request({ client.withdraw(id) }, { busy = false; missing(it) }) {
                                busy = false
                                privateDetail = null
                                message = "投稿已撤回。"
                                reload()
                            }
                        }
                    })
                }
            }
        }
    }

    private fun inaccessible(mine: Boolean) {
        if (mine) privateDetail = null else publicDetail = null
        message = "这件作品已无法查看。"
        reload()
    }

    private class UnavailableSource : IOException("成片已无法读取，请重新选择。")

    private fun confirm(client: GalleryApi) {
        toolbar("成片回看")
        ui.heading(body, "确认投稿")
        val account = owner ?: return
        val source = draft.uri ?: return
        val file = draft.file
        load({
            ensureReadable(source)
            if (!file.isFile) {
                val prepared = File.createTempFile("share-", ".jpg", file.parentFile)
                try {
                    GalleryShareImage.prepare(applicationContext, source, prepared)
                    draft.publish(account, source, file, prepared)
                } finally { prepared.delete() }
            }
            val bitmap = BitmapFactory.decodeFile(file.path) ?: throw IOException("分享图无法读取。")
            bitmap to client.themes()
        }, { err ->
            if (err is UnavailableSource || err is java.io.FileNotFoundException) sourceUnavailable()
            else failure(err)
        }) { (photo, themes) -> compose(client, photo, themes, file, source) }
    }

    private fun ensureReadable(source: Uri) {
        try {
            contentResolver.openInputStream(source)?.use { if (it.read() < 0) throw UnavailableSource() }
                ?: throw UnavailableSource()
        } catch (e: IOException) {
            throw UnavailableSource()
        } catch (e: SecurityException) {
            throw UnavailableSource()
        }
    }

    private fun sourceUnavailable() {
        draft.clear()
        incoming = null
        Toast.makeText(this, "成片已无法读取，请重新选择。", Toast.LENGTH_LONG).show()
        setResult(Activity.RESULT_CANCELED, Intent().putExtra("source_unavailable", true))
        finish()
    }

    private fun compose(client: GalleryApi, photo: Bitmap, themes: List<GalleryTheme>, file: File, source: Uri) {
        val preview = ui.picture("将要上传的成片", false).apply { setImageBitmap(photo) }
        fullImage(preview, 270)
        val open = themes.filter { it.status == "open" }
        val previous = themes.find { it.id == draft.theme }
        if (draft.theme.isEmpty() && open.size == 1) draft.edit(theme = open.first().id)
        ui.add(body, ui.text("投稿主题", 13, color = ui.muted))
        val selected = open.find { it.id == draft.theme }
        lateinit var picker: Button
        picker = ui.button(selected?.name ?: if (draft.attempted) previous?.name ?: "原投稿主题" else "选择征集中的主题") {
            if (busy) return@button
            AlertDialog.Builder(this)
                .setTitle("选择投稿主题")
                .setItems(open.map { it.name }.toTypedArray()) { _, position ->
                    draft.edit(theme = open[position].id)
                    picker.text = open[position].name
                }.show()
        }
        picker.isEnabled = open.isNotEmpty()
        ui.add(body, picker, top = 4)
        if (open.isEmpty()) notice("当前没有征集中的主题，可稍后刷新。")
        ui.add(body, ui.text("作品标题", 13, color = ui.muted))
        val title = ui.field("给这张照片起个标题", draft.title)
        title.onEdit { if (!busy) draft.edit(title = it) }
        ui.add(body, title, top = 4)
        val publicAudience = draft.publicAudience
        notice(if (publicAudience) "审核通过后，游客也可以在广场查看这张照片。原始照片保留在本机相册。"
            else "这份旧草稿沿用原可见范围，审核通过后仅团队登录用户可见。")
        lateinit var submit: Button
        submit = ui.button(if (draft.attempted) "重试提交审核" else "提交审核", true) {
            if (busy) return@button
            val text = title.text.toString().trim()
            val count = text.codePointCount(0, text.length)
            if (count !in 1..60) { title.error = "请填写 1–60 字的作品标题"; return@button }
            val theme = draft.theme
            if (open.none { it.id == theme } && !draft.attempted) { notice("请选择征集中的主题。"); return@button }
            val id = draft.revision
            draft.markAttempted()
            busy = true
            title.isEnabled = false
            picker.isEnabled = false
            submit.isEnabled = false
            submit.text = "正在提交…"
            post.start(checkNotNull(owner), id) {
                ensureReadable(source)
                client.submit(theme, text, file, id, publicAudience)
            }
        }
        ui.add(body, submit)
    }

    private fun finishPost() {
        val done = post.consume() ?: return
        busy = false
        if (draft.owner != done.owner || draft.uri == null || draft.revision != done.revision) {
            reload()
            return
        }
        done.result.fold({ receipt ->
            draft.clear()
            tab = "me"
            showMine = true
            showSettings = false
            myPages = 1
            privateDetail = null
            positions.remove("myWorks")
            message = "已收到投稿 · " + status(receipt.status)
            reload()
        }) { err ->
            when {
                err is UnavailableSource -> sourceUnavailable()
                err is GalleryException && err.status == 401 -> failure(err)
                else -> {
                    if (err is GalleryException && err.code == "THEME_CLOSED") {
                        draft.edit(theme = "")
                        message = "该主题已截止，请重新选择。"
                    } else if (err is GalleryException && err.code == "SUBMISSION_ID_CONFLICT") {
                        draft.renewRevision()
                        message = "提交编号已被使用，请核对图片、主题和标题后再次提交。"
                    } else {
                        message = err.localizedMessage ?: "提交失败，可重新提交。"
                    }
                    reload()
                }
            }
        }
    }

    override fun onDestroy() {
        addressDialog?.dismiss()
        main.removeCallbacks(expire)
        requests.shutdown()
        photos.shutdownNow()
        super.onDestroy()
    }

    companion object {
        private const val TEAM_CLOUD_LOGIN = "team-cloud-login"

        internal fun teamCloudLogin(context: Context) =
            Intent(context, GalleryActivity::class.java).putExtra("tab", TEAM_CLOUD_LOGIN)

        // Reload private content from the service on every visit. Keep only navigation anchors here.
        private var lastVisit: Bundle? = null
    }
}
