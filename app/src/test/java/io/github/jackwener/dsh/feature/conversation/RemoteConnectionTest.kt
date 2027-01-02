package io.github.jackwener.dsh.feature.conversation

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.network.NetworkDiagnosis
import io.github.jackwener.dsh.core.remote.*
import io.github.jackwener.dsh.feature.settings.ConnectionFeedback
import java.io.File
import java.time.Duration
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [36], qualifiers = "zh-rCN-w360dp-h640dp-xhdpi")
class RemoteConnectionTest {
    @Test fun failedRelayAndRouteChanges() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val view = ComposeView(controller.get())
        val feedback = FeedbackState()
        var state by mutableStateOf<RemoteState>(RemoteState.Connecting)
        val failure = RemoteException(RemoteException.Kind.RelayNetwork, "test", relayAddress = RelayAddress.Fallback)
        try {
            controller.get().setContentView(view)
            view.setContent {
                DshTheme {
                    CompositionLocalProvider(LocalDensity provides Density(2f), LocalFeedback provides feedback) {
                        ConnectionFeedback("pc", state, desktop = true)
                        val title = stringResource(R.string.remote_trusted) + " · " + stringResource(R.string.remote_state_failed)
                        DesktopEmpty(title, Modifier.fillMaxSize().chatBackground()) {
                            RemoteFailureCard(failure, NetworkDiagnosis.Vpn.Active, NetworkDiagnosis.ProxyConfig.Absent,
                                NetworkDiagnosis.Presence.Absent)
                            DButton(stringResource(R.string.remote_reconnect), {})
                        }
                    }
                }
            }
            view.createComposition()
            val root = view.getChildAt(0) as RootForTest
            fun frame() {
                shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
                view.measure(View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY))
                view.layout(0, 0, 720, 1280)
                root.measureAndLayoutForTest()
            }
            frame()
            frame()
            val text = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
                .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.joinToString()
            check("全局代理" in text && "sugardot" in text && "备用地址" in text && "重新连接" in text)
            val bitmap = Bitmap.createBitmap(720, 1280, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            File("build/remote-failure.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            for ((address, label) in listOf(RelayAddress.Fallback to "备用地址", RelayAddress.Default to "中继", null to "直连")) {
                state = RemoteState.Connected("", desktop = true, relayAddress = address)
                frame()
                check(label in feedback.current?.text.orEmpty())
            }
        } finally {
            view.disposeComposition()
            controller.pause().stop().destroy()
        }
    }
}
