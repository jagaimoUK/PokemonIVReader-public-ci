package com.example.pokemonivreader

import android.app.Application
import android.media.MediaPlayer
import android.widget.VideoView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class BattleClipPreviewTest {
    private class Player : MediaPlayer() {
        val seeks = mutableListOf<Long>()
        var released = false
        override fun seekTo(msec: Long, mode: Int) {
            seeks.add(msec)
            check(!released)
            assertEquals(SEEK_CLOSEST, mode)
        }
    }

    @Test fun stopAndRestartSameActivityInvalidatesOldPreparedListener() {
        val controller = Robolectric.buildActivity(BattleClipActivity::class.java).setup()
        val activity = controller.get()
        val preview = activity.preview
        val oldView = VideoView(activity)
        preview.bind(oldView, { 124000L }) { error("unexpected error") }
        val listener = shadowOf(oldView).onPreparedListener
        val old = Player()
        listener.onPrepared(old)
        assertTrue(preview.ready)
        assertTrue(preview.play())
        controller.pause().stop()
        old.released = true
        assertFalse(preview.ready)
        assertFalse(preview.playing)
        controller.restart().start().resume().visible()
        assertSame(activity, controller.get())
        assertFalse(preview.seek(900000))
        val newView = VideoView(activity)
        preview.bind(newView, { 450000L }) { error("unexpected error") }
        listener.onPrepared(old)
        assertFalse(preview.ready)
        val fresh = Player()
        shadowOf(newView).onPreparedListener.onPrepared(fresh)
        listener.onPrepared(old)
        preview.release(oldView)
        assertTrue(preview.seek(700000))
        assertEquals(listOf(124L), old.seeks)
        assertEquals(listOf(450L, 700L), fresh.seeks)
        controller.pause().stop().destroy()
        old.release()
        fresh.release()
    }

    @Test fun surfaceLossWithoutActivityStopAndLatePlatformErrorAreSafe() {
        val view = VideoView(RuntimeEnvironment.getApplication())
        val preview = BattleClipPreview()
        preview.start()
        preview.bind(view, { 0L }) { error("unexpected error") }
        val shadow = shadowOf(view)
        val listener = shadow.onPreparedListener
        val player = Player()
        listener.onPrepared(player)
        preview.play()
        val generation = preview.generation
        shadow.fakeSurfaceHolder.callbacks.toList().forEach { it.surfaceDestroyed(view.holder) }
        assertTrue(preview.generation > generation)
        assertFalse(preview.ready)
        assertFalse(preview.playing)
        player.released = true
        listener.onPrepared(player)
        assertFalse(preview.seek(1000))
        assertEquals(listOf(0L), player.seeks)
        val next = VideoView(RuntimeEnvironment.getApplication())
        preview.bind(next, { 0L }) { error("unexpected error") }
        val fresh = Player()
        shadowOf(next).onPreparedListener.onPrepared(fresh)
        fresh.released = true
        assertFalse(preview.seek(1500))
        assertFalse(preview.ready)
        assertFalse(preview.play())
        preview.stop()
        player.release()
        fresh.release()
    }
}
