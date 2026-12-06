package com.example.ai_camera.cloud

import android.content.Context
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal object PersonalCloud {
    private fun config(context: Context) = File(context.noBackupFilesDir, "personal-cloud.json")
    fun available(context: Context) = config(context).isFile

    @Synchronized private fun python(context: Context): Python {
        if (!Python.isStarted()) Python.start(AndroidPlatform(context.applicationContext))
        return Python.getInstance()
    }

    fun request(context: Context, path: String, payload: JSONObject): JSONObject {
        val module = python(context).getModule("field_cloud")
        val reply = JSONArray(module.callAttr("request", config(context).path, path, payload.toString()).toString())
        val status = reply.getInt(0)
        if (status != 200) throw CloudHttpException(status)
        val result = reply.getJSONObject(1)
        val metrics = result.optJSONObject("metrics")
        android.util.Log.i("CloudCamera", "personal route=$path decision=${result.optString("decision")} " +
            "reason=${result.optString("reason_code")} calls=${metrics?.optInt("calls")}")
        return result
    }
}
