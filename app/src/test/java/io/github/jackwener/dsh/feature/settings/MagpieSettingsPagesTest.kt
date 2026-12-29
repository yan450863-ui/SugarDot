package io.github.jackwener.dsh.feature.settings

import android.app.Application
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class MagpieSettingsPagesTest {
    @Test fun retiredPagesAreUnavailableWhileDirectProviderPagesRemain() {
        val pages = MagpiePageKind.entries.map { it.name }
        assertFalse(pages.any { it in setOf("Groups", "Group", "RemoveGroup", "RemoveProvider", "Key", "AddKey", "KeyProtocol", "ImageModel") })
        assertTrue(pages.containsAll(listOf("Providers", "Provider", "Preview")))
    }

    @Test fun legacySnapshotListsOnlyDirectProvidersAndKeepsTheirModels() {
        val snapshot = JSONObject("""{
            "groups":[{"id":"old","members":["vendor/chat"]}],
            "providers":[{"id":"vendor","name":"Vendor","models":["chat","vision"],"enabledModels":["chat"]}]
        }""")
        val row = magpieProviderRows(snapshot.rows("providers")).single()
        assertEquals(listOf("vendor"), row.providerIds)
        assertEquals(listOf("chat", "vision"), row.models)
        assertEquals(listOf("chat"), row.enabledModels)
        assertTrue(row.matches("vision"))
        assertFalse(row.matches("old"))
    }
}
