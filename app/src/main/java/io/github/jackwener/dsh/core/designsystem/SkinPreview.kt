package io.github.jackwener.dsh.core.designsystem

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.Skin
import io.github.jackwener.dsh.feature.settings.CoreTiles
import io.github.jackwener.dsh.feature.settings.OverviewGroup
import io.github.jackwener.dsh.feature.settings.OverviewRow

internal data class SkinDraft(
    val skin: Skin, val saved: Skin? = null, val image: Bitmap? = null,
    val images: Map<String, Bitmap> = emptyMap(),
)

private enum class PreviewPage(val label: Int) {
    Chat(R.string.skin_chat), Home(R.string.skin_home), Settings(R.string.settings)
}

@Composable
internal fun SkinPreview(draft: SkinDraft, modifier: Modifier, editor: Boolean = false, settingsFirst: Boolean = false) {
    val skin = draft.skin
    var page by remember(settingsFirst) { mutableStateOf(if (settingsFirst) PreviewPage.Settings else PreviewPage.Chat) }
    var large by remember { mutableStateOf(false) }
    val dark = skin.mode.useDarkPalette(isSystemInDarkTheme())
    val chat = skin.palette(if (dark) NightSugar else SugarDsh)
    val settings = page == PreviewPage.Settings
    val colors = if (settings) skin.settingsPalette(chat) else chat
    Box(modifier.clip(skin.cardShape), contentAlignment = Alignment.TopCenter) {
        val ink = if (settings) {
            Box(Modifier.matchParentSize().background(colors.bgBase))
            WallInk(colors.labelPrimary, colors.labelPrimary)
        } else SkinBackdrop(skin, dark, draft.image, 720, Modifier.matchParentSize())
        CompositionLocalProvider(LocalWallInk provides ink, LocalDshColors provides colors, LocalSkin provides skin,
            LocalSkinImages provides skinImages(skin.images, draft.images), LocalSugarSettings provides settings, LocalThemeFont provides themeFont(skin.face)) {
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val controls = colors.copy(labelPrimary = ink.top, labelSecondary = ink.top)
                Box(Modifier.fillMaxWidth().padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
                    CompositionLocalProvider(LocalDshColors provides controls) {
                        ChoiceStrip(PreviewPage.entries.map { stringResource(it.label) }, page.ordinal,
                            Modifier.padding(horizontal = 48.dp).widthIn(max = 232.dp).fillMaxWidth(),
                            tabs = true) { page = PreviewPage.entries[it] }
                    }
                    IconBtn(if (large) R.drawable.dsw_close_outline else R.drawable.dsw_fullscreen_outline, { large = !large },
                        Modifier.align(Alignment.CenterEnd),
                        contentDescription = stringResource(if (large) R.string.skin_shrink else R.string.skin_expand),
                        size = 48.dp, iconSize = 18.dp, tint = controls.labelPrimary)
                }
                if (settings) {
                    SettingsPreview(large)
                    return@Column
                }
                if (large || !editor && (skin.headerFill.isNotEmpty() || skin.header != "capsule")) {
                    TitleCapsule(stringResource(R.string.app_name), Modifier.align(Alignment.CenterHorizontally)
                    .padding(horizontal = 12.dp).titleWidth(skin.header).height(32.dp), plain = skin.header == "plain")
                }
                if (large) Spacer(Modifier.height(110.dp))
                if (page == PreviewPage.Home) {
                    DIcon(R.drawable.sugar_mascot, Modifier.align(Alignment.CenterHorizontally), size = 96.dp, tint = Color.Unspecified)
                } else {
                    Column(Modifier.fillMaxWidth().padding(horizontal = skin.margin.dp),
                        verticalArrangement = Arrangement.spacedBy(skin.gap.dp)) {
                        Box(Modifier.align(skin.userAlignment).fillMaxWidth(if (skin.reading) 1f else skin.userWidth / 100f),
                            contentAlignment = if (skin.layout == "chat") Alignment.CenterEnd else Alignment.CenterStart) {
                            Text(stringResource(R.string.skin_hello), Modifier.userSurface(skin, colors), maxLines = 1,
                                style = skin.chatStyle(DshType.chatBody), color = skin.messageInk(true, skin.userFill(), colors))
                        }
                        if (skin.timeline) Text(stringResource(R.string.sugar_activity_tool),
                            Modifier.processIndent(true, false, ink.body), style = DshType.xs13, color = ink.body)
                        ReplySurface {
                            Text(stringResource(R.string.skin_reply), maxLines = 1,
                                style = skin.chatStyle(DshType.chatBody), color = Dsh.colors.labelPrimary)
                        }
                    }
                }
                if (large) Spacer(Modifier.height(110.dp))
                Box(Modifier.padding(horizontal = if (skin.input == "docked") 0.dp else 10.dp)) {
                    ComposerSurface {
                        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            SkinIcon("add", R.drawable.dsw_plus_outline, 18.dp, Dsh.colors.labelPrimary,
                                surface = skin.composerColor(colors))
                            Text(stringResource(R.string.skin_input), Modifier.weight(1f).padding(start = 8.dp), maxLines = 1,
                                color = Dsh.colors.labelSecondary, style = skin.chatStyle(DshType.chatInput))
                            Box(Modifier.size(30.dp).background(Dsh.colors.brandPrimary, androidx.compose.foundation.shape.CircleShape),
                                contentAlignment = Alignment.Center) {
                                SkinIcon("send", R.drawable.sugar_send_arrow, 18.dp, Dsh.colors.labelOnPrimary,
                                    surface = Dsh.colors.brandPrimary)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsPreview(large: Boolean) {
    Column(Modifier.padding(horizontal = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        CoreTiles(open = null)
        OverviewGroup {
            OverviewRow(stringResource(R.string.skin_title), R.drawable.sugar_palette, null)
            if (large) OverviewRow(stringResource(R.string.storage_title), R.drawable.dsw_data_outline, null)
        }
    }
}
