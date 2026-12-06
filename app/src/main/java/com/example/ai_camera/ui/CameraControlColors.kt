package com.example.ai_camera.ui

import android.content.Context
import android.graphics.Color

/** Interface colours only. Filter swatches, comparison frames and the live image keep their own colours. */
internal class CameraControlColors(context: Context) {
    val dark = Appearance.isDark(context)
    val surface = if (dark) 0xff171717.toInt() else Color.WHITE
    val inset = if (dark) 0xff292929.toInt() else 0xffebebeb.toInt()
    val ink = if (dark) 0xfff5f5f5.toInt() else 0xff111111.toInt()
    val secondary = if (dark) 0xffb9b9c0.toInt() else 0xff505055.toInt()
    val line = if (dark) 0xff494949.toInt() else 0xffcdcdcd.toInt()
    val amber = if (dark) 0xffffc247.toInt() else 0xff754600.toInt()
    val assist = if (dark) CameraSpectrum.ice else 0xff15515d.toInt()
    val ripple = if (dark) 0x27ffffff else 0x20000000
}
