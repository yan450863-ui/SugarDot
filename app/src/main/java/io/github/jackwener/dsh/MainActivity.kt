package io.github.jackwener.dsh

import android.animation.ValueAnimator
import android.app.UiModeManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import io.github.jackwener.dsh.core.platform.Browser
import io.github.jackwener.dsh.feature.account.SignInRouting
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.rememberNavController
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.jackwener.dsh.core.account.AccountRepository
import io.github.jackwener.dsh.core.data.SecretStore
import io.github.jackwener.dsh.core.provider.nativeDeepSeekProvider
import io.github.jackwener.dsh.core.provider.readProviderKey
import io.github.jackwener.dsh.core.workspace.WorkspaceRepository
import io.github.jackwener.dsh.feature.account.AccountToastHost
import io.github.jackwener.dsh.feature.account.LocalAccount
import io.github.jackwener.dsh.feature.account.SignInDialog
import androidx.compose.runtime.CompositionLocalProvider
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.data.ThemeMode
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshTheme
import io.github.jackwener.dsh.core.engine.EngineManager
import io.github.jackwener.dsh.core.ecosystem.EcosystemActivityResults
import io.github.jackwener.dsh.feature.conversation.HomeViewModel
import io.github.jackwener.dsh.feature.runtime.LinuxExtensionHost
import io.github.jackwener.dsh.feature.runtime.LinuxSetupViewModel
import io.github.jackwener.dsh.feature.settings.SettingsSection
import io.github.jackwener.dsh.nav.SettingsGraph
import io.github.jackwener.dsh.feature.startup.LocalStartupMascotHandoff
import io.github.jackwener.dsh.feature.startup.StartupLaunchGate
import io.github.jackwener.dsh.feature.startup.StartupMascotHandoff
import io.github.jackwener.dsh.feature.startup.StartupSplash
import io.github.jackwener.dsh.core.account.PlatformPage
import io.github.jackwener.dsh.nav.HomeRoute
import io.github.jackwener.dsh.nav.PlatformWebRoute
import io.github.jackwener.dsh.nav.dshGraph
import io.github.jackwener.dsh.nav.onboardingOnStack
import io.github.jackwener.dsh.nav.startOnboarding
import io.github.jackwener.dsh.nav.toHome
import io.github.jackwener.dsh.service.AccessibilityRecovery
import io.github.jackwener.dsh.service.TapTargets
import io.github.jackwener.dsh.nav.openSettings
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.NavDestination.Companion.hasRoute
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import androidx.lifecycle.lifecycleScope
import javax.inject.Inject

