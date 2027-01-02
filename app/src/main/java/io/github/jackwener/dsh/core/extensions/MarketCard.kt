package io.github.jackwener.dsh.core.extensions

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class MarketCard(val name: String, val version: String, val source: String,
    val engine: String, val requires: String, val title: String) {
    fun text() = PREFIX + Json.encodeToString(serializer(), this)

    companion object {
        const val PREFIX = "[SugarDot DSH Market] 请检查并适配此插件，保留原包，安装前确认。 "

        fun from(entry: MarketEntry, title: String, engine: String?): MarketCard? {
            val version = entry.installVersion ?: return null
            val pin = MarketInstall.pin(entry) ?: return null
            return MarketCard(entry.name, version.version, pin.spec, engine ?: version.compatibility?.runtimeVersion.orEmpty(),
                version.engines["dsh"].orEmpty(), title)
        }

        fun parse(text: String): MarketCard? {
            if (!text.startsWith(PREFIX)) return null
            return runCatching { Json.decodeFromString(serializer(), text.substring(PREFIX.length)) }.getOrNull()
                ?.takeIf { it.name.isNotBlank() && it.version.isNotBlank() && InstallSource.pinnedGithub(it.source) != null }
        }
    }
}
