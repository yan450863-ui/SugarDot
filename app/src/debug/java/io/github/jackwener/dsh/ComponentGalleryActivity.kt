package io.github.jackwener.dsh

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.state.ToggleableState
import ui.feice.mochi.basic.MochiTriStateCheckbox
import ui.feice.mochi.basic.MochiCheckboxDefaults
import io.github.jackwener.dsh.core.data.Skin
import io.github.jackwener.dsh.core.data.ThemeMode
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.feature.conversation.rememberHomeMotion
import io.github.jackwener.dsh.feature.settings.*

/** Debug-only sandbox. Never reads user settings or dispatches a real action. */
class ComponentGalleryActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { ComponentGallery() }
    }
}

@Preview(widthDp = 390, heightDp = 844, locale = "zh-rCN")
@Composable
private fun GalleryPreview() = ComponentGallery()

@Composable
internal fun ComponentGallery(
    startDark: Boolean = false,
    scroll: Boolean = true,
    content: @Composable ColumnScope.() -> Unit = { GallerySamples() },
) {
    var mode by rememberSaveable { mutableStateOf(if (startDark) ThemeMode.Dark else ThemeMode.Light) }
    val skin = remember(mode) { Skin(mode = mode) }
    val colors = remember(skin) { skin.palette(if (skin.mode == ThemeMode.Dark) NightSugar else SettingsDsh) }
    CompositionLocalProvider(LocalSkin provides skin, LocalDshColors provides colors,
        LocalSugarSettings provides true, LocalMotion provides rememberHomeMotion()) {
        MaterialTheme(colorScheme = schemeOf(colors)) {
            FeedbackHost {
                val feedback = rememberFeedback()
                Column(Modifier.fillMaxSize().background(colors.bgBase).safeDrawingPadding().imePadding()) {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("组件库", Modifier.weight(1f), style = DshType.xl24, color = colors.labelPrimary)
                        DayNightChoice(LocalMotion.current) { next, label ->
                            mode = next
                            feedback.show(label)
                        }
                    }
                    Column(Modifier.fillMaxWidth()
                        .then(if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                        .padding(start = 16.dp, end = 16.dp, bottom = 24.dp), content = content)
                }
            }
        }
    }
}

@Composable
private fun GallerySamples() {
    val feedback = rememberFeedback()
    var reset by remember { mutableIntStateOf(0) }
    key(reset) { GalleryControls { reset++ } }
    CoreTiles { feedback.show(it.name) }
}

@Composable
private fun GalleryControls(reset: () -> Unit) {
    var enabled by rememberSaveable { mutableStateOf(true) }
    var steer by rememberSaveable { mutableStateOf(false) }
    var chart by rememberSaveable { mutableStateOf(false) }
    var period by rememberSaveable { mutableIntStateOf(1) }
    var mode by rememberSaveable { mutableIntStateOf(0) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var show by rememberSaveable { mutableStateOf(false) }
    val c = Dsh.colors
    val host = LocalFeedback.current
    @Composable fun Label(text: String) = Text(text, Modifier.padding(start = 4.dp, top = 14.dp, bottom = 7.dp),
        style = DshType.xs13m, color = c.labelSecondary)
    Label("开关与反馈")
    SettingsCard {
        SettingsRow("允许切换", trailing = { DSwitch(enabled, { enabled = it }) })
        BusySwitch(steer) { steer = it }
        var selected by remember { mutableStateOf(ToggleableState.Indeterminate) }
        SettingsRow("全选", trailing = {
            MochiTriStateCheckbox(selected, { selected = when (selected) {
                ToggleableState.Off -> ToggleableState.Indeterminate
                ToggleableState.Indeterminate -> ToggleableState.On
                ToggleableState.On -> ToggleableState.Off
            } }, colors = MochiCheckboxDefaults.colors(c.selectionAccent, c.onSelectionAccent, c.labelTertiary))
        })
        var first by remember { mutableStateOf(true) }
        SettingsRow("单选", trailing = {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                DRadioButton(first, { first = true })
                DRadioButton(!first, { first = false })
            }
        })
        var progress by remember { mutableFloatStateOf(.6f) }
        SettingsRow("滑块", trailing = { DSlider(progress, { progress = it }, Modifier.width(170.dp)) })
    }
    Label("分段与图表")
    SettingsCard {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            CapabilityChoices(listOf("模型决定", "强制指定"), mode, enabled, Modifier.fillMaxWidth()) { mode = it }
            UsageTabs(listOf("今天", "本周", "本月", "全部时间"), period, listOf(1f,1f,1f,1.6f)) { period = it }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (chart) "折线图" else "柱状图", Modifier.weight(1f), color = c.labelPrimary, style = DshType.s14m)
                ChartChoice(chart) { chart = it }
            }
        }
    }
    Label("标签与输入")
    ChoiceStrip(listOf("经验", "学习"), tab, Modifier.fillMaxWidth(), tabs = true) { tab = it }
    Spacer(Modifier.height(10.dp))
    SettingsSearch(query) { query = it }
    Spacer(Modifier.height(12.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        DButton("重置", reset, Modifier.weight(1f), variant = BtnVariant.Outline)
        DButton("打开面板", { show = true }, Modifier.weight(1.5f))
    }
    Label("顶部提示")
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        DButton("操作成功", { host?.show("经验已更新") }, Modifier.weight(1f), variant = BtnVariant.Outline)
        DButton("操作失败", { host?.show("保存失败，请重试", error = true) }, Modifier.weight(1f), variant = BtnVariant.Outline)
    }
    if (show) CapabilitySheet({ show = false }) { body ->
        Column(body.verticalScroll(rememberScrollState()).padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("面板预览", style = DshType.l20, color = c.labelPrimary)
            DInput(query, { query = it }, Modifier.fillMaxWidth(), placeholder = "输入内容")
            val sheetFeedback = rememberFeedback()
            DButton("预览提示", { sheetFeedback.show("输入内容已保留") }, Modifier.fillMaxWidth(), variant = BtnVariant.Outline)
            DButton("完成", { show = false; host?.show("已收起") }, Modifier.fillMaxWidth())
        }
    }
}
