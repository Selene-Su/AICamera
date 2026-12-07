package com.example.ai_camera.gallery

import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import java.util.concurrent.Executors

/** Deliver the result to the current gallery screen even across a rotation or a trip to the background. */
internal class GalleryAccountRequest : ViewModel() {
    enum class Action { LOGIN, LOGOUT }
    data class Completion(val action: Action, val error: Exception?)

    val completion = MutableLiveData<Completion?>()
    var pending: Action? = null
        private set
    private val executor = Executors.newSingleThreadExecutor()

    fun start(action: Action, work: () -> Unit) {
        if (pending != null) return
        pending = action
        executor.execute {
            val error = try { work(); null } catch (e: Exception) { e }
            completion.postValue(Completion(action, error))
        }
    }

    fun consume(): Completion? {
        val result = completion.value ?: return null
        pending = null
        completion.value = null
        return result
    }

    override fun onCleared() { executor.shutdown() }
}
