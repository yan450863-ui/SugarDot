package io.github.jackwener.dsh.core.capability

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ApplicationProvider
import io.github.jackwener.dsh.core.capability.DirectMessage.Issue
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import io.github.jackwener.dsh.service.ScreenSnapshot
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w360dp-h780dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
class ChatButtonProbeTest {
    private fun check(
        desc: String? = null, click: Boolean = true, action: Boolean = true, enabled: Boolean = true,
        actionLabel: String? = null, foreignWindow: Boolean = false, nativeTarget: Boolean = true,
        recipient: String = "文件传输助手", draft: String = "早晨好", label: String? = "发送",
    ): SendCheck {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val pkg = "test.local.chat"
        shadowOf(app.packageManager).installPackage(PackageInfo().also {
            it.packageName = pkg
            it.applicationInfo = ApplicationInfo().apply { packageName = pkg; nonLocalizedLabel = "微信" }
        })
        val elements = listOf(
            UiElement("ImageView", null, "返回", null, 30, 60),
            UiElement("TextView", recipient, null, null, 260, 60),
            UiElement("EditText", "早晨好", null, null, 290, 590, editable = true),
            UiElement("Button", label, desc, null, 650, 590)
        )
        val nodes = elements.mapIndexed { i, e -> AccessibilityNodeInfo.obtain(android.view.View(app)).apply {
            packageName = pkg
            className = "android.widget." + e.cls
            text = if (i == 2) draft else e.text
            contentDescription = e.desc
            isEnabled = i != 3 || enabled
            isVisibleToUser = true
            isEditable = e.editable
            isClickable = i == 3 && click
            setBoundsInScreen(Rect(e.x - 25, e.y - 24, e.x + 25, e.y + 24))
            if (i == 3 && action) addAction(AccessibilityNodeInfo.AccessibilityAction(
                AccessibilityNodeInfo.ACTION_CLICK, actionLabel))
        } }
        val win = nodes.last().windowId
        val snap = ScreenSnapshot(0, pkg, elements, nodes, if (foreignWindow) win + 1 else win)
        return NativeSendButton.verify(app, snap, nodes.last().takeIf { nativeTarget },
            "微信给文件传输助手发早晨好", 720, 1560)
    }

    private fun blocked(expected: Issue, result: SendCheck) {
        assertEquals(expected, (result as SendCheck.Correct).issue)
        assertEquals("chat_button_unavailable", expected.code)
    }

    @Test fun plain() = assertTrue(check() is SendCheck.Ready)
    @Test fun roleDescription() = assertTrue(check("发送按钮") is SendCheck.Ready)
    @Test fun roleOnly() = assertTrue(check("发送，按钮", label = null) is SendCheck.Ready)
    @Test fun actionOnly() = assertTrue(check(click = false) is SendCheck.Ready)
    @Test fun contradictoryLabel() = blocked(Issue.BUTTON_LABEL, check("发送红包"))
    @Test fun conflictingAction() = blocked(Issue.BUTTON_LABEL, check(actionLabel = "确认转账"))
    @Test fun inactive() = blocked(Issue.BUTTON_INACTIVE, check(enabled = false))
    @Test fun noNativeAction() = blocked(Issue.BUTTON_ACTION, check(click = false, action = false))
    @Test fun otherWindow() = blocked(Issue.BUTTON_WINDOW, check(foreignWindow = true))
    @Test fun noCoordinatesOrOcr() = blocked(Issue.BUTTON_SOURCE, check(nativeTarget = false))

    @Test fun temporaryDisableAllowsOneFreshReadOnly() = runBlocking {
        var reads = 0
        val active = NativeSendButton.recheckInactive(check(enabled = false)) { reads++; check() }
        assertTrue(active is SendCheck.Ready)
        val disabled = NativeSendButton.recheckInactive(check(enabled = false)) { reads++; check(enabled = false) }
        blocked(Issue.BUTTON_INACTIVE, disabled)
        assertEquals(2, reads)
        NativeSendButton.recheckInactive(active) { error("ready buttons must not wait") }
        blocked(Issue.BUTTON_LABEL, NativeSendButton.recheckInactive(check("发送红包")) { error("no retry") })
    }

    @Test fun changedChatOrFullDraftFailsAfterWait() = runBlocking {
        val first = check(enabled = false)
        val other = NativeSendButton.recheckInactive(first) { check(recipient = "另一位联系人") }
        assertEquals(Issue.RECIPIENT, (other as SendCheck.Correct).issue)
        val changed = NativeSendButton.recheckInactive(first) { check(draft = "早晨好，已改写") }
        assertEquals(Issue.DRAFT, (changed as SendCheck.Correct).issue)
    }
}
