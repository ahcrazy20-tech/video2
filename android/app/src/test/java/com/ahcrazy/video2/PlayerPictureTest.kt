package com.ahcrazy.video2

import android.view.LayoutInflater
import android.view.SurfaceView
import android.view.View
import androidx.activity.ComponentActivity
import androidx.media3.ui.PlayerView
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The player's picture is Media3's view with a layout of our own: it must open, and must not bring a second set of controls. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Video2Application::class)
class PlayerPictureTest {
    @Test fun thePictureHasASurfaceAndSubtitlesButNoControls() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val view = LayoutInflater.from(activity).inflate(R.layout.player_view, null) as PlayerView
        assertTrue(view.videoSurfaceView is SurfaceView)
        assertNotNull(view.subtitleView)
        assertFalse(view.useController)
        assertNull(view.findViewById<View>(androidx.media3.ui.R.id.exo_controller))
        // What the player screen does with it when it closes.
        view.player = null
    }
}
