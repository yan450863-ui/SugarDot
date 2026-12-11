package io.github.jackwener.dsh.core.privacy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class PrivacyConfigTest {
    @Test
    fun enablesSecretMaskingByDefault() {
        assertEquals(PrivacyConfig(enabled = true, personal = false), PrivacyConfig())
    }

    @Test
    fun readsExplicitFlags() {
        assertEquals(PrivacyConfig(enabled = true, personal = false),
            PrivacyRepository.decodeConfig("""{"version":1,"enabled":true,"personal":false}"""))
        assertEquals(PrivacyConfig(enabled = false, personal = false),
            PrivacyRepository.decodeConfig("""{"version":1,"enabled":false,"personal":false}"""))
    }

    @Test
    fun rejectsMissingOrCoercedFlags() {
        listOf(
            """{"version":1,"personal":false}""",
            """{"version":1,"enabled":false}""",
            """{"version":1,"enabled":"false","personal":false}""",
            """{"version":1,"enabled":true,"personal":0}""",
        ).forEach { text -> assertThrows(Exception::class.java) { PrivacyRepository.decodeConfig(text) } }
    }

    @Test
    fun rejectsUnsupportedOrInvalidConfiguration() {
        listOf(
            """{"version":2,"enabled":true,"personal":true}""",
            """{"version":"1","enabled":true,"personal":false}""",
            """{"version":1,"enabled":true,"personal":false""",
        ).forEach { text -> assertThrows(Exception::class.java) { PrivacyRepository.decodeConfig(text) } }
    }
}
