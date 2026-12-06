package com.example.ai_camera.gallery

import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import java.util.concurrent.Executors

/** A rotation or temporary background transition can occur between sending the JPEG and receiving its receipt. */
internal class GalleryPost : ViewModel() {
    data class Completion(val owner: String, val revision: String, val result: Result<GalleryReceipt>)
    val completion = MutableLiveData<Completion?>()
    private val executor = Executors.newSingleThreadExecutor()
    var running = false
        private set

    fun start(owner: String, revision: String, send: () -> GalleryReceipt) {
        if (running) return
        running = true
        executor.execute {
            completion.postValue(Completion(owner, revision, runCatching(send)))
        }
    }

    fun consume(): Completion? {
        val done = completion.value ?: return null
        running = false
        completion.value = null
        return done
    }

    override fun onCleared() { executor.shutdown() }
}