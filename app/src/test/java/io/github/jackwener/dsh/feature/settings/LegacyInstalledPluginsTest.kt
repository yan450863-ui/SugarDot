package io.github.jackwener.dsh.feature.settings

import android.app.Application
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@Suppress("DEPRECATION") @SQLiteMode(SQLiteMode.Mode.LEGACY)
class LegacyInstalledPluginsTest {
    private fun inventory(json: String) = requireNotNull(legacyPluginInventory(JSONObject(json)))

    @Test fun offersOnlyNewerSupportedVersions() {
        fun update(v: String) = inventory("""{"supported":[{"package":"a","version":"0.2.75"}],
            "plugins":[{"package":"a","installed":true,"version":"$v"}]}""").single().update
        assertEquals("0.2.75", update("0.1.22"))
        assertNull(update("0.2.75"))
        assertNull(update("0.2.100"))
        assertNull(update("unknown"))
    }

    @Test fun onlyExplicitlyInstalledPackagesAppear() {
        val entries = inventory("""{
            "supported":[{"package":"@guotree/magpie-websearch"}],
            "plugins":[
                {"package":"@guotree/magpie-websearch","installed":false},
                {"package":"unknown","version":"1"},
                {"package":" ","installed":true},
                {"package":"@other/magpie-websearch","installed":true,"version":"2"},
                {"package":"@other/magpie-websearch","installed":true,"version":"2"}
            ]
        }""")
        assertEquals("@other/magpie-websearch", entries.single().id)
        assertEquals("@other/magpie-websearch", entries.single().name)
        assertEquals("2", entries.single().version)
        assertTrue(inventory("""{"plugins":[],"supported":[{"package":"example"}]}""").isEmpty())
    }

    @Test fun accountsRemainManageableWithoutMarketMetadata() {
        val entry = inventory("""{"plugins":[{
            "package":"@magpie-community/opencode-workbuddy-auth","installed":true,
            "providers":[{"id":"workbuddy","name":"WorkBuddy","signedIn":true,"user":"private-user",
                "methods":[{"type":"oauth"},{"type":"api"}]}]
        }]}""").single()
        assertEquals("WorkBuddy", entry.name)
        assertEquals(2, entry.providers.single().getJSONArray("methods").length())
        assertTrue(entry.matches(" workBUDDY ", enabledOnly = true))
        assertTrue(entry.matches("@magpie-community/opencode-workbuddy-auth", enabledOnly = false))
        assertFalse(entry.matches("private-user", enabledOnly = false))
    }

    @Test fun oldSearchPluginIsReplacedByBuiltInSearch() {
        val entries = inventory("""{"plugins":[
            {"package":"@guotree/magpie-websearch","installed":true,"sources":[
                {"id":"custom","enabled":false,"url":"https://private.example"},
                {"id":"bing","name":"必应","enabled":true}]},
            {"package":"inactive","installed":true,"sources":[{"id":"bing","enabled":false,"hasKey":true}]},
            {"package":"account","installed":true,"providers":[{"id":"provider","signedIn":false}]},
            {"package":"disabled","installed":true,"enabled":false,"providers":[{"signedIn":true}]}
        ]}""")
        assertTrue(entries.none { it.id == "@guotree/magpie-websearch" })
        assertTrue(entries.none { it.matches("", enabledOnly = true) })
        assertEquals(3, entries.size)
    }

    @Test fun failureKeepsLastInventoryAndSuccessfulRemovalClearsIt() {
        val state = LegacyPluginState().updated(JSONObject("""{"plugins":[{"package":"one","installed":true}]}"""), 1)
        for (json in listOf("{}", """{"error":"state_failed"}""", """{"error":"remove_failed","plugins":[]}""")) {
            val failure = state.updated(JSONObject(json), 2)
            assertSame(state.entries, failure.entries)
            assertEquals(2, failure.error)
            val removed = failure.updated(JSONObject("""{"plugins":[{"package":"one","installed":false}]}"""), 3)
            assertNull(removed.error)
            assertTrue(requireNotNull(removed.entries).isEmpty())
        }
    }

    @Test fun partialWorkBuddyOnlyCountsActiveRoutes() {
        val row = magpieProviderRows(listOf(
            JSONObject("""{"id":"workbuddy","plugin":true,"off":true,"enabledModels":["old"]}"""),
            JSONObject("""{"id":"workbuddy-ai","plugin":true,"enabledModels":["new"]}"""),
        )).single()
        assertTrue(row.partial && row.enabled)
        assertEquals(listOf("new"), row.enabledModels)
        assertEquals(io.github.jackwener.dsh.R.string.ms_diag_listing_dns, listingHint("HTTP 502 · listing_dns"))
    }

    @Test fun pluginWithoutManualPicksUsesOnlyItsLiveModels() {
        val snapshot = JSONObject("""{"providers":[
            {"id":"workbuddy","plugin":true,"models":[],"enabledModels":[]},
            {"id":"workbuddy-ai","plugin":true},
            {"id":"direct"}],"entries":[
            {"owner":"workbuddy","model":"shared"},
            {"owner":"workbuddy-ai","model":"shared"},
            {"owner":"workbuddy-ai","model":"max-model"},
            {"owner":"workbuddy","model":""},
            {"owner":"direct","model":"other"}]}""")
        val vendors = snapshot.rows("providers")
        val rows = magpieProviderRows(vendors, snapshot.rows("entries"))
        assertEquals(listOf("shared", "max-model"), rows.first().models)
        assertEquals(rows.first().models, rows.first().enabledModels)
        assertTrue(rows.first().matches("max-model"))
        assertTrue(rows.last().models.isEmpty())
        assertEquals(0, vendors.first().getJSONArray("models").length())
        vendors[1].put("off", true)
        assertEquals(listOf("shared"), magpieProviderRows(vendors, snapshot.rows("entries")).first().models)
    }

    @Test fun workBuddyProvidersShareOnePresentationRow() {
        val rows = magpieProviderRows(listOf(
            JSONObject("""{"id":"workbuddy","name":"WorkBuddy","plugin":true,
                "models":["workbuddy/fast","shared"],"enabledModels":["shared"],"off":false}"""),
            JSONObject("""{"id":"workbuddy-ai","name":"WorkBuddy AI","plugin":true,
                "models":["workbuddy-ai/fast","shared"],"enabledModels":["workbuddy-ai/fast"],"off":false}"""),
            JSONObject("""{"id":"other","name":"Other","models":["other/model"],"off":false}"""),
        ))

        val workBuddy = rows.single { it.name == "WorkBuddy" }
        assertEquals(listOf("workbuddy", "workbuddy-ai"), workBuddy.providerIds)
        assertEquals(listOf("workbuddy/fast", "shared", "workbuddy-ai/fast"), workBuddy.models)
        assertEquals(listOf("shared", "workbuddy-ai/fast"), workBuddy.enabledModels)
        assertEquals(2, rows.size)
    }
}
