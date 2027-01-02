package io.github.jackwener.dsh.feature.extensions

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.engine.EngineState
import io.github.jackwener.dsh.core.extensions.*
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import io.github.jackwener.dsh.BuildConfig
import io.github.jackwener.dsh.feature.settings.MagpiePluginsViewModel
import io.github.jackwener.dsh.feature.settings.PluginDialogs
import io.github.jackwener.dsh.nav.MarketEntryRoute
import io.github.jackwener.dsh.nav.PluginRoute
import io.github.jackwener.dsh.nav.Route
import kotlinx.coroutines.launch

internal fun extensionIcon(name: String, category: String = ""): Int = when (name) {
    "@yunmiao/studymate" -> R.drawable.ext_book
    "huashu-design" -> R.drawable.ext_bloom
    "last30days-skill-cn" -> R.drawable.ext_pulse
    "dsh-openwrite" -> R.drawable.ext_pen
    "@xmanrui/dsh-im" -> R.drawable.ext_chat
    "dsh-media-desk" -> R.drawable.ext_media
    "answer-me-with-html", "brooks-lint" -> R.drawable.ext_code
    "dsh-guizang-design", "dsh-startup-screen" -> R.drawable.ext_layers
    "@ljwei-stak/dsh-model-route-bot" -> R.drawable.ext_network
    "billion-context" -> R.drawable.ext_arc
    "dsh-windows-mcp" -> R.drawable.ext_pc
    else -> when (category) {
        "模型", "记忆" -> R.drawable.ext_network
        "技能包", "技能" -> R.drawable.ext_book
        "会话", "通知" -> R.drawable.ext_chat
        "界面", "主题" -> R.drawable.ext_bloom
        "客户端" -> R.drawable.ext_pc
        "开发" -> R.drawable.ext_code
        "工作流" -> R.drawable.ext_layers
        "工具" -> R.drawable.ext_glass
        else -> R.drawable.ext_archive
    }
}

@Composable
internal fun ExtensionArtwork(@androidx.annotation.DrawableRes icon: Int) {
    Image(painterResource(icon), null, Modifier.size(46.dp).clip(RoundedCornerShape(14.dp)))
}

