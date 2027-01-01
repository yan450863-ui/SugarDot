package io.github.jackwener.dsh.nav

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.navigation
import androidx.navigation.toRoute
import io.github.jackwener.dsh.BuildConfig
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.LocalSugarSettings
import io.github.jackwener.dsh.feature.account.LocalAccount
import io.github.jackwener.dsh.feature.account.PlatformWebScreen
import io.github.jackwener.dsh.feature.automation.AutomationScreen
import io.github.jackwener.dsh.feature.automation.RuleDetailScreen
import io.github.jackwener.dsh.feature.conversation.HomeScreen
import io.github.jackwener.dsh.feature.conversation.HomeViewModel
import io.github.jackwener.dsh.feature.extensions.ExtensionsSubPage
import io.github.jackwener.dsh.feature.extensions.SoftwareSkillBookPage
import io.github.jackwener.dsh.feature.extensions.extensionsPageTitle
import io.github.jackwener.dsh.feature.settings.AppNotesScreen
import io.github.jackwener.dsh.feature.settings.CHATGPT_ACCOUNTS_ROUTE
import io.github.jackwener.dsh.feature.settings.ChatGptAccountsScreen
import io.github.jackwener.dsh.feature.settings.MagpiePage
import io.github.jackwener.dsh.feature.settings.NotificationAppsScreen
import io.github.jackwener.dsh.feature.settings.SetupStart
import io.github.jackwener.dsh.feature.settings.SetupModel
import io.github.jackwener.dsh.feature.settings.SetupPermissions
import io.github.jackwener.dsh.feature.settings.SetupEnhancements
import io.github.jackwener.dsh.feature.settings.SetupViewModel
import io.github.jackwener.dsh.feature.settings.ProviderScreen
import io.github.jackwener.dsh.feature.settings.SettingsIndexScreen
import io.github.jackwener.dsh.feature.settings.SettingsPage
import io.github.jackwener.dsh.feature.settings.SettingsSection
import io.github.jackwener.dsh.feature.settings.SettingsSectionScreen

/**
 * Every page of the app as a destination; home is the fixed start. Pages get Back
 * (`nav.up(entry)`, the same popBackStack system Back does) and `open` (a plain navigate one level
 * deeper). [home] is the activity-scoped conversation ViewModel.
 */
private inline fun <reified T : Any> NavGraphBuilder.setupDestination(
    crossinline page: @Composable (NavBackStackEntry) -> Unit,
) {
    composable<T>(enterTransition = { androidx.compose.animation.EnterTransition.None },
        exitTransition = { androidx.compose.animation.ExitTransition.None }) { page(it) }
}

