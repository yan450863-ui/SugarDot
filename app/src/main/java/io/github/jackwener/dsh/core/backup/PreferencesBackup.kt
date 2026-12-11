package io.github.jackwener.dsh.core.backup

import androidx.datastore.preferences.core.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable
data class SavedPreference(val name: String, val type: String, val value: JsonElement)

object PreferencesBackup {
    fun capture(preferences: Preferences): List<SavedPreference> = preferences.asMap().map { (key, value) ->
        when (value) {
            is String -> SavedPreference(key.name, "string", JsonPrimitive(value))
            is Boolean -> SavedPreference(key.name, "boolean", JsonPrimitive(value))
            is Int -> SavedPreference(key.name, "int", JsonPrimitive(value))
            is Long -> SavedPreference(key.name, "long", JsonPrimitive(value))
            is Float -> SavedPreference(key.name, "float", JsonPrimitive(value))
            is Double -> SavedPreference(key.name, "double", JsonPrimitive(value))
            is Set<*> -> SavedPreference(key.name, "strings", JsonArray(value.map { JsonPrimitive(it as String) }))
            else -> error("不支持的设置项 ${key.name}")
        }
    }

    fun apply(target: MutablePreferences, source: List<SavedPreference>) {
        require(source.size <= 500 && source.map { it.name }.distinct().size == source.size) { "设置备份格式无效" }
        val staged = mutablePreferencesOf()
        source.forEach { pref ->
            require(pref.name.length in 1..200) { "设置项名称无效" }
            when (pref.type) {
                "string" -> staged[stringPreferencesKey(pref.name)] = pref.value.jsonPrimitive.content
                "boolean" -> staged[booleanPreferencesKey(pref.name)] = pref.value.jsonPrimitive.boolean
                "int" -> staged[intPreferencesKey(pref.name)] = pref.value.jsonPrimitive.int
                "long" -> staged[longPreferencesKey(pref.name)] = pref.value.jsonPrimitive.long
                "float" -> staged[floatPreferencesKey(pref.name)] = pref.value.jsonPrimitive.float
                "double" -> staged[doublePreferencesKey(pref.name)] = pref.value.jsonPrimitive.double
                "strings" -> staged[stringSetPreferencesKey(pref.name)] = pref.value.jsonArray.map { it.jsonPrimitive.content }.toSet()
                else -> error("备份设置类型无效")
            }
        }
        target.clear()
        staged.asMap().forEach { (key, value) ->
            @Suppress("UNCHECKED_CAST")
            target[key as Preferences.Key<Any>] = value
        }
    }
}
