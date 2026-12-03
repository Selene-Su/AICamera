package com.example.ai_camera.camera

/** Main-thread shutter coordinator. Each exposure starts only after its predecessor has been saved. */
class PhotoSequence(
    private val later: (Long, () -> Unit) -> Unit,
    private val takePhoto: ((Boolean) -> Unit) -> Unit,
    private val changed: () -> Unit,
) {
    var active = false
        private set
    var remainingSeconds = 0
        private set
    var saved = 0
        private set
    private var limit = 1
    private var held = false
    private var generation = 0L
    val burst get() = active && limit > 1 && remainingSeconds == 0
    val cancellable get() = active && (remainingSeconds > 0 || limit > 1)

    fun start(timer: Int, count: Int, hold: Boolean = false) {
        if (active) return
        require(timer in listOf(0, 3, 5, 10) && count in listOf(0, 3, 5))
        if (hold && (timer != 0 || count != 0)) return
        held = hold
        limit = if (hold) 30 else count.coerceAtLeast(1)
        saved = 0
        active = true
        remainingSeconds = timer
        val token = ++generation
        tick(token)
    }

    private fun tick(token: Long) {
        if (token != generation) return
        changed()
        if (remainingSeconds > 0) {
            later(1000) {
                if (token == generation) {
                    remainingSeconds--
                    tick(token)
                }
            }
        } else {
            takePhoto { success ->
                if (token == generation) {
                    if (success) saved++
                    if (!success || saved >= limit) cancel() else {
                        changed()
                        later(if (held) 220 else 2000) { tick(token) }
                    }
                }
            }
        }
    }

    fun release() { if (held && active) cancel() }

    fun cancel() {
        if (!active) return
        generation++
        active = false
        remainingSeconds = 0
        held = false
        changed()
    }
}
