package com.example.ai_camera.filter.render

import com.example.ai_camera.filter.FilterRecipe

/** Main-thread display boundary. Analysis and ImageCapture always remain unmodified. */
interface PreviewFilterRenderer : AutoCloseable {
    fun apply(recipe: FilterRecipe)
    fun clear()
    fun isAvailable(): Boolean
}
