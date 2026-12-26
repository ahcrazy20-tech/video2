package com.ahcrazy.video2

import com.ahcrazy.video2.data.CpuFeatures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CpuFeaturesTest {
    private fun auxv(vararg pairs: Pair<Long, Long>): ByteArray {
        val b = ByteBuffer.allocate(pairs.size * 16 + 16).order(ByteOrder.LITTLE_ENDIAN)
        pairs.forEach { (t, v) -> b.putLong(t); b.putLong(v) }
        return b.array() // ends with the AT_NULL pair (zeros)
    }

    @Test fun findsHwcap2InTheAuxiliaryVector() {
        val sme = 1L shl 23
        assertEquals(sme or 0x7fc77fffL, CpuFeatures.hwcap2Of(auxv(16L to 0x1234L, 26L to (sme or 0x7fc77fffL), 6L to 4096L), ByteOrder.LITTLE_ENDIAN))
    }

    @Test fun noHwcap2MeansUnknown() {
        assertNull(CpuFeatures.hwcap2Of(auxv(16L to 5L, 6L to 4096L), ByteOrder.LITTLE_ENDIAN))
        assertNull(CpuFeatures.hwcap2Of(ByteArray(0), ByteOrder.LITTLE_ENDIAN))
    }

    @Test fun readsTheFeatureNamesOfTheCpuInfoFile() {
        val info = "processor\t: 0\nBogoMIPS\t: 38.40\nFeatures\t: fp asimd sve sve2 sme sme2 bti\nCPU implementer\t: 0x41\n\nprocessor\t: 1\nFeatures\t: fp asimd\n"
        val f = CpuFeatures.featuresOf(info)!!
        assertEquals(setOf("fp", "asimd", "sve", "sve2", "sme", "sme2", "bti"), f)
        assertNull(CpuFeatures.featuresOf("processor\t: 0\nmodel name\t: x\n"))
        assertNull(CpuFeatures.featuresOf("Features\t: \n"))
    }
}
