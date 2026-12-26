package com.ahcrazy.video2.ui.player

import android.os.Handler
import android.os.Looper
import androidx.media3.common.Player

/**
 * Closes the players of a screen that was left a moment later. Releasing a player makes the main thread wait until its decoders are
 * shut down; done while the screen closes, that wait is a skipped frame at the start of the way back to the library, up to three times
 * (picture, dub, music). Here the sound stops at once, the decoders are shut down on the player's own thread once the next screen is
 * in place, and only then is the (now quick) release asked for. Main thread only.
 */
internal object PlayerClose {
    private const val STOP_AFTER_MS = 350L
    private const val RELEASE_AFTER_MS = 650L
    private val main = Handler(Looper.getMainLooper())
    private val waiting = LinkedHashSet<Player>()

    fun later(player: Player) {
        player.pause()
        waiting += player
        main.postDelayed({ if (player in waiting) runCatching { player.stop() } }, STOP_AFTER_MS)
        main.postDelayed({ release(player) }, RELEASE_AFTER_MS)
    }

    /** Another video is about to open: phones have few video decoders, so the old players go first. */
    fun now() = waiting.toList().forEach(::release)

    private fun release(player: Player) { if (waiting.remove(player)) runCatching { player.release() } }
}
