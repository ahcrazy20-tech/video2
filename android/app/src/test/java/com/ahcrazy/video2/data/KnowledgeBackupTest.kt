package com.ahcrazy.video2.data

import com.ahcrazy.video2.data.backup.KnowledgeBackup
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeBackupTest {
    @Test fun onlyKnownFilesCanBeRestored() {
        assertTrue(KnowledgeBackup.allowedPath("series-voices.json"))
        assertTrue(KnowledgeBackup.allowedPath("Translations/series/show.txt"))
        assertFalse(KnowledgeBackup.allowedPath("Translations/series/../learned-edits.txt"))
        assertFalse(KnowledgeBackup.allowedPath("Translations/series/.."))
        assertFalse(KnowledgeBackup.allowedPath("../shared_prefs/x.xml"))
        assertFalse(KnowledgeBackup.allowedPath("videos/a.mp4"))
    }
}