fun NavGraphBuilder.dshGraph(nav: NavHostController, home: () -> HomeViewModel) {
    val open: (Route) -> Unit = { nav.navigate(it) }
    composable<HomeRoute> { entry ->
        HomeScreen(home(), onRemoteHost = { id ->
            if (nav.currentBackStackEntry == entry) nav.navigate(RemoteHostRoute(id)) { launchSingleTop = true }
        }, onSettings = { nav.openHomeShortcut(it) }, onAutomation = { nav.navigate(AutomationRoute) })
    }
    setupDestination<OnboardingRoute> { entry ->
        SetupStart(hiltViewModel(), onChoose = { if (nav.currentBackStackEntry == entry) nav.openSetupModel(it) },
            finish = { nav.finishOnboarding() })
    }
    setupDestination<OnboardingModelRoute> { entry ->
        val root = remember(entry) { nav.getBackStackEntry<OnboardingRoute>() }
        SetupModel(hiltViewModel<SetupViewModel>(root), entry.toRoute<OnboardingModelRoute>().service,
            back = { nav.up(entry) }, permissions = {
                if (nav.currentBackStackEntry == entry) nav.navigate(OnboardingAccessRoute) { launchSingleTop = true }
            }, finish = { nav.finishOnboarding() })
    }
    setupDestination<OnboardingAccessRoute> { entry ->
        val root = remember(entry) { nav.getBackStackEntry<OnboardingRoute>() }
        SetupPermissions(hiltViewModel<SetupViewModel>(root), home().id, back = { nav.up(entry) },
            next = { if (nav.currentBackStackEntry == entry) nav.navigate(OnboardingEnhancementsRoute) { launchSingleTop = true } },
            finish = { home().newSession("你有什么能力"); nav.finishOnboarding() })
    }
    setupDestination<OnboardingEnhancementsRoute> { entry ->
        val root = remember(entry) { nav.getBackStackEntry<OnboardingRoute>() }
        SetupEnhancements(hiltViewModel<SetupViewModel>(root), home().id,
            back = { nav.up(entry) },
            finish = { home().newSession("你有什么能力"); nav.finishOnboarding() })
    }
    composable<PlatformWebRoute> {
        val account = LocalAccount.current
        val page = account?.page?.collectAsStateWithLifecycle()?.value
        // Between closing and the pop (MainActivity): a blank page, not a flash of the page below.
        if (account != null && page != null) PlatformWebScreen(page, account) else Box(Modifier.fillMaxSize().background(Dsh.colors.bgBase))
    }
    composable<AutomationRoute> { e ->
        CompositionLocalProvider(LocalSugarSettings provides true) {
            AutomationScreen(onBack = { nav.up(e) }, onNew = { prefill -> home().newSession(prefill); nav.toHome() }, onOpenRule = { open(RuleRoute(it.toString())) })
        }
    }
    composable<RuleRoute> { e ->
        CompositionLocalProvider(LocalSugarSettings provides true) {
            RuleDetailScreen(onBack = { nav.up(e) }, onOpenSession = { sid -> home().open(sid); nav.toHome() })
        }
    }
    navigation<SettingsGraph>(startDestination = SettingsRoute) {
        composable<SettingsRoute> { e -> InSettings(nav, e) { SettingsIndexScreen(home = home(), onBack = { nav.up(e) }, open = open) } }
        composable<SectionRoute> { e ->
            val route = e.toRoute<SectionRoute>()
            val section = SettingsSection.of(route.section)
            InSettings(nav, e) { top -> if (section != null) SettingsSectionScreen(section, home(), onBack = { nav.up(e) },
                open = { nav.openFromSection(e, section, it) }, onTop = top, function = route.function, target = route.target, panel = route.panel) }
        }
        composable<ProviderRoute> { e ->
            val route = e.toRoute<ProviderRoute>()
            InSettings(nav, e) {
                if (route.id == CHATGPT_ACCOUNTS_ROUTE) {
                    ChatGptAccountsScreen(onBack = { nav.up(e) })
                } else if (route.id == io.github.jackwener.dsh.core.provider.NATIVE_DEEPSEEK || route.preset == "deepseek") {
                    ProviderScreen(route, onBack = { nav.up(e) }, open = open, onDone = { nav.up(e) })
                } else SettingsSectionScreen(SettingsSection.Model, home(), onBack = { nav.up(e) }, open = open)
            }
        }
        composable<MagpieRoute> { entry ->
            InSettings(nav, entry) { top ->
                if (BuildConfig.HAS_MAGPIE) MagpiePage(entry.toRoute(), { nav.up(entry) }, open,
                    onProviderRemoved = { nav.finishMagpieProviderRemoval(entry) }, onTop = top)
            }
        }
        composable<MagpiePluginsRoute> { entry ->
            InSettings(nav, entry) {
                if (BuildConfig.HAS_MAGPIE) io.github.jackwener.dsh.feature.settings.MagpiePluginsPage(onBack = { nav.up(entry) })
            }
        }
        composable<MagpiePluginRoute> { entry ->
            InSettings(nav, entry) {
                if (BuildConfig.HAS_MAGPIE) io.github.jackwener.dsh.feature.settings.MagpiePluginsPage(
                    onBack = { nav.up(entry) },
                    initialPackage = entry.toRoute<MagpiePluginRoute>().packageName,
                )
            }
        }
        composable<RemoteHostRoute> { e -> InSettings(nav, e) { io.github.jackwener.dsh.feature.settings.RemoteHostScreen(e.toRoute<RemoteHostRoute>().id, onBack = { nav.up(e) }) } }
        composable<SkillBookRoute> { e -> InSettings(nav, e) { SoftwareSkillBookPage(onBack = { nav.up(e) }) } }
        composable<PluginRoute> { e -> ExtensionsPage(nav, e, e.toRoute<PluginRoute>()) }
        composable<MarketEntryRoute> { e -> ExtensionsPage(nav, e, e.toRoute<MarketEntryRoute>()) }
        // Links from older versions still land on a working market.
        composable<IndexesRoute> { e -> InSettings(nav, e) { top ->
            SettingsSectionScreen(SettingsSection.Extensions, home(), onBack = { nav.up(e) }, open = open, onTop = top)
        } }
        composable<AppNotesRoute> { e -> InSettings(nav, e) { AppNotesScreen(null, onBack = { nav.up(e) }, onOpen = { open(AppNotesGroupRoute(it)) }) } }
        composable<AppNotesGroupRoute> { e -> InSettings(nav, e) { AppNotesScreen(e.toRoute<AppNotesGroupRoute>().pkg, onBack = { nav.up(e) }) } }
        composable<NotifAppsRoute> { e -> InSettings(nav, e) { NotificationAppsScreen(onBack = { nav.up(e) }) } }
    }
}

