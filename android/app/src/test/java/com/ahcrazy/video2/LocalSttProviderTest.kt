package com.ahcrazy.video2

import com.ahcrazy.video2.core.model.STTProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class LocalSttProviderTest {
    @Test fun localNeedsNoKeyAndIsNotAGlobalDefault() {
        assertNull(STTProvider.LOCAL.keyId)
        assertFalse(STTProvider.LOCAL.supportedOnAndroid)
        assertEquals(STTProvider.LOCAL, STTProvider.of("local"))
    }
}
