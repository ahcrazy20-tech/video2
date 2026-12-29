package com.ahcrazy.video2

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.ahcrazy.video2.core.model.MediaKind
import com.ahcrazy.video2.core.util.IncomingFile
import com.ahcrazy.video2.core.util.IncomingLink
import com.ahcrazy.video2.core.model.SavedVideo
import com.ahcrazy.video2.core.util.StartReport
import com.ahcrazy.video2.data.DiagLog
import com.ahcrazy.video2.data.MainWatch
import com.ahcrazy.video2.data.PerfTrace
import com.ahcrazy.video2.ui.Video2Root
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onDestroy() {
        PerfTrace.detach(window)
        super.onDestroy()
    }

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

    /**
     * Files opened from a file manager land directly in the Library (iOS document-types parity). The person is told when the film is in
     * (and the root screen shows the library), or why it could not be read: before, the copy ended in silence either way (a file manager
     * that gives no read permission raised a SecurityException that was swallowed).
     */
    private fun handleIncomingFile(intent: Intent?) {
        val uri: Uri = intent?.data ?: return
        if (uri.scheme != "content" && uri.scheme != "file") return
        intent.data = null // Do not copy the same film again after a rotation.
        val app = application as Video2Application
        val context = applicationContext
        fun say(text: String) = runOnUiThread { Toast.makeText(context, text, Toast.LENGTH_LONG).show() }
        Thread {
            var dest: File? = null
            try {
                val (shown, size) = displayInfo(uri)
                val name = IncomingFile.titleFor(shown, uri.lastPathSegment)
                if (size >= IncomingFile.BIG_BYTES) say("بنضيف \"$name\" للمكتبة… ممكن ياخد كام دقيقة")
                val target = File(app.library.videosDir, "${System.currentTimeMillis()}-${IncomingFile.fileName(name)}")
                dest = target
                val input = contentResolver.openInputStream(uri) ?: throw java.io.FileNotFoundException("no stream for the address")
                input.use { source -> target.outputStream().use { out -> source.copyTo(out) } }
                val kind = MediaKind.infer(target.name, contentResolver.getType(uri))
                app.library.add(SavedVideo(title = name, sourceUrl = uri.toString(), localPath = target.absolutePath,
                    kind = kind, fileSize = target.length(), extractionMethod = "opened-file"))
                DiagLog.log("import", "a file from another app is in the library: $name, ${target.length() / 1024} KB")
                IncomingFile.added()
                say("اتضاف للمكتبة: $name")
            } catch (e: Exception) {
                dest?.delete()
                DiagLog.log("import", "a file from another app could not be copied (${uri.scheme}): ${e::class.simpleName}: ${e.message}")
                say(if (e is SecurityException || uri.scheme == "file") "التطبيق التاني مادّاش صلاحية قراية الملف ده، جرّب «استيراد من الملفات» من المكتبة"
                    else "مقدرتش أفتح الملف ده")
            }
        }.start()
    }

    /** The name and size a file manager gives for [uri]; both missing is fine. */
    private fun displayInfo(uri: Uri): Pair<String?, Long> {
        var name: String? = null
        var size = 0L
        runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (!c.moveToFirst()) return@use
                val nameAt = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeAt = c.getColumnIndex(OpenableColumns.SIZE)
                if (nameAt >= 0) name = c.getString(nameAt)
                if (sizeAt >= 0 && !c.isNull(sizeAt)) size = c.getLong(sizeAt)
            }
        }
        return name to size
    }
}
