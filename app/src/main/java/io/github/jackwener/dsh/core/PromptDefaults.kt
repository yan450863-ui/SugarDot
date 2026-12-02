package io.github.jackwener.dsh.core

import android.content.Context
import org.json.JSONObject

internal fun readPromptDefaults(context: Context, asset: String): JSONObject =
    context.assets.open(asset).bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
