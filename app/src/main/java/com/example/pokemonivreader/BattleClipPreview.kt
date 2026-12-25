package com.example.pokemonivreader

import android.media.MediaPlayer
import android.view.SurfaceHolder
import android.widget.VideoView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Main-thread, activity-local ownership. VideoView can release its player without
 * a composition change. A new surface gets a new view and new listeners. */
internal class BattleClipPreview {
    var started by mutableStateOf(false)
        private set
    var generation by mutableStateOf(0L)
        private set
    private var view: VideoView? = null
    private var surface: SurfaceHolder.Callback? = null
    private var player by mutableStateOf<MediaPlayer?>(null)
    val ready get() = started && player != null
    var playing by mutableStateOf(false)
        private set

    fun start() {
        started = true
    }

    fun stop() {
        started = false
        clear()
    }

    fun clear() {
        view?.let(::release)
    }

    fun release(owner: VideoView) {
        if (owner !== view) return
        player = null
        playing = false
        view = null
        generation++
        surface?.let { owner.holder.removeCallback(it) }
        surface = null
        owner.setOnPreparedListener(null)
        owner.setOnCompletionListener(null)
        owner.setOnErrorListener(null)
        // Unlike stopPlayback(), suspend also releases a still-preparing player.
        owner.suspend()
        owner.setVideoURI(null) // A retiring surface must not reopen the old URI on resume.
    }

    fun bind(owner: VideoView, positionUs: () -> Long, onError: () -> Unit) {
        if (!started) return
        clear()
        view = owner
        val epoch = generation
        fun current() = started && epoch == generation && view === owner
        val callback = object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) = Unit
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                if (current()) release(owner)
            }
        }
        surface = callback
        owner.holder.addCallback(callback)
        owner.setOnPreparedListener { prepared ->
            if (current()) {
                player = prepared
                if (!seek(positionUs())) onError()
            }
        }
        owner.setOnCompletionListener { if (current()) playing = false }
        owner.setOnErrorListener { _, _, _ ->
            if (current()) {
                player = null
                playing = false
                onError()
            }
            true
        }
    }

    private inline fun usePlayer(action: (VideoView, MediaPlayer) -> Unit): Boolean {
        val owner = view ?: return false
        val prepared = player ?: return false
        if (!started) return false
        return try {
            action(owner, prepared)
            true
        } catch (_: IllegalStateException) {
            // An asynchronous platform error may precede the surface callback.
            player = null
            playing = false
            false
        }
    }

    fun seek(us: Long) = usePlayer { owner, prepared ->
        if (playing) owner.pause()
        playing = false
        prepared.seekTo(us / 1000, MediaPlayer.SEEK_CLOSEST)
    }

    fun play() = usePlayer { owner, _ ->
        owner.start()
        playing = true
    }

    fun pause() = usePlayer { owner, _ ->
        owner.pause()
        playing = false
    }

    fun positionUs(): Long? {
        var us: Long? = null
        usePlayer { owner, _ -> us = owner.currentPosition.takeIf { it >= 0 }?.toLong()?.times(1000) }
        return us
    }
}
