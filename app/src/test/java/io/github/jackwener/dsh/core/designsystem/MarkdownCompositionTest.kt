package io.github.jackwener.dsh.core.designsystem

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class MarkdownCompositionTest {
    @Test fun replyCanComposeWithoutAnOuterMarkdownProvider() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val view = ComposeView(activity)
        activity.setContentView(view)
        try {
            view.setContent {
                DshTheme {
                    DshMarkdown("普通回复 **强调** `code` [1](https://example.org)", chat = true)
                }
            }
            view.createComposition()
        } finally {
            view.disposeComposition()
            controller.pause().stop().destroy()
        }
    }
}
