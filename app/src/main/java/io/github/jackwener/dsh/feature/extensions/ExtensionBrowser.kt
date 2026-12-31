package io.github.jackwener.dsh.feature.extensions

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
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

internal val MarketBlue = Color(0xFF245ADE)
internal val MarketInk = Color(0xFF172137)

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
    val updates = remember(installed, market.revision) {
        installed.mapNotNull { (name, plugin) ->
            vm.market.entry(MarketIndex.DEFAULT_URL, name)?.takeIf { MarketInstall.isUpdate(it, plugin) }?.let { name to it }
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
    ExtensionTabs(tab, updateCount) { focus.clearFocus(); vm.tab.value = it }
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
        MarketRows(vm, market, installed, updates, marketPosition, open, reset = ::reset) { category ->
            focus.clearFocus()
            vm.market.selectCategory(category)
            moveTop(marketPosition)
        }
    } else {
        if (checking) {
            val busy = market.loading || readingInstalled || gatewayState.busy
            val failed = gatewayState.error != null || market.errors.isNotEmpty() || installedError != null || list == null
            Notice(when {
                busy -> "正在核对已安装插件版本…"
                failed -> "检查未完成，请检查网络和引擎状态后重试。"
                updateCount == 0 -> "已核对插件版本，暂无更新。"
                else -> "有 $updateCount 个插件可以更新。"
            }, if (!busy && failed) Tone.Warn else Tone.Info, busy = busy) {
                if (!busy) IconBtn(R.drawable.dsw_close_outline, { vm.checkingMarket.value = false }, contentDescription = "关闭提示")
            }
        }
        ExtensionCategories(listOf("全部", "插件", "技能", "可更新"), localCategory) {
            focus.clearFocus()
            vm.checkingMarket.value = false
            localCategory = it
            moveTop(localPosition)
        }
        if (localCategory == "全部" || localCategory == "技能") SoftwareSkillBookEntry()
        if (BuildConfig.HAS_MAGPIE) RequestPluginDialogs(vm.requests)
        PluginDialogs(gateway, gatewayState, selected) { selected = null }
        InstalledRows(vm, open, localQuery, localCategory, enabledOnly, updates, localPosition,
            extra, gatewayState.busy, { selected = it }, gateway::updatePlugin)
    }
}

@Composable
private fun MarketRows(
    vm: ExtensionsViewModel, market: MarketState.State, installed: Map<String, ExtPlugin>,
    updates: Map<String, MarketEntry>, position: LazyListState, open: (Route) -> Unit,
    reset: () -> Unit, select: (String) -> Unit,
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
        if (market.query.isBlank() && market.category == MarketDiscovery.ALL && covers.isNotEmpty() && !market.sortByName) {
            item("highlights") { Highlights(covers, ::detail) }
        }
        item("categories") { ExtensionCategories(market.categories, market.category, select) }
        if (market.errors.isNotEmpty()) item("offline") {
            Notice(if (market.catalogSize > 0) "目录更新失败，正在显示本地目录。" else "暂时无法读取 DSH 市场。", Tone.Warn) {
                DButton("重试", { vm.market.load(refresh = true) }, size = BtnSize.Sm)
            }
            Spacer(Modifier.height(10.dp))
        }
        if (market.entries.isEmpty()) item("empty") {
            val recommended = market.category == MarketDiscovery.RECOMMENDED
            val busy = market.searching || market.loading || !market.initialized
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Dsh.colors.bgLayer1)
                .padding(horizontal = 18.dp, vertical = 32.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (busy) Spinner(20.dp, MarketBlue) else DIcon(if (recommended) R.drawable.dsw_sparkle else R.drawable.dsw_search_outline,
                    size = 24.dp, tint = MarketBlue)
                Text(when {
                    busy -> if (market.query.isBlank()) "正在读取目录" else "正在搜索"
                    recommended && market.query.isBlank() && !market.hideInstalled -> "暂无已验证的推荐扩展"
                    else -> "没有找到匹配的扩展"
                }, style = DshType.base16m, color = Dsh.colors.labelPrimary)
                if (!busy && recommended) Text("这里只展示糖点团队在安卓上验证过的版本。", style = DshType.xs13, color = Dsh.colors.labelSecondary)
                if (!busy && (market.category != MarketDiscovery.ALL || market.query.isNotEmpty() || market.hideInstalled)) {
                    DButton("查看全部", reset, variant = BtnVariant.Outline, size = BtnSize.Sm)
                }
            }
        }
        items(market.entries.size, key = { "plugin/" + market.entries[it].second.name }, contentType = { "plugin" }) { i ->
            val entry = market.entries[i].second
            val plugin = installed[entry.name]
            val update = entry.name in updates
            val last = i == market.entries.lastIndex
            MarketRow(entry, i == 0, last, plugin != null, update, { detail(entry) }) {
                if (plugin != null && !update) detail(entry) else vm.install.startMarket(entry, plugin)
            }
        }
        if (market.hasMore) item("more") {
            LaunchedEffect(market.entries.size) { vm.market.loadMore() }
            Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) { Spinner() }
        }
    }
}

