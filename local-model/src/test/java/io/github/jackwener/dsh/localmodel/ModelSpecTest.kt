package io.github.jackwener.dsh.localmodel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ModelSpecTest {
    @Test fun longContextRetainsAllInputAndOutputReserve() {
        assertEquals(4096, ModelSpec.outputBudget(200_000))
        assertEquals(4096, ModelSpec.outputBudget(258_048))
        assertThrows(IllegalArgumentException::class.java) { ModelSpec.outputBudget(258_049) }
    }

    @Test fun resumeRejectsWrongOffsetAndDifferentModelSize() {
        ModelSpec.validateRange("bytes 100-2912109727/2912109728", 100)
        assertThrows(IllegalArgumentException::class.java) {
            ModelSpec.validateRange("bytes 0-2912109727/2912109728", 100)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ModelSpec.validateRange("bytes 100-199/200", 100)
        }
    }

    @Test fun textAcceptsChineseEncodingsAndRejectsBinary() {
        val text = "长文本附件"
        assertEquals(text, ModelSpec.decodeText(text.toByteArray(Charsets.UTF_8)))
        assertEquals(text, ModelSpec.decodeText(("\uFEFF" + text).toByteArray(Charsets.UTF_16LE)))
        assertEquals(text, ModelSpec.decodeText(text.toByteArray(charset("GB18030"))))
        assertThrows(IllegalArgumentException::class.java) { ModelSpec.decodeText(byteArrayOf(65, 0, 66)) }
    }
}
