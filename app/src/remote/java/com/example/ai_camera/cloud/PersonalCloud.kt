package com.example.ai_camera.cloud

import android.content.Context
import org.json.JSONObject

internal object PersonalCloud {
    fun available(context: Context) = false
    fun request(context: Context, path: String, payload: JSONObject): JSONObject =
        error("此构建使用 HTTPS 相机服务")
}
