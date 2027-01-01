package io.github.jackwener.dsh.feature.update

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.jackwener.dsh.BuildConfig
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.update.UpdateManifest
import io.github.jackwener.dsh.feature.settings.releaseNotes

// A release absent from the APK can also be an older gap in its history.
internal fun releaseVersions(latest: String, online: Set<String>, bundled: Set<String>): List<String> =
    listOf(latest) + ((bundled + online) - latest).sortedByDescending { version ->
        // Compare numeric segments; keep the original order of legacy -linux builds.
        version.removePrefix("v").substringBefore('-').split('.').joinToString(".") { it.padStart(10, '0') }
    }

private data class Release(val version: String, val date: String?, val notes: String)

@Composable
internal fun ReleaseNotes(manifest: UpdateManifest?, c: UpdateColors) {
    val language = LocalConfiguration.current.locales[0].language
    val context = LocalContext.current
    val entries = remember(manifest, language) {
        val online = manifest?.changesSince(0, language).orEmpty().toMap()
        val dates = manifest?.earlierChanges.orEmpty().associate { it.versionName to it.publishedAt }
        val bundled = releaseNotes.associateBy { it.version }
        val versions = releaseVersions(manifest?.versionName ?: BuildConfig.VERSION_NAME, online.keys, bundled.keys)
        versions.map { version ->
            val local = bundled[version]
            val fallback = local?.let { context.getString(it.note) }
            val remote = online[version]
            // Keep the edited copy for legacy bullet lists. New structured notes come from the release.
            val notes = if (fallback?.startsWith("**") == true && remote?.startsWith("- ") == true) fallback
                else remote ?: fallback ?: context.getString(R.string.upd_no_notes)
            val published = if (version == manifest?.versionName) manifest.publishedAt else dates[version]
            val date = local?.date ?: published?.take(10)
            Release(version, date, notes)
        }
    }
    LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(top = 4.dp)) {
        itemsIndexed(entries, key = { _, entry -> entry.version }) { index, entry ->
            Column(Modifier.fillMaxWidth().padding(bottom = 7.dp)) {
                when (index) {
                    0 -> Spacer(Modifier.height(3.dp))
                    1 -> Row(Modifier.fillMaxWidth().padding(top = 17.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        HorizontalDivider(Modifier.weight(1f), color = c.rule)
                        Text(stringResource(R.string.upd_older_versions), color = c.muted, fontSize = 12.sp, lineHeight = 18.6.sp)
                        HorizontalDivider(Modifier.weight(1f), color = c.rule)
                    }
                    else -> {
                        HorizontalDivider(color = c.rule)
                        Spacer(Modifier.height(18.dp))
                    }
                }
                Row(Modifier.fillMaxWidth().padding(bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(entry.version, Modifier.weight(1f).alignByBaseline().semantics { heading() },
                        color = c.ink, fontWeight = FontWeight.Bold, fontSize = 19.sp, lineHeight = 29.45.sp)
                    entry.date?.let { Text(it, Modifier.alignByBaseline(), color = c.muted, fontSize = 12.5.sp) }
                }
                Column(verticalArrangement = Arrangement.spacedBy(15.dp)) {
                    remember(entry.notes) { releaseItems(entry.notes) }.forEach { (title, body) ->
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            if (title.isNotEmpty() && title.removePrefix("v") != entry.version) Text(title, Modifier.semantics { heading() },
                                color = c.ink, fontWeight = FontWeight.Bold, fontSize = 16.sp, lineHeight = 24.8.sp)
                            if (body.isNotEmpty()) Text(body, color = c.muted, fontSize = 14.sp, lineHeight = 21.7.sp)
                        }
                    }
                }
            }
        }
    }
}

// New notes use **title** followed by a paragraph. Keep older plain lists readable without bullets.
internal fun releaseItems(notes: String): List<Pair<String, String>> {
    val items = mutableListOf<Pair<String, String>>()
    var title = ""
    val body = mutableListOf<String>()
    fun flush() {
        if (title.isNotEmpty() || body.isNotEmpty()) items += title to body.joinToString("\n")
        title = ""
        body.clear()
    }
    for (line in notes.lineSequence().map { it.trim() }) {
        val text = line.removePrefix("- ").removePrefix("* ").removePrefix("• ")
        when {
            text.isEmpty() -> if (body.isNotEmpty()) flush()
            text.startsWith("#") || text.startsWith("**") && text.indexOf("**", 2) >= 0 -> {
                flush()
                val heading = text.trimStart('#', ' ')
                title = heading.removePrefix("**").substringBefore("**").trimEnd('：', ':')
                if (heading.startsWith("**")) {
                    val rest = heading.drop(2).substringAfter("**").trimStart('：', ':', ' ')
                    if (rest.isNotEmpty()) body += rest
                }
            }
            else -> {
                if (line != text && body.isNotEmpty()) flush()
                body += text
            }
        }
    }
    flush()
    return items
}
