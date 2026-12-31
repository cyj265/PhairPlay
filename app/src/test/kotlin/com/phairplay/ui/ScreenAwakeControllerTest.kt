package com.phairplay.ui

import android.app.Activity
import android.view.Window
import android.view.WindowManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * ScreenAwakeControllerTest — window flag bookkeeping of the screen-awake helper (T-13).
 *
 * WHY: the flag must be added once while a cast surface is up and cleared exactly once
 * when the app returns to its home screen; the MediaSession is a best-effort addition
 * (its failure must never break the flag).
 */
class ScreenAwakeControllerTest {

    private lateinit var activity: Activity
    private lateinit var window: Window
    private lateinit var controller: ScreenAwakeController

    @Before
    fun setUp() {
        activity = mockk(relaxed = true)
        window = mockk(relaxed = true)
        every { activity.window } returns window
        controller = ScreenAwakeController(activity)
    }

    @Test
    fun `setAwake true adds the keep-screen-on flag`() {
        controller.setAwake(true)

        assertTrue(controller.isAwake)
        verify(exactly = 1) { window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        verify(exactly = 0) { window.clearFlags(any()) }
    }

    @Test
    fun `setAwake is idempotent`() {
        controller.setAwake(true)
        controller.setAwake(true)

        verify(exactly = 1) { window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    @Test
    fun `setAwake false clears the flag`() {
        controller.setAwake(true)
        controller.setAwake(false)

        assertFalse(controller.isAwake)
        verify(exactly = 1) { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    @Test
    fun `setPlaying is safe before awake and after release`() {
        controller.setPlaying(true)
        controller.setAwake(true)
        controller.setPlaying(true)
        controller.setPlaying(false)
        controller.setAwake(false)
        controller.setPlaying(true)

        assertFalse(controller.isAwake)
    }
}