@Composable
internal fun ExtensionBrowser(vm: ExtensionsViewModel, open: (Route) -> Unit) {
    val market by vm.market.state.collectAsStateWithLifecycle()
    val list by vm.store.list.collectAsStateWithLifecycle()
    val engine by vm.engineState.collectAsStateWithLifecycle()
    val tab by vm.tab.collectAsStateWithLifecycle()
    val fileError by vm.fileError.collectAsStateWithLifecycle()
    val checking by vm.checkingMarket.collectAsStateWithLifecycle()
    val readingInstalled by vm.store.loading.collectAsStateWithLifecycle()
    val installedError by vm.store.loadError.collectAsStateWithLifecycle()
    val installed = remember(list) { list?.plugins.orEmpty().associateBy { it.name } }
    val updates = remember(installed, market.revision, market.checked) {
        installed.mapNotNull { (name, plugin) ->
            (market.checked[name] ?: vm.market.entry(MarketIndex.DEFAULT_URL, name))?.takeIf { MarketInstall.isUpdate(it, plugin) }?.let { name to it }
        }.toMap()
    }
    LaunchedEffect(installed) { vm.market.setInstalled(installed.keys) }
    LaunchedEffect(tab, engine, installed) {
        if (tab == 1 && engine == EngineState.Ready) vm.skills.load()
    }
    val marketPosition = rememberLazyListState()
    val localPosition = rememberLazyListState()
    var localQuery by rememberSaveable { mutableStateOf("") }
    var localCategory by rememberSaveable { mutableStateOf("全部") }
    var enabledOnly by rememberSaveable { mutableStateOf(false) }
    var showFilters by rememberSaveable { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(checking) {
        if (checking) {
            localQuery = ""
            localCategory = "可更新"
            enabledOnly = false
            localPosition.scrollToItem(0)
        }
    }
    fun moveTop(state: LazyListState) { scope.launch { state.scrollToItem(0) } }
    fun reset() {
        if (tab == 0) {
            vm.market.resetFilters()
            moveTop(marketPosition)
        } else {
            localQuery = ""
            localCategory = "全部"
            enabledOnly = false
            moveTop(localPosition)
        }
    }
    val gateway: MagpiePluginsViewModel = hiltViewModel()
    val gatewayState by gateway.state.collectAsStateWithLifecycle()
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(tab, checking, engine) {
        if (BuildConfig.HAS_MAGPIE && tab == 1 && engine == EngineState.Ready) {
            gateway.refresh()
            vm.requests.refresh()
        }
    }
    val extra = gatewayState.entries.orEmpty().filterNot { it.id in installed }
    val updateCount = updates.size + extra.count { it.update != null }
    val waitingForGateway = BuildConfig.HAS_MAGPIE && gatewayState.entries == null && gatewayState.error == null && engine == EngineState.Ready
    ExtensionTabs(tab, updateCount) {
        focus.clearFocus()
        if (it != tab) vm.checkingMarket.value = false
        vm.tab.value = it
    }
    ExtensionSearch(tab, if (tab == 0) market.query else localQuery,
        if (tab == 0) market.hideInstalled || market.sortByName else enabledOnly,
        filter = { focus.clearFocus(); showFilters = true }) { value ->
        if (tab == 0) { vm.market.query(value); moveTop(marketPosition) }
        else { localQuery = value; moveTop(localPosition) }
    }
    if (showFilters) ExtensionFilters(tab, market, enabledOnly,
        onDismiss = { showFilters = false }, onReset = { reset(); showFilters = false },
        onApply = { first, sort ->
            if (tab == 0) { vm.market.setFilters(first, sort); moveTop(marketPosition) }
            else { enabledOnly = first; moveTop(localPosition) }
            showFilters = false
        })
    fileError?.let { error -> Notice(error, Tone.Error) {
        IconBtn(R.drawable.dsw_close_outline, { vm.fileError.value = null }, contentDescription = "关闭提示")
    } }
    EngineGate(vm)
    StatusBanners(vm)
    KeepAliveHint(vm)
    if (tab == 0) {
        MarketRows(vm, market, installed, updates, marketPosition, open, list?.dshVersion, reset = ::reset) { category ->
            focus.clearFocus()
            vm.market.selectCategory(category)
            moveTop(marketPosition)
        }
    } else {
        val busy = market.loading || readingInstalled || gatewayState.busy || waitingForGateway
        if (checking) {
            val failed = gatewayState.error != null || market.errors.isNotEmpty() || installedError != null || list == null ||
                BuildConfig.HAS_MAGPIE && engine != EngineState.Ready
            Notice(when {
                busy -> "正在核对已安装插件版本…"
                failed -> "检查未完成，请检查网络和引擎状态后重试。"
                updateCount == 0 -> "已核对插件版本，暂无更新。"
                else -> stringResource(R.string.ext_updates_title, updateCount)
            }, if (!busy && failed) Tone.Warn else Tone.Info, busy = busy) {
                if (!busy) IconBtn(R.drawable.dsw_close_outline, { vm.checkingMarket.value = false }, contentDescription = "关闭提示")
            }
        } else if (localCategory == "可更新") {
            if (busy) Notice("正在核对已安装插件版本…", Tone.Info, busy = true)
            else if (market.errors.isNotEmpty()) Notice("暂时无法读取 DSH 市场。", Tone.Warn) {
                DButton(stringResource(R.string.retry), { vm.market.load(refresh = true) }, size = BtnSize.Sm)
            }
        }
        ExtensionCategories(listOf("全部", "插件", "技能", "可更新"), localCategory) {
            focus.clearFocus()
            vm.checkingMarket.value = false
            localCategory = it
            moveTop(localPosition)
        }
        if (BuildConfig.HAS_MAGPIE) RequestPluginDialogs(vm.requests)
        PluginDialogs(gateway, gatewayState, selected) { selected = null }
        val showEmpty = localCategory == "技能" || installedError == null && gatewayState.error == null && !readingInstalled &&
            (localCategory != "可更新" || !busy && market.errors.isEmpty() && (!checking || localQuery.isNotBlank() || enabledOnly))
        InstalledRows(vm, open, localQuery, localCategory, enabledOnly, updates, localPosition,
            extra, gatewayState.busy || waitingForGateway, showEmpty, { selected = it }, gateway::updatePlugin)
    }
}

@Composable
private fun MarketRows(
    vm: ExtensionsViewModel, market: MarketState.State, installed: Map<String, ExtPlugin>,
    updates: Map<String, MarketEntry>, position: LazyListState, open: (Route) -> Unit,
    engineVersion: String?, reset: () -> Unit, select: (String) -> Unit,
) {
    val covers = remember(market.revision, market.hideInstalled, installed) {
        highlights.mapNotNull { cover ->
            val entry = vm.market.entry(MarketIndex.DEFAULT_URL, cover.name) ?: return@mapNotNull null
            if (market.hideInstalled && cover.name in installed) null else cover to entry
        }
    }
    fun detail(entry: MarketEntry) {
        open(if (entry.name in installed) PluginRoute(entry.name) else MarketEntryRoute(MarketIndex.DEFAULT_URL, entry.name))
    }
    LazyColumn(Modifier.fillMaxSize(), state = position, contentPadding = PaddingValues(bottom = 24.dp)) {
        item("categories") { ExtensionCategories(market.categories, market.category, select) }
        if (market.query.isBlank() && market.category == MarketDiscovery.ALL && covers.isNotEmpty() && !market.sortByName) {
            item("highlights") { Highlights(covers, ::detail) }
        }
        if (market.errors.isNotEmpty()) item("offline") {
            Notice(if (market.catalogSize > 0) "目录更新失败，正在显示本地目录。" else "暂时无法读取 DSH 市场。", Tone.Warn) {
                DButton(stringResource(R.string.retry), { vm.market.load(refresh = true) }, size = BtnSize.Sm)
            }
            Spacer(Modifier.height(10.dp))
        }
        if (market.entries.isEmpty() && (market.errors.isEmpty() || market.catalogSize > 0)) item("empty") {
            val recommended = market.category == MarketDiscovery.RECOMMENDED
            val busy = market.searching || market.loading || !market.initialized
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Dsh.colors.bgLayer1)
                .padding(horizontal = 18.dp, vertical = 32.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (busy) Spinner(20.dp, Dsh.colors.actionInk) else DIcon(if (recommended) R.drawable.dsw_sparkle else R.drawable.dsw_search_outline,
                    size = 24.dp, tint = Dsh.colors.actionInk)
                Text(when {
                    busy -> if (market.query.isBlank()) "正在读取目录" else "正在搜索"
                    recommended && market.query.isBlank() && !market.hideInstalled -> "暂无已验证的推荐扩展"
                    else -> "没有找到匹配的扩展"
                }, style = DshType.base16m, color = Dsh.colors.labelPrimary)
                if (!busy && (market.category != MarketDiscovery.ALL || market.query.isNotEmpty() || market.hideInstalled)) {
                    DButton("查看全部", reset, variant = BtnVariant.Outline, size = BtnSize.Sm)
                }
            }
        }
        items(market.entries.size, key = { "plugin/" + market.entries[it].second.name }, contentType = { "plugin" }) { i ->
            val raw = market.entries[i].second
            LaunchedEffect(raw.name, market.revision) { vm.market.check(raw.name) }
            val checked = market.checked[raw.name]
            val entry = checked?.let { src ->
                MarketInstall.compatibleVersion(src)?.let { MarketInstall.forVersion(src, it) }
            } ?: checked ?: raw
            val plugin = installed[entry.name]
            val update = entry.name in updates
            val allIncompatible = checked != null && checked.versions.isNotEmpty() &&
                checked.versions.all { it.compatibility?.compatible == false }
            val last = i == market.entries.lastIndex
            MarketRow(entry, i == 0, last, plugin != null, update, allIncompatible, engineVersion, { detail(raw) }) {
                vm.install.startMarket(entry, plugin)
            }
        }
        if (market.hasMore) item("more") {
            LaunchedEffect(market.entries.size) { vm.market.loadMore() }
            Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) { Spinner() }
        }
    }
}

