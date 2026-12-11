package io.github.jackwener.dsh.core.extensions

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class ExtensionEngineInputsTest {
    @Test fun `rows join the generated layer, including an empty one`() {
        val rows = "- insert:\n    - id: x\n"
        assertEquals("# Generated\n- insert:\n    - id: x\n", appendPatchRows("# Generated\n[]\n", rows))
        assertEquals("# G\n- id: tool-web\n  config: {}\n- insert:\n    - id: x\n", appendPatchRows("# G\n- id: tool-web\n  config: {}\n", rows))
        assertEquals("# G\n[]\n", appendPatchRows("# G\n[]\n", ""))
    }

    @Test fun `registry plan by region and mode`() {
        val cn = Locale.SIMPLIFIED_CHINESE
        assertEquals(listOf(PluginRegistries.NPMMIRROR, PluginRegistries.NPMJS), PluginRegistries.plan(RegistryMode.Auto, "", cn, "UTC"))
        assertEquals(listOf(PluginRegistries.NPMMIRROR, PluginRegistries.NPMJS), PluginRegistries.plan(RegistryMode.Auto, "", Locale.US, "Asia/Shanghai"))
        assertEquals(listOf(PluginRegistries.NPMJS, PluginRegistries.NPMMIRROR), PluginRegistries.plan(RegistryMode.Auto, "", Locale.US, "Europe/Berlin"))
        assertEquals(listOf(PluginRegistries.NPMJS, PluginRegistries.NPMMIRROR), PluginRegistries.plan(RegistryMode.Auto, "", Locale.TRADITIONAL_CHINESE, "Asia/Taipei"))
        assertEquals(listOf(PluginRegistries.NPMJS, PluginRegistries.NPMMIRROR), PluginRegistries.plan(RegistryMode.Npmjs, "", cn, "Asia/Shanghai"))
        assertEquals(listOf("https://npm.corp.example/"), PluginRegistries.plan(RegistryMode.Custom, " https://npm.corp.example ", cn, "UTC"))
        // An unusable custom URL falls back to automatic.
        assertEquals(PluginRegistries.plan(RegistryMode.Auto, "", cn, "UTC"), PluginRegistries.plan(RegistryMode.Custom, "ftp://x", cn, "UTC"))
        assertEquals(mapOf("DSH_PLUGIN_REGISTRY" to PluginRegistries.NPMJS, "DSH_PLUGIN_FALLBACK_REGISTRIES" to PluginRegistries.NPMMIRROR),
            PluginRegistries.env(listOf(PluginRegistries.NPMJS, PluginRegistries.NPMMIRROR)))
        assertEquals(null, PluginRegistries.normalize("https://user:pw@x.example"))
        assertEquals(RegistryMode.Auto, RegistryMode.of("bogus"))
    }
}