internal fun NavHostController.openHomeShortcut(section: String?) {
    if (currentDestination == getBackStackEntry<HomeRoute>().destination) navigate(settingsRoute(section))
}

/** Return to the existing guide/about page when following its reciprocal link. */
internal fun NavHostController.openFromSection(entry: NavBackStackEntry, from: SettingsSection, target: Route) {
    if (currentBackStackEntry?.id != entry.id) return
    if (target == HomeRoute) return toHome()
    if ((from == SettingsSection.About && target == SectionRoute(SettingsSection.GettingStarted)) ||
        (from == SettingsSection.GettingStarted && target == SectionRoute(SettingsSection.About))) {
        val previous = previousBackStackEntry
        if (previous?.destination?.hasRoute(SectionRoute::class) == true && previous.toRoute<SectionRoute>() == target) {
            up(entry)
            return
        }
    }
    navigate(target)
}

/**
 * A settings page: ViewModels resolve against the settings graph entry, so the pages share one
 * SettingsViewModel / ExtensionsViewModel / AppNotesViewModel like the single settings screen did.
 * The content gets whether this page is on top (sheets show on one page only, also mid-transition).
 */
@Composable
private fun InSettings(nav: NavHostController, e: NavBackStackEntry, content: @Composable (onTop: Boolean) -> Unit) {
    val graph = remember(e) { nav.getBackStackEntry<SettingsGraph>() }
    val top by nav.currentBackStackEntryAsState()
    val depth = remember(e) {
        when {
            e.destination.hasRoute(SettingsRoute::class) -> 1
            nav.previousBackStackEntry?.destination?.hasRoute(SettingsRoute::class) == true -> 2
            else -> 3
        }
    }
    CompositionLocalProvider(LocalViewModelStoreOwner provides graph, LocalSugarSettings provides true,
        io.github.jackwener.dsh.feature.settings.LocalSettingsDepth provides depth) { content(top?.id == e.id) }
}

/** 扩展 sub-pages (plugin, index entry, 管理索引). */
@Composable
private fun ExtensionsPage(nav: NavHostController, e: NavBackStackEntry, route: Route) = InSettings(nav, e) { top ->
    SettingsPage(extensionsPageTitle(route), onBack = { nav.up(e) }) {
        ExtensionsSubPage(route, onBack = { nav.up(e) }, onTop = top)
    }
}
