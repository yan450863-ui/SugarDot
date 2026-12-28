package io.github.jackwener.dsh.core.search

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SearchRepository @Inject constructor(@ApplicationContext context: Context) {
    private val preferences = context.getSharedPreferences("web-search", Context.MODE_PRIVATE)
    private val mutableSettings = MutableStateFlow(SearchSettings.fromStored(
        sourceId = preferences.getString("source", null),
        enabled = if (preferences.contains("enabled")) preferences.getBoolean("enabled", true) else null,
    ))
    private val mutex = Mutex()
    val settings = mutableSettings.asStateFlow()

    suspend fun setEnabled(enabled: Boolean) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val previous = mutableSettings.value
            if (previous.enabled == enabled) return@withLock
            if (!preferences.edit().putBoolean("enabled", enabled).commit()) {
                preferences.edit().putBoolean("enabled", previous.enabled).commit()
                throw IOException("搜索开关保存失败，请重试")
            }
            mutableSettings.value = previous.copy(enabled = enabled)
        }
    }

    internal class EngineInputs(val settings: SearchSettings, val environment: Map<String, String>)

    internal suspend fun engineInputs(): EngineInputs = mutex.withLock {
        val config = settings.value
        EngineInputs(config, SearchEngineInputs.env(config))
    }
}
