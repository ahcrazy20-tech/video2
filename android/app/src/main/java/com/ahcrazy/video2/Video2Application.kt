package com.ahcrazy.video2

import android.app.Application
import com.ahcrazy.video2.data.AppSettings
import com.ahcrazy.video2.data.DownloadManager
import com.ahcrazy.video2.data.LibraryStore
import com.ahcrazy.video2.data.MagicSearchRepository
import com.ahcrazy.video2.data.TranslationManager

/** Manual DI container (the iOS app injects the same stores as EnvironmentObjects). */
class Video2Application : Application() {
    lateinit var settings: AppSettings
    lateinit var library: LibraryStore
    lateinit var downloads: DownloadManager
    lateinit var translations: TranslationManager
    lateinit var magic: MagicSearchRepository
    lateinit var assistant: com.ahcrazy.video2.data.VideoAssistant

    override fun onCreate() {
        super.onCreate()
        settings = AppSettings(this)
        library = LibraryStore(this)
        downloads = DownloadManager(this, library)
        translations = TranslationManager(this, library, settings)
        magic = MagicSearchRepository()
        assistant = com.ahcrazy.video2.data.VideoAssistant(this, settings)
    }
}
fun android.app.Activity.app(): Video2Application = application as Video2Application
