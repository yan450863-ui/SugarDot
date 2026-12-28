package io.github.jackwener.dsh.nav

import android.app.Application
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.createGraph
import androidx.navigation.testing.TestNavHostController
import androidx.navigation.toRoute
import androidx.test.core.app.ApplicationProvider
import io.github.jackwener.dsh.feature.settings.MagpiePageKind
import io.github.jackwener.dsh.feature.settings.SetupService
import io.github.jackwener.dsh.feature.settings.SettingsSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode

/**
 * The real page graph (dshGraph) on a TestNavHostController: every page's Back lands on its
 * logical parent, links from outside build the parent stack, and only the roots leave the app.
 * Pages open sub-pages with a plain navigate (as the UI does), so [hierarchy] is the contract.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
// No Robolectric native runtime (not available on every host, e.g. Linux arm64); nothing here draws or uses SQLite.
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@Suppress("DEPRECATION") @SQLiteMode(SQLiteMode.Mode.LEGACY)
class BackNavigationTest {
    private lateinit var nav: TestNavHostController

    @Before fun setUp() {
        nav = TestNavHostController(ApplicationProvider.getApplicationContext())
        nav.navigatorProvider.addNavigator(ComposeNavigator())
        nav.graph = nav.createGraph(startDestination = HomeRoute) { dshGraph(nav) { error("not composed in tests") } }
    }

    private val routeClasses = listOf(HomeRoute::class, OnboardingRoute::class, OnboardingModelRoute::class, OnboardingAccessRoute::class, PlatformWebRoute::class,
        AutomationRoute::class, RuleRoute::class, SettingsRoute::class, SectionRoute::class, ProviderRoute::class, MagpieRoute::class, MagpiePluginsRoute::class, MagpiePluginRoute::class, PluginRoute::class,
        MarketEntryRoute::class, IndexesRoute::class, AppNotesRoute::class, AppNotesGroupRoute::class, NotifAppsRoute::class)

    private fun routeOf(e: NavBackStackEntry): Any = e.toRoute(routeClasses.first { e.destination.hasRoute(it) })
    private fun pages(): List<Any> = nav.currentBackStack.value.filter { it.destination !is NavGraph }.map(::routeOf)
    /** System / predictive Back: what the NavHost's back callback does (only enabled above the root). */
    private fun back(): Boolean = pages().size > 1 && nav.popBackStack()

    private fun section(s: SettingsSection) = SectionRoute(s)
    private val home = listOf(HomeRoute)
    private val settings = home + SettingsRoute

    /** Every page with the path that leads to it (each step a plain navigate from the previous page). */
    private val hierarchy: List<List<Route>> = buildList {
        add(home + AutomationRoute)
        add(home + AutomationRoute + RuleRoute("7"))
        add(settings)
        add(settings + AutomationRoute)
        add(settings + AutomationRoute + RuleRoute("7"))
        SettingsSection.entries.forEach { add(settings + section(it)) }
        val model = settings + section(SettingsSection.Model)
        add(model + section(SettingsSection.Routing))
        add(model + section(SettingsSection.Routing) + ProviderRoute())
        add(model + MagpieRoute(MagpiePageKind.Providers.name) + MagpiePluginRoute("@magpie-community/opencode-workbuddy-auth"))
        val image = SectionRoute(SettingsSection.FunctionModels, "Image")
        add(model + section(SettingsSection.Routing) + image + ProviderRoute())
        add(settings + section(SettingsSection.General) + SectionRoute(SettingsSection.FunctionModels, "Approval"))
        add(model + ProviderRoute("p1"))
        add(model + ProviderRoute())
        add(model + ProviderRoute() + ProviderRoute(preset = "openrouter"))
        val ext = settings + section(SettingsSection.Extensions)
        add(ext + PluginRoute("a")); add(ext + MarketEntryRoute("https://x/index.json", "b")); add(ext + IndexesRoute)
        val agent = settings + section(SettingsSection.Agent)
        add(agent + AppNotesRoute); add(agent + AppNotesRoute + AppNotesGroupRoute("com.example"))
        add(settings + section(SettingsSection.Phone) + NotifAppsRoute)
    }

    @Test fun searchTargetReturnsDirectlyToSettings() {
        nav.navigate(SettingsRoute)
        val target = SectionRoute(SettingsSection.Phone, target = "剪贴板", panel = "手机能力")
        nav.navigate(target)
        assertEquals(target, pages().last())
        assertTrue(back())
        assertEquals(SettingsRoute, pages().last())
    }
    @Test fun homeShortcutsReturnDirectlyToChat() {
        assertEquals(SectionRoute(SettingsSection.Keychain, panel = "github-connect"), settingsRoute("github-connect"))
        for (name in listOf("Model", "About", "Remote", "SystemPresets", "github-connect", null)) {
            nav.openHomeShortcut(name)
            assertEquals(home + settingsRoute(name), pages())
            assertTrue(back())
            assertEquals(home, pages())
        }
    }

    @Test fun guideAndAboutReuseTheirOriginAndKeepUpdateBackNavigation() {
        val guide = SettingsSection.GettingStarted
        val about = SettingsSection.About
        for ((first, second) in listOf(guide to about, about to guide)) {
            nav.openSettings(first.name)
            nav.openFromSection(nav.currentBackStackEntry!!, first, section(second))
            assertEquals(settings + section(first) + section(second), pages())
            nav.openFromSection(nav.currentBackStackEntry!!, second, section(SettingsSection.AppUpdate))
            assertTrue(back())
            assertEquals(settings + section(first) + section(second), pages())
            nav.openFromSection(nav.currentBackStackEntry!!, second, section(first))
            assertEquals(settings + section(first), pages())
            assertTrue(back())
            assertEquals(settings, pages())
        }
    }

    @Test fun firstRunGuideCanBeDismissedOrStartModelSetup() {
        nav.startOnboarding()
        nav.finishOnboarding()
        assertEquals(home, pages())

        nav.startOnboarding()
        nav.openSetupModel(SetupService.Api)
        assertEquals(listOf(OnboardingRoute, OnboardingModelRoute(SetupService.Api)), pages())
        nav.finishOnboarding()
        assertEquals(home, pages())
    }

    @Test fun startsAtHomeAndHomeIsTheRoot() {
        assertEquals(home, pages())
        assertFalse("Back on home leaves the app", back())
    }

    @Test fun everyPageBacksUpToItsParentThenHome() {
        for (path in hierarchy) {
            nav.toHome()
            path.drop(1).forEach { nav.navigate(it) }
            assertEquals(path, pages())
            // Back (system, predictive or the toolbar arrow: all popBackStack) walks up one level at a time.
            for (n in path.size - 1 downTo 1) { assertTrue(back()); assertEquals(path.take(n), pages()) }
            assertFalse(back())
        }
    }

    /** A conversation link (EXTRA_SESSION: the floating ball, its capsule, a notification, #39) from any page: home as the root. */
    @Test fun conversationLinksLandOnHomeAsTheRoot() {
        for (path in hierarchy) {
            nav.toHome()
            path.drop(1).forEach { nav.navigate(it) }
            nav.toHome()
            assertEquals(home, pages())
            assertFalse("Back on the conversation leaves the app", back())
        }
        // During onboarding the link does not skip it (home is not on the stack yet).
        nav.startOnboarding(); nav.toHome()
        assertEquals(listOf<Any>(OnboardingRoute), pages())
    }

    @Test fun toolbarUpIsBackAndIgnoresStaleEntries() {
        nav.openSettings("Model")
        nav.navigate(ProviderRoute())
        val provider = nav.currentBackStackEntry!!
        nav.up(provider)
        assertEquals(settings + section(SettingsSection.Model), pages())
        // A late 完成 / LaunchedEffect from the page that is already gone must not pop another level.
        nav.up(provider)
        assertEquals(settings + section(SettingsSection.Model), pages())
    }

    @Test fun completedMagpieDeletionSkipsTheDeletedDetail() {
        nav.openSettings("Model")
        val providers = MagpieRoute(MagpiePageKind.Providers.name)
        nav.navigate(providers)
        nav.navigate(MagpieRoute(MagpiePageKind.Provider.name, "fixture"))
        nav.navigate(MagpieRoute(MagpiePageKind.RemoveProvider.name, "fixture"))
        val confirmation = nav.currentBackStackEntry!!

        nav.finishMagpieProviderRemoval(confirmation)
        assertEquals(settings + section(SettingsSection.Model) + providers, pages())

        nav.finishMagpieProviderRemoval(confirmation)
        assertEquals(providers, pages().last())
        assertTrue(back())
        assertEquals(settings + section(SettingsSection.Model), pages())
    }

    @Test fun settingsLinksBuildTheParentStack() {
        for (s in SettingsSection.entries) {
            nav.toHome()
            assertTrue(nav.openSettings(s.name))
            val expected = when (s) {
                SettingsSection.Account -> section(SettingsSection.Model)
                SettingsSection.WebSearch -> SectionRoute(SettingsSection.WebSearch)
                else -> section(s)
            }
            assertEquals(settings + expected, pages())
            assertTrue(back()); assertEquals(settings, pages())
            assertTrue(back()); assertEquals(home, pages())
        }
        nav.openSettings(null); assertEquals(settings, pages())
        nav.toHome(); nav.openSettings(""); assertEquals(settings, pages())
        nav.toHome(); nav.openSettings("Modes"); assertEquals(settings, pages())
        nav.toHome(); nav.openSettings("WebSearch"); assertEquals(settings + SectionRoute(SettingsSection.WebSearch), pages())
        nav.toHome(); nav.openSettings("phone"); assertEquals(settings + section(SettingsSection.Phone), pages())
    }

    @Test fun oldMaintenanceLinksReuseAboutAndReturnToSettings() {
        assertEquals(SettingsSection.About, SettingsSection.of("Maintenance"))
        assertTrue(nav.openSettings("maintenance"))
        assertEquals(settings + section(SettingsSection.About), pages())
        val entry = nav.currentBackStackEntry!!.id
        assertTrue(nav.openSettings("About"))
        assertEquals(entry, nav.currentBackStackEntry!!.id)
        assertTrue(back())
        assertEquals(settings, pages())
    }

    @Test fun aNewLinkReplacesWhateverIsOpenNeverAStaleSection() {
        nav.openSettings("Extensions"); nav.navigate(PluginRoute("a")); nav.navigate(PlatformWebRoute)
        nav.openSettings("Phone")
        assertEquals(settings + section(SettingsSection.Phone), pages())
        nav.openSettings("About")
        assertEquals(settings + section(SettingsSection.About), pages())
        // Already there (e.g. a share while 扩展 is open): the page stays as it is.
        nav.openSettings("Extensions")
        val entry = nav.currentBackStackEntry!!.id
        nav.openSettings("Extensions")
        assertEquals(entry, nav.currentBackStackEntry!!.id)
        assertEquals(settings + section(SettingsSection.Extensions), pages())
    }

    @Test fun onboardingIsTheRootUntilDoneAndIgnoresSettingsLinks() {
        nav.startOnboarding()
        assertEquals(listOf(OnboardingRoute), pages())
        assertFalse(nav.openSettings("Model"))
        assertEquals(listOf(OnboardingRoute), pages())
        val model = OnboardingModelRoute(SetupService.Api)
        nav.openSetupModel(SetupService.Api)
        nav.openSetupModel(SetupService.Api)
        assertEquals(listOf(OnboardingRoute, model), pages())
        nav.navigate(OnboardingAccessRoute) { launchSingleTop = true }
        assertEquals(listOf(OnboardingRoute, model, OnboardingAccessRoute), pages())
        assertTrue("Back on permissions returns to model setup", back())
        assertEquals(listOf(OnboardingRoute, model), pages())
        assertTrue("Back on model setup returns to the service choices", back())
        assertEquals(listOf(OnboardingRoute), pages())
        assertFalse("Back on the first onboarding screen leaves the app", back())
    }

    @Test fun finishingOnboardingLeavesHomeUnderTheNextStep() {
        nav.startOnboarding(); nav.openSetupModel(SetupService.Api)
        nav.finishOnboarding()
        assertEquals(home, pages())
        nav.finishOnboarding()
        assertEquals(home, pages())

        nav.startOnboarding(); nav.openSetupModel(SetupService.Api); nav.finishOnboarding()
        assertEquals(home, pages())

        nav.toHome(); nav.startOnboarding(); nav.finishOnboarding()
        assertEquals(home, pages())
    }

    @Test fun inPageReturns() {
        // The add-provider dialog opens an editor directly over 模型服务.
        nav.openSettings("Model")
        nav.navigate(MagpieRoute("Provider", preset = "openrouter"))
        nav.up(checkNotNull(nav.currentBackStackEntry))
        assertEquals(settings + section(SettingsSection.Model), pages())
        // A rule's session / 新建: back to the conversation.
        nav.toHome(); nav.navigate(AutomationRoute); nav.navigate(RuleRoute("1")); nav.toHome()
        assertEquals(home, pages())
    }

    @Test fun platformPageSitsOnTopOfTheCurrentPage() {
        nav.openSettings("Account"); nav.navigate(PlatformWebRoute) { launchSingleTop = true }
        nav.navigate(PlatformWebRoute) { launchSingleTop = true }
        assertEquals(settings + section(SettingsSection.Model) + PlatformWebRoute, pages())
        assertTrue(back()); assertEquals(settings + section(SettingsSection.Model), pages())
    }
}
