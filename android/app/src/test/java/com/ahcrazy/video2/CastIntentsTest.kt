package com.ahcrazy.video2

import android.provider.Settings
import com.ahcrazy.video2.ui.player.castScreenActions
import org.junit.Assert.assertEquals
import org.junit.Test

class CastIntentsTest {
    @Test fun triesTheCastScreenFirstAndFallsBackToWirelessSettings() {
        val actions = castScreenActions()
        assertEquals(Settings.ACTION_CAST_SETTINGS, actions.first())
        assertEquals(Settings.ACTION_WIRELESS_SETTINGS, actions.last())
    }
}
