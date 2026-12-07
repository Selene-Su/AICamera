package com.example.ai_camera.cloud

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.text.InputType
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import kotlin.concurrent.thread
import kotlin.math.roundToInt

internal object CloudBackendSettings {
    private const val PREFS = "cloud-backend"
    private const val KEY = "base-url"
    private const val JOINT = "joint-composition-and-look"
    private val loopbackHosts = setOf("127.0.0.1", "localhost")

    const val PERSONAL = "内置云服务"

    private fun defaultUrl(context: Context) =
        if (PersonalCloud.available(context)) PERSONAL else TeamAccountStore.address(context)

    fun url(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY, null)
        if (PersonalCloud.available(context) && !prefs.getBoolean("personal-configured", false)) {
            val edit = prefs.edit().putBoolean("personal-configured", true)
            if (saved != null && isLoopback(saved)) {
                edit.remove(KEY).apply()
                return PERSONAL
            }
            edit.apply()
        }
        return saved ?: defaultUrl(context)
    }

    fun jointEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(JOINT, false)

    internal fun normalize(value: String): String {
        val address = value.trim().trimEnd('/')
        if (address.isEmpty()) return ""
        val uri = runCatching { URI(address) }.getOrNull()
        require(uri != null && uri.host != null && uri.rawUserInfo == null && uri.rawQuery == null &&
            uri.rawFragment == null && (uri.port == -1 || uri.port in 1..65535) &&
            (uri.scheme == "https" || uri.scheme == "http" && uri.host in loopbackHosts)) {
            "请输入 HTTPS 服务地址，USB 联调可用 http://127.0.0.1:8787"
        }
        return address
    }

    private fun isLoopback(address: String) = runCatching { URI(address).host in loopbackHosts }.getOrDefault(false)

    fun failureMessage(error: Throwable, address: String, operation: String): String = when (error) {
        is CloudHttpException -> when (error.status) {
            401 -> "请到「我的」登录团队账号，再重试${operation}"
            403 -> if (error.reasonCode == "CLOUD_DISABLED") "团队云已停用，可继续使用本机拍照"
                else error.detail.ifBlank { "云服务拒绝访问，请检查账号权限" }
            404 -> "找不到云服务接口，请检查服务地址"
            408, 504 -> "${operation}超时，请重试"
            409 -> "构图方案已失效，需重新规划"
            503 -> if (error.reasonCode == "CLOUD_UNAVAILABLE")
                error.detail.ifBlank { "团队云推理尚未就绪，请联系管理员检查后台。" }
                else "云服务繁忙，请稍后重试"
            429 -> "云服务繁忙，请稍后重试"
            else -> error.detail.ifBlank { "${operation}失败（HTTP ${error.status}）" }
        }
        is SSLException -> "HTTPS 验证失败，请检查云服务证书"
        is SocketTimeoutException -> "${operation}超时，请检查网络后重试"
        is UnknownHostException -> "找不到云服务主机，请检查地址和网络"
        is IOException -> if (isLoopback(address)) "USB 云服务未连接，请连接开发机或设置 HTTPS 地址"
            else if (error is ConnectException) "连不上云服务，请检查地址和服务状态"
            else "云服务连接中断，请检查网络后重试"
        else -> "云服务响应格式不匹配，请检查服务版本"
    }

    private fun checkHealth(address: String) {
        val connection = URI("$address/health").toURL().openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            val status = connection.responseCode
            if (status != 200) throw CloudHttpException(status)
            val buffer = CharArray(2048)
            val text = StringBuilder()
            connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                while (true) {
                    val count = reader.read(buffer)
                    if (count < 0) break
                    require(text.length + count <= 4096)
                    text.append(buffer, 0, count)
                }
            }
            val health = JSONObject(text.toString())
            require(health.optString("status") == "ok" && health.optString("model") == "qwen3-vl-plus")
        } finally { connection.disconnect() }
    }

    fun show(activity: Activity, onSaved: () -> Unit) {
        val layout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val inset = (24 * resources.displayMetrics.density).roundToInt()
            setPadding(inset, inset / 2, inset, 0)
        }
        val address = EditText(activity).apply {
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            hint = "HTTPS 服务地址"
            setText(url(activity).takeUnless { it == PERSONAL })
            if (defaultUrl(activity) == PERSONAL) hint = "内置云服务（可选填其他 HTTPS 地址）"
            setSelectAllOnFocus(true)
        }
        layout.addView(address)
        val status = TextView(activity).apply {
            text = if (url(activity) == PERSONAL) "手机联网后直接调用视觉模型，留空使用当前配置。"
            else if (isLoopback(url(activity))) "当前使用 USB 联调。通过移动网络拍摄时，填写手机可访问的 HTTPS 相机服务地址。"
                else "云端模式会将选中主体的参考帧和滤镜试片发往此地址。留空可恢复默认地址。"
        }
        layout.addView(status)
        val joint = CheckBox(activity).apply {
            text = "取景前联合比较构图与风格（实验）"
            isChecked = jointEnabled(activity)
        }
        layout.addView(joint)
        val dialog = AlertDialog.Builder(activity).setTitle("云服务设置").setView(layout)
            .setPositiveButton("保存", null).setNeutralButton("测试连接", null).setNegativeButton("取消", null).create()
        fun input() = runCatching { normalize(address.text.toString()) }.onFailure { address.error = it.message }.getOrNull()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val value = input() ?: return@setOnClickListener
                activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(KEY, value.takeIf { it.isNotEmpty() }).putBoolean(JOINT, joint.isChecked).apply()
                dialog.dismiss()
                onSaved()
            }
            val test = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
            test.setOnClickListener {
                val value = input()?.ifBlank { defaultUrl(activity) } ?: return@setOnClickListener
                if (value.isBlank()) { address.error = "请填写云服务地址"; return@setOnClickListener }
                status.text = "正在连接云服务…"
                address.isEnabled = false
                test.isEnabled = false
                thread(name = "CloudBackendHealth") {
                    val message = runCatching {
                        if (value == PERSONAL) PersonalCloud.request(activity.applicationContext, "/health", JSONObject())
                        else checkHealth(value)
                    }.fold(
                        onSuccess = { if (value == PERSONAL) "视觉模型已响应，可开始取景。" else "相机服务已连接。模型将在构图时调用。" },
                        onFailure = { failureMessage(it, value, "连接") })
                    activity.runOnUiThread {
                        if (dialog.isShowing && !activity.isDestroyed) {
                            status.text = message
                            address.isEnabled = true
                            test.isEnabled = true
                        }
                    }
                }
            }
        }
        dialog.show()
    }
}
