package com.ahcrazy.video2

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.ahcrazy.video2.core.model.MediaKind
import com.ahcrazy.video2.core.util.IncomingLink
import com.ahcrazy.video2.core.model.SavedVideo
import com.ahcrazy.video2.core.util.StartReport
import com.ahcrazy.video2.data.MainWatch
import com.ahcrazy.video2.data.PerfTrace
import com.ahcrazy.video2.ui.Video2Root
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        PerfTrace.mark(StartReport.OPENING)
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        handleIncomingFile(intent)
        handleIncomingLink(intent)
        setContent { Video2Root() }
        PerfTrace.mark("activity created")
        PerfTrace.markFirstFrame(this)
        PerfTrace.trackFrames(window)
    }

    override fun onStart() {
        super.onStart()
        MainWatch.start()
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        MainWatch.touched()
    }

    override fun onStop() {
        super.onStop()
        MainWatch.stop()
        // Frame statistics of the screen that was on when the app went to the background.
        Thread {
            PerfTrace.flush()
            runCatching { (application as Video2Application).library.flush() } // a playback position still waiting to be written
        }.start()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingFile(intent)
        handleIncomingLink(intent)
    }

    /** «شارك إلى كادر» (a link from another app), and the widget / quick tile «الصق الرابط». */
    private fun handleIncomingLink(intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_SEND -> {
                if (intent.type?.startsWith("text/") != true) return
                IncomingLink.extract(intent.getCharSequenceExtra(Intent.EXTRA_TEXT))?.let(IncomingLink::offer)
                intent.action = null // Do not handle the same share again after a rotation.
            }
            com.ahcrazy.video2.data.dubbing.DubAutoResume.ACTION -> {
                com.ahcrazy.video2.data.dubbing.DubAutoResume.offer(intent.getStringExtra("videoId"))
                intent.action = null
            }
            com.ahcrazy.video2.data.dubbing.DubAutoResume.PLAY_ACTION -> {
                com.ahcrazy.video2.data.dubbing.DubAutoResume.play.value = intent.getStringExtra("videoId")
                intent.action = null
            }
            "com.ahcrazy.video2.PASTE_LINK" -> {
                IncomingLink.requestPaste()
                intent.action = null
            }
        }
    }

    /** Files opened from a file manager land directly in the Library (iOS document-types parity). */
    private fun handleIncomingFile(intent: Intent?) {
        val uri: Uri = intent?.data ?: return
        if (uri.scheme != "content" && uri.scheme != "file") return
        Thread {
            runCatching {
                val app = application as Video2Application
                val name = uri.lastPathSegment?.substringAfterLast('/') ?: "مستورد"
                val dest = File(app.library.videosDir, "${System.currentTimeMillis()}-${name}")
                contentResolver.openInputStream(uri)?.use { it.copyTo(dest.outputStream()) } ?: return@Thread
                val kind = MediaKind.infer(dest.name, contentResolver.getType(uri))
                app.library.add(SavedVideo(title = name, sourceUrl = uri.toString(), localPath = dest.absolutePath,
                    kind = kind, fileSize = dest.length(), extractionMethod = "opened-file"))
            }
        }.start()
        intent.data = null
    }
}