@Composable
private fun MarketRow(entry: MarketEntry, first: Boolean, last: Boolean, installed: Boolean, update: Boolean,
                      detail: () -> Unit, action: () -> Unit) {
    val top = if (first) 20.dp else 0.dp
    val bottom = if (last) 20.dp else 0.dp
    val category = MarketDiscovery.category(entry)
    val version = entry.installVersion
    val unavailable = version == null || MarketInstall.blocked(entry) != null
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(top, top, bottom, bottom)).background(Dsh.colors.bgLayer1)) {
        Row(Modifier.fillMaxWidth().pressable(detail, onClickLabel = "查看扩展详情")
            .padding(start = 14.dp, end = 10.dp, top = 13.dp, bottom = 13.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
            Image(painterResource(extensionIcon(entry.name, category)), null, Modifier.size(46.dp).clip(RoundedCornerShape(14.dp)))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(MarketDiscovery.title(entry), style = DshType.base16m, color = MarketInk, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(MarketDiscovery.description(entry).ifBlank { listOfNotNull(category, entry.author).joinToString(" · ") },
                    style = DshType.xs13, color = Dsh.colors.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            val active = update && !unavailable
            Box(Modifier.clip(CircleShape).pressable(if (unavailable) detail else action, CircleShape, onClickLabel =
                if (unavailable) "查看扩展详情" else if (update) "更新扩展" else "安装扩展")
                .padding(4.dp).clip(CircleShape).background(when {
                    active -> MarketBlue
                    installed || unavailable -> Dsh.colors.bgBase
                    else -> Dsh.colors.selector
                }).widthIn(min = 62.dp).heightIn(min = 32.dp).padding(horizontal = 9.dp, vertical = 5.dp), contentAlignment = Alignment.Center) {
                Text(when { active -> "更新"; installed -> "已安装"; unavailable -> "不可用"; else -> "安装" },
                    style = DshType.xs13m, color = when { active -> Color.White; installed || unavailable -> Dsh.colors.labelSecondary; else -> MarketBlue })
            }
        }
        if (!last) HorizontalDivider(Modifier.padding(start = 71.dp, end = 14.dp), .5.dp, Dsh.colors.borderL2)
    }
}

private data class Highlight(val name: String, val label: String, val image: Int, val start: Color, val end: Color)
private val highlights = listOf(
    Highlight("@yunmiao/studymate", "学习与成长", R.drawable.ext_cover_0, Color(0xFFDDE8FF), Color(0xFFC8D6FF)),
    Highlight("last30days-skill-cn", "热点研究", R.drawable.ext_cover_1, Color(0xFFFFEBDC), Color(0xFFFFD7C2)),
    Highlight("dsh-media-desk", "内容创作", R.drawable.ext_cover_2, Color(0xFFEAE2FF), Color(0xFFDCD3FF)),
)

@Composable
private fun Highlights(covers: List<Pair<Highlight, MarketEntry>>, open: (MarketEntry) -> Unit) {
    val state = rememberPagerState { covers.size }
    Box(Modifier.fillMaxWidth().padding(top = 13.dp, bottom = 6.dp).clip(RoundedCornerShape(22.dp))) {
        HorizontalPager(state, key = { covers[it].first.name }) { index ->
            val (cover, entry) = covers[index]
            Box(Modifier.fillMaxWidth().heightIn(min = 148.dp).background(Brush.linearGradient(listOf(cover.start, cover.end)))
                .pressable({ open(entry) }, RoundedCornerShape(22.dp), onClickLabel = "查看${cover.label}")) {
                Image(painterResource(cover.image), null, Modifier.align(Alignment.CenterEnd).fillMaxWidth(.45f).height(144.dp))
                Column(Modifier.fillMaxWidth(.62f).padding(start = 18.dp, top = 17.dp, bottom = 17.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        DIcon(R.drawable.dsw_sparkle, size = 14.dp, tint = MarketBlue)
                        Text(cover.label, style = DshType.xxs12m, color = MarketBlue)
                    }
                    Text(MarketDiscovery.title(entry), Modifier.padding(top = 5.dp), style = DshType.xl24, fontWeight = FontWeight.Bold,
                        color = MarketInk, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(MarketDiscovery.description(entry), style = DshType.xs13, color = Color(0xFF394D74), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("查看详情 →", Modifier.padding(top = 16.dp), style = DshType.xs13m, color = MarketBlue)
                }
            }
        }
        if (covers.size > 1) Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            repeat(covers.size) { i ->
                val selected = state.currentPage == i
                Box(Modifier.size(if (selected) 15.dp else 5.dp, 5.dp).clip(CircleShape).background(MarketInk.copy(alpha = if (selected) .65f else .2f)))
            }
        }
    }
}
