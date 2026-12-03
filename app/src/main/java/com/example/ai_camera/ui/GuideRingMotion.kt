package com.example.ai_camera.ui

import com.example.ai_camera.guidance.GuidePoint
import kotlin.math.exp
import kotlin.math.hypot

/** Presentation filter for the ring only. The guide controller still evaluates the observed position. */
internal class GuideRingMotion {
    private var displayed: GuidePoint? = null
    private var previousTime = 0L
    var moving = false
        private set

    fun clear() {
        displayed = null
        moving = false
    }

    fun sample(target: GuidePoint, now: Long): GuidePoint {
        val old = displayed
        val elapsed = now - previousTime
        previousTime = now
        moving = false
        val next = if (old == null || elapsed !in 0L..450L) {
            target
        } else {
            val dx = target.x - old.x
            val dy = target.y - old.y
            val distance = hypot(dx, dy)
            when {
                distance <= .004f -> old
                distance >= .18f -> target
                else -> {
                    val weight = (1 - exp(-elapsed / 85.0)).toFloat()
                    moving = true
                    GuidePoint(old.x + weight * dx, old.y + weight * dy)
                }
            }
        }
        displayed = next
        return next
    }
}
