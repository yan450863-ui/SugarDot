package io.github.jackwener.dsh.feature.conversation

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.*
import androidx.core.view.descendants
import io.github.jackwener.dsh.core.designsystem.DshTheme
import io.github.jackwener.dsh.core.update.EngineUpdateManifest
import java.io.File
import java.time.Duration
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [36], qualifiers = "zh-rCN-w360dp-h740dp-xhdpi")
class GitHubStarPromptTest {
    @Test fun onlyThreeDistinctDaysAndNeverAgainAfterShowing() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("github-star", 0)
        val first = LocalDate.of(2026, 12, 31)
        assertFalse(prefs.starInviteDue(first))
        assertFalse(prefs.starInviteDue(first))
        assertFalse(prefs.starInviteDue(first.plusDays(1)))
        assertTrue(prefs.starInviteDue(first.plusDays(5)))
        assertTrue(prefs.starInviteDue(first.plusDays(6)))
        prefs.edit().putBoolean("shown", true).apply()
        assertFalse(prefs.starInviteDue(first.plusDays(7)))
    }

    @Test fun onlyTheGitHubButtonOpensAnExternalBrowser() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val app = shadowOf(RuntimeEnvironment.getApplication())
            for (label in listOf("不用了", "去 GitHub")) {
                var dismissed = false
                val host = ComposeView(controller.get())
                controller.get().setContentView(host)
                host.setContent {
                    DshTheme {
                        CompositionLocalProvider(LocalReplyLinkOpener provides { error("Internal browser used") }) {
                            StarInviteDialog { dismissed = true }
                        }
                    }
                }
                host.createComposition()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
                val dialog = checkNotNull(ShadowDialog.getLatestDialog())
                val root = (dialog.window!!.decorView as ViewGroup).descendants.filterIsInstance<RootForTest>().first()
                val nodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
                val button = nodes.single { it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true }
                if (label == "不用了") {
                    val view = root as View
                    val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                    view.draw(Canvas(image))
                    File("build/star-invite.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
                }
                assertNull(app.peekNextStartedActivity())
                assertTrue(button.config[SemanticsActions.OnClick].action!!.invoke())
                assertTrue(dismissed)
                if (label == "不用了") assertNull(app.peekNextStartedActivity())
                host.disposeComposition()
            }
            val intent = checkNotNull(app.nextStartedActivity)
            assertEquals(android.content.Intent.ACTION_VIEW, intent.action)
            assertEquals(EngineUpdateManifest.REPO, intent.dataString)
            assertEquals("https", intent.selector?.scheme)
            assertTrue(intent.selector!!.hasCategory(android.content.Intent.CATEGORY_BROWSABLE))
        } finally { controller.pause().stop().destroy() }
    }
}