@HiltViewModel
class MainViewModel @Inject constructor(settings: SettingsRepository, secrets: SecretStore, account: AccountRepository) : ViewModel() {
    val theme = settings.theme.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val boot = settings.settings.map { state ->
        val native = nativeDeepSeekProvider(state.deepSeekProvider, secrets.read() != null)
        val deepSeek = when (state.deepSeekAuth) {
            "account" -> account.signedIn
            "key" -> secrets.readProviderKey(native) != null
            else -> secrets.readProviderKey(native) != null || account.signedIn
        }
        state.setupSkipped || deepSeek || state.hasChatProviders
    }.flowOn(kotlinx.coroutines.Dispatchers.IO).stateIn(viewModelScope, SharingStarted.Eagerly, null)
}

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var account: AccountRepository
    @Inject lateinit var providerSettings: SettingsRepository
    @Inject lateinit var repositoryAccess: io.github.jackwener.dsh.core.feedback.RepositoryAccess
    @Inject lateinit var mcpLogin: io.github.jackwener.dsh.core.extensions.AgentsAnywhereConnection
    @Inject lateinit var extensions: io.github.jackwener.dsh.core.extensions.ExtensionsRepository
    @Inject lateinit var updater: io.github.jackwener.dsh.core.update.AppUpdater
    @Inject lateinit var sessions: io.github.jackwener.dsh.core.session.SessionStore
    @Inject lateinit var agentExport: io.github.jackwener.dsh.core.workspace.AgentExport
    @Inject lateinit var workspaces: WorkspaceRepository
    @Inject lateinit var engine: EngineManager
    @Inject lateinit var remoteEngines: io.github.jackwener.dsh.core.remote.RemoteEngines
    @Inject lateinit var ecosystemActivityResults: EcosystemActivityResults
    @Inject lateinit var beta: io.github.jackwener.dsh.core.extensions.BetaAccess
    private var pendingSession by mutableStateOf<String?>(null)
    /** EXTRA_NEW_SESSION (the 新会话 app shortcut): home on a new conversation. */
    private var pendingNew by mutableStateOf(false)
    /** Settings section to open (EXTRA_SECTION, e.g. the quick panel's 登录 / 添加 API Key / 打开自检). */
    private var pendingSection by mutableStateOf<String?>(null)
    private var navReady by mutableStateOf(false)
    private var showStartupAnimation by mutableStateOf(false)

    /** Android 10–12: the in-app language (AppLanguage); 13+ does it itself. */
    override fun attachBaseContext(newBase: android.content.Context) = super.attachBaseContext(io.github.jackwener.dsh.core.platform.AppLanguage.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        io.github.jackwener.dsh.core.platform.AutoStart.reopen(this)
        if (intent.action == Intent.ACTION_MAIN) lifecycleScope.launch {
            AccessibilityRecovery.onLaunch(applicationContext)?.let { message ->
                Toast.makeText(this@MainActivity, message, Toast.LENGTH_SHORT).show()
            }
        }
        val vm = ViewModelProvider(this)[MainViewModel::class.java]
        // Give the saved palette a chance to load before drawing the first app frame.
        val deadline = android.os.SystemClock.uptimeMillis() + 650L
        splash.setKeepOnScreenCondition { vm.theme.value == null && android.os.SystemClock.uptimeMillis() < deadline }
        ecosystemActivityResults.register(this)
        enableEdgeToEdge()
        val linuxSetup = ViewModelProvider(this)[LinuxSetupViewModel::class.java]
        if (savedInstanceState == null && intent.action == io.github.jackwener.dsh.core.update.UpdateDownloadService.VIEW_UPDATE) updater.showPrompt()
        engine.warmUp()
        // Only for a fresh launch: after recreation (rotation, theme) the user may have moved on.
        if (savedInstanceState == null) {
            intent.getStringExtra(io.github.jackwener.dsh.core.mainchat.ChatReminder.EXTRA_RECORD)?.let {
                io.github.jackwener.dsh.core.mainchat.ChatReminder.pendingRecord.value = it
            }
            pendingSession = sessionOf(intent)
            pendingSection = intent.getStringExtra(EXTRA_SECTION)
            pendingNew = intent.getBooleanExtra(EXTRA_NEW_SESSION, false)
        }
        handleAppLink(intent)
        if (savedInstanceState == null) handleExtensionShare(intent)
        // Only a normal launcher entry on the first Activity creation of this process.
        // Notification/session links, shortcuts and accessibility skip the visual overlay.
        val ordinaryLaunch = intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_LAUNCHER) &&
            intent.data == null && pendingSession == null && pendingSection == null && !pendingNew &&
            !intent.getBooleanExtra(EXTRA_OPEN_RUNNING, false) &&
            !intent.hasExtra(io.github.jackwener.dsh.core.mainchat.ChatReminder.EXTRA_RECORD)
        showStartupAnimation = startupGate.shouldPlay(
            restored = savedInstanceState != null,
            normalLauncher = ordinaryLaunch,
            animationsEnabled = ValueAnimator.areAnimatorsEnabled() &&
                getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled != true,
        )
        setContent {
            val vm: MainViewModel = hiltViewModel()
            val boot by vm.boot.collectAsStateWithLifecycle()
            val theme by vm.theme.collectAsStateWithLifecycle()
            // The system draws the next cold start before Compose can read the saved skin.
            LaunchedEffect(theme) {
                if (Build.VERSION.SDK_INT >= 31) {
                    val mode = when (theme) {
                        ThemeMode.Light -> UiModeManager.MODE_NIGHT_NO
                        ThemeMode.Dark -> UiModeManager.MODE_NIGHT_YES
                        ThemeMode.System -> UiModeManager.MODE_NIGHT_AUTO
                        null -> return@LaunchedEffect
                    }
                    getSystemService(UiModeManager::class.java).setApplicationNightMode(mode)
                }
            }
            DshTheme(theme ?: ThemeMode.System) {
                val c = Dsh.colors
                LaunchedEffect(c.isDark) { account.darkTheme = c.isDark }
                // 用浏览器登录 (#49): the authorization page in a Custom Tab on top of this task.
                LaunchedEffect(c.isDark) {
                    repeatOnLifecycle(Lifecycle.State.STARTED) {
                        account.browserRequests.collect { url ->
                            if (!Browser.openSignIn(this@MainActivity, url, c.isDark, c.bgBase.toArgb())) {
                                Toast.makeText(this@MainActivity, R.string.web_no_browser, Toast.LENGTH_LONG).show()
                                account.onBrowserUnavailable(url)
                            }
                        }
                    }
                }
                // Platform pages (sign-in, 充值, 用量): a destination of their own (PlatformPageSync).
                val platformPage by account.page.collectAsStateWithLifecycle()
                CompositionLocalProvider(LocalAccount provides account) {
                    val handoff = remember { StartupMascotHandoff() }
                    Box(Modifier.fillMaxSize().background(c.bgBase)) {
                        // The previous navigation graph could save a now-removed settings route.
                        CompositionLocalProvider(LocalStartupMascotHandoff provides handoff.takeIf { showStartupAnimation }) {
                            io.github.jackwener.dsh.core.designsystem.FeedbackHost {
                                AccountToastHost(account)
                                key("nav-graph-v3") { AppNav(boot, platformPage) }
                            }
                        }
                        // The update prompt (AppUpdater), over whatever page is showing.
                        io.github.jackwener.dsh.feature.update.UpdateHost(updater)
                        if (!(navReady && io.github.jackwener.dsh.feature.extensions.BetaNotice(beta))) LinuxExtensionHost(linuxSetup)
                        // Navigation and engine initialization continue underneath; the animation does not gate either.
                        if (showStartupAnimation) StartupSplash(handoff) { showStartupAnimation = false }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        remoteEngines.onForeground()
        // Provision the private workspace on first launch and retry if creation failed.
        lifecycleScope.launch {
            workspaces.initializeSharedDirectory()
            agentExport.initializeDefault()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        io.github.jackwener.dsh.core.platform.AutoStart.reopen(this)
        showStartupAnimation = false
        setIntent(intent)
        if (intent.action == io.github.jackwener.dsh.core.update.UpdateDownloadService.VIEW_UPDATE) updater.showPrompt()
        intent.getStringExtra(io.github.jackwener.dsh.core.mainchat.ChatReminder.EXTRA_RECORD)?.let {
            io.github.jackwener.dsh.core.mainchat.ChatReminder.pendingRecord.value = it
        }
        pendingSession = sessionOf(intent)
        pendingSection = intent.getStringExtra(EXTRA_SECTION)
        pendingNew = intent.getBooleanExtra(EXTRA_NEW_SESSION, false)
        handleAppLink(intent)
        handleExtensionShare(intent)
    }

    override fun onPause() {
        remoteEngines.onBackground()
        showStartupAnimation = false
        super.onPause()
    }


    /** The conversation to show: EXTRA_SESSION, or for EXTRA_OPEN_RUNNING the one running / waiting now (null: leave the page as it is). */
    private fun sessionOf(intent: Intent): String? =
        intent.getStringExtra(EXTRA_SESSION) ?: if (intent.getBooleanExtra(EXTRA_OPEN_RUNNING, false)) TapTargets.running(sessions.status.value) else null

    /**
     * 分享 → 安装为 DSH 扩展 (the `.ExtensionInstall` alias): copy a shared file into the app (the
     * share grant ends with this activity), then open 设置 → 扩展, which starts the install / import.
     */
    private fun handleExtensionShare(intent: Intent?) {
        if (intent?.component?.className?.endsWith(".ExtensionInstall") != true) return
        @Suppress("DEPRECATION")
        val stream = (intent.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM)) ?: intent.data?.takeIf { it.scheme == "content" || it.scheme == "file" }
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()
        if (stream == null && text.isNullOrEmpty()) return
        lifecycleScope.launch {
            val input = if (stream != null) runCatching { extensions.stage(stream).path }.getOrNull() else text
            if (input != null) { extensions.pendingInput.value = input; pendingSection = SettingsSection.Extensions.name }
        }
    }

    /**
     * `dsh-android://account/login?result=…` from the engine's sign-in completion page when it was
     * opened in a browser (用浏览器登录's Custom Tab, or the copied sign-in link); the in-app
     * screen intercepts it itself.
     */
    private fun handleAppLink(intent: Intent?) {
        val callback = intent?.data
        if (intent?.action == Intent.ACTION_VIEW && callback?.scheme == "https" &&
            callback.host == "jian.sugardot.top" && callback.path == "/auth/github") {
            intent.data = null
            repositoryAccess.receiveWeb(callback.toString())
            return
        }
        if (intent != null && intent.action == Intent.ACTION_VIEW && callback != null &&
            callback.scheme == "dsh-android" && callback.host == "agents-anywhere") {
            intent.data = null
            if (callback.toString().length <= 8192) {
                val complete = mcpLogin.receive(callback) ?: return
                lifecycleScope.launch { complete() }
            }
            return
        }
        if (SignInRouting.isCallback(intent?.data)) account.onSignInReturned()
    }

    /**
     * The page tree (nav.DshNavGraph), home as the fixed start. Settings links from outside the tree
     * (EXTRA_SECTION, share, the sign-in dialog) use nav.openSettings: home → 设置 → section.
     */
    @Composable
    private fun AppNav(hasCredentials: Boolean?, platformPage: PlatformPage?) {
        val nav = rememberNavController()
        val home: HomeViewModel = hiltViewModel()
        val accountState by account.state.collectAsStateWithLifecycle()
        // Home is the fixed start; without a credential the first launch goes to onboarding (once, not after recreation).
        var routed by rememberSaveable { mutableStateOf(false) }
        // First, so the links below already see onboarding.
        LaunchedEffect(hasCredentials) {
            if (hasCredentials == null) return@LaunchedEffect
            if (!routed && !hasCredentials && nav.currentDestination?.hasRoute(HomeRoute::class) == true) nav.startOnboarding()
            routed = true; navReady = true
        }
        LaunchedEffect(pendingSession, navReady) {
            if (!navReady) return@LaunchedEffect
            // Never a plugin's background session (#43; e.g. an old notification of one): home stays as it is.
            pendingSession?.let { id ->
                if (!sessions.isForeign(id)) {
                    home.open(id)
                }
                nav.toHome()
                pendingSession = null
            }
        }
        LaunchedEffect(pendingNew, navReady) {
            if (!navReady) return@LaunchedEffect
            if (pendingNew) { home.newSession(null); nav.toHome(); pendingNew = false }
        }
        LaunchedEffect(pendingSection, navReady) {
            if (!navReady) return@LaunchedEffect
            // Ignored during onboarding (home is not on the stack yet), as before.
            pendingSection?.let { sec -> pendingSection = null; nav.openSettings(sec) }
        }
        PlatformPageSync(nav, platformPage)
        // The dialog is a window of its own: hidden while the Platform screen is up.
        if (accountState.loginVisible && platformPage == null) SignInDialog(account, onUseApiKey = {
            lifecycleScope.launch {
                if (nav.onboardingOnStack()) nav.popBackStack<io.github.jackwener.dsh.nav.OnboardingRoute>(inclusive = false)
                else nav.openSettings(SettingsSection.Model.name)
            }
        })
        NavHost(
            nav, startDestination = HomeRoute,
            enterTransition = { slideInHorizontally(tween(if (withinSettings()) 200 else 180)) { it } },
            exitTransition = {
                if (withinSettings()) slideOutHorizontally(tween(200)) { -it }
                else slideOutHorizontally(tween(180)) { -it / 4 } + fadeOut(tween(180))
            },
            popEnterTransition = { backEnter() },
            popExitTransition = { backExit() },
            predictivePopEnterTransition = { backEnter() },
            predictivePopExitTransition = { backExit() },
            sizeTransform = null,
        ) {
            dshGraph(nav) { home }
        }
    }

    private fun AnimatedContentTransitionScope<NavBackStackEntry>.withinSettings() =
        initialState.destination.parent?.hasRoute<SettingsGraph>() == true &&
            targetState.destination.parent?.hasRoute<SettingsGraph>() == true

    private fun AnimatedContentTransitionScope<NavBackStackEntry>.backEnter() =
        if (withinSettings()) slideInHorizontally(tween(200)) { -it }
        else slideInHorizontally(tween(180)) { -it / 4 } + fadeIn(tween(180))

    private fun AnimatedContentTransitionScope<NavBackStackEntry>.backExit() =
        slideOutHorizontally(tween(if (withinSettings()) 200 else 180)) { it }

    /**
     * AccountRepository.page (sign-in, 充值, 用量) ⇄ the PlatformWebRoute destination: a page pushes
     * it over the current one, closing the page pops it, and Back popping it closes the page.
     */
    @Composable
    private fun PlatformPageSync(nav: NavHostController, page: PlatformPage?) {
        val stack by nav.currentBackStack.collectAsStateWithLifecycle()
        val shown = stack.any { it.destination.hasRoute(PlatformWebRoute::class) }
        var pushed by remember { mutableStateOf(false) }
        LaunchedEffect(page != null, shown) {
            when {
                page != null && shown -> pushed = true
                page != null && !pushed -> nav.navigate(PlatformWebRoute) { launchSingleTop = true }
                page != null -> { pushed = false; account.closePage() }
                shown -> { pushed = false; nav.popBackStack(PlatformWebRoute, inclusive = true) }
                else -> pushed = false
            }
        }
    }

    companion object {
        private val startupGate = StartupLaunchGate()
        const val EXTRA_SESSION = "session"
        /** A SettingsSection name to open on arrival. */
        const val EXTRA_SECTION = "settings_section"
        /** The ongoing notifications' tap (Notifications.openRunning): the conversation running at tap time. */
        const val EXTRA_OPEN_RUNNING = "open_running"
        /** Open home on a new conversation (the 新会话 app shortcut). */
        const val EXTRA_NEW_SESSION = "new_session"
    }
}