@Composable
internal fun CopyMarketButton(entry: MarketEntry, engineVersion: String?) {
    val context = LocalContext.current
    val card = MarketCard.from(entry, MarketDiscovery.title(entry), engineVersion) ?: return
    DButton(stringResource(R.string.ext_ai_adapt), { copyWithFeedback(context, card.text()) }, variant = BtnVariant.Outline, size = BtnSize.Sm)
}

@Composable
private fun MarketRow(entry: MarketEntry, first: Boolean, last: Boolean, installed: Boolean, update: Boolean, incompatible: Boolean, engineVersion: String?,
                      detail: () -> Unit, action: () -> Unit) {
    val top = if (first) 20.dp else 0.dp
    val bottom = if (last) 20.dp else 0.dp
    val category = MarketDiscovery.category(entry)
    val version = entry.installVersion
    val unavailable = version == null || incompatible || MarketInstall.blocked(entry) != null
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(top, top, bottom, bottom)).background(Dsh.colors.bgLayer1)) {
        Row(Modifier.fillMaxWidth().pressable(detail, onClickLabel = "查看扩展详情")
            .padding(start = 14.dp, end = 10.dp, top = 13.dp, bottom = 13.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
            ExtensionArtwork(extensionIcon(entry.name, category))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(MarketDiscovery.title(entry), style = DshType.base16m, color = Dsh.colors.labelPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(if (incompatible) stringResource(R.string.ext_status_incompatible) else MarketDiscovery.description(entry).ifBlank { listOfNotNull(category, entry.author).joinToString(" · ") },
                    style = DshType.xs13, color = if (incompatible) Dsh.colors.warnLabel else Dsh.colors.labelSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            when {
                update && !unavailable -> DButton(stringResource(R.string.upd_update), action, size = BtnSize.Sm)
                !installed && unavailable && MarketInstall.pin(entry) != null -> CopyMarketButton(entry, engineVersion)
                installed || unavailable -> Text(stringResource(if (installed) R.string.ext_installed_tag else R.string.fr_state_unavailable),
                    style = DshType.xs13m, color = if (installed) Dsh.colors.positiveInk else Dsh.colors.labelSecondary)
                else -> DButton(stringResource(R.string.ext_install), action, variant = BtnVariant.Outline, size = BtnSize.Sm)
            }
        }
        if (!last) HorizontalDivider(Modifier.padding(start = 71.dp, end = 14.dp), .5.dp, Dsh.colors.borderL2)
    }
}

private val MarketBlue = Color(0xFF245ADE)
private val MarketInk = Color(0xFF172137)
private data class Highlight(val name: String, val label: String, val image: Int, val start: Color, val end: Color, val night: Color)
private val highlights = listOf(
    Highlight("@yunmiao/studymate", "学习与成长", R.drawable.ext_cover_0, Color(0xFFDDE8FF), Color(0xFFC8D6FF), Color(0xFF263853)),
    Highlight("last30days-skill-cn", "热点研究", R.drawable.ext_cover_1, Color(0xFFFFEBDC), Color(0xFFFFD7C2), Color(0xFF43302C)),
    Highlight("dsh-media-desk", "内容创作", R.drawable.ext_cover_2, Color(0xFFEAE2FF), Color(0xFFDCD3FF), Color(0xFF352F50)),
)

@Composable
private fun Highlights(covers: List<Pair<Highlight, MarketEntry>>, open: (MarketEntry) -> Unit) {
    val c = Dsh.colors
    val ink = if (c.isDark) c.labelPrimary else MarketInk
    val blue = if (c.isDark) c.selectionAccent else MarketBlue
    val state = rememberPagerState { covers.size }
    Box(Modifier.fillMaxWidth().padding(bottom = 10.dp).clip(RoundedCornerShape(22.dp))) {
        HorizontalPager(state, key = { covers[it].first.name }) { index ->
            val (cover, entry) = covers[index]
            val stops = if (c.isDark) listOf(cover.night, c.bgLayer1) else listOf(cover.start, cover.end)
            Box(Modifier.fillMaxWidth().heightIn(min = 148.dp).background(Brush.linearGradient(stops))
                .pressable({ open(entry) }, RoundedCornerShape(22.dp), onClickLabel = "查看${cover.label}")) {
                Image(painterResource(cover.image), null, Modifier.align(Alignment.CenterEnd).fillMaxWidth(.45f).height(144.dp), alpha = if (c.isDark) .78f else 1f)
                Column(Modifier.fillMaxWidth(.62f).padding(start = 18.dp, top = 17.dp, bottom = 17.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        DIcon(R.drawable.dsw_sparkle, size = 14.dp, tint = blue)
                        Text(cover.label, style = DshType.xxs12m, color = blue)
                    }
                    Text(MarketDiscovery.title(entry), Modifier.padding(top = 5.dp), style = DshType.xl24, fontWeight = FontWeight.Bold,
                        color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(MarketDiscovery.description(entry), style = DshType.xs13, color = if (c.isDark) c.labelSecondary else Color(0xFF394D74), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    DIcon(R.drawable.dsw_chevron_right_outline, Modifier.padding(top = 16.dp), size = 18.dp, tint = blue)
                }
            }
        }
        if (covers.size > 1) Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            repeat(covers.size) { i ->
                val selected = state.currentPage == i
                Box(Modifier.size(if (selected) 15.dp else 5.dp, 5.dp).clip(CircleShape).background(ink.copy(alpha = if (selected) .65f else .2f)))
            }
        }
    }
}
