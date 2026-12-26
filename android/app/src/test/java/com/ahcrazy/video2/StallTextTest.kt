package com.ahcrazy.video2

import com.ahcrazy.video2.core.util.StallText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StallTextTest {
    private fun at(name: String, method: String) = StackTraceElement(name, method, "F.kt", 1)

    @Test fun namesTheCallThatBlocksAndTheAppCodeBehindIt() {
        val stack = arrayOf(at("java.io.UnixFileSystem", "getLength0"), at("java.io.File", "length"),
            at("com.ahcrazy.video2.data.dubbing.DubResume\$Companion", "pruneStore"),
            at("com.ahcrazy.video2.data.dubbing.DubResume\$Companion", "forVideo"),
            at("com.ahcrazy.video2.ui.dubbing.DubbingSheetKt", "DubbingSheet"), at("android.os.Looper", "loop"))
        assertEquals("at java.io.UnixFileSystem.getLength0, from data.dubbing.DubResume\$Companion.pruneStore < " +
            "data.dubbing.DubResume\$Companion.forVideo < ui.dubbing.DubbingSheetKt.DubbingSheet", StallText.describe(stack))
    }

    @Test fun withoutAppCodeTheLibraryBehindTheCallIsNamed() {
        val stack = arrayOf(at("java.lang.Object", "wait"), at("java.lang.Object", "wait"),
            at("androidx.media3.exoplayer.ExoPlayerImplInternal", "release"), at("androidx.media3.exoplayer.ExoPlayerImpl", "release"),
            at("android.os.Handler", "dispatchMessage"), at("android.os.Looper", "loop"))
        assertEquals("at java.lang.Object.wait, from androidx.media3.exoplayer.ExoPlayerImplInternal.release < " +
            "androidx.media3.exoplayer.ExoPlayerImpl.release < android.os.Handler.dispatchMessage", StallText.describe(stack))
    }

    @Test fun aThreadThatOnlyWaitsForItsNextMessageIsNotBusy() {
        assertNull(StallText.describe(arrayOf(at("android.os.MessageQueue", "nativePollOnce"), at("android.os.MessageQueue", "next"),
            at("android.os.Looper", "loop"))))
        assertNull(StallText.describe(emptyArray()))
    }
}
