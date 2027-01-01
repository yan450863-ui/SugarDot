package io.github.jackwener.dsh.feature.quick

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.feature.conversation.ComposerState
import io.github.jackwener.dsh.feature.conversation.ImageAttachment
import io.github.jackwener.dsh.feature.conversation.addBitmap
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class QuickDraftTest {
    private fun image(data: String) = ImageAttachment("image/jpeg", data, Bitmap.createBitmap(12, 24, Bitmap.Config.ARGB_8888))

    @Test fun switchingChatKeepsQuestionAndReplacingTranslationClearsOnlyPreset() {
        val draft = QuickDraft(isScreen = true, originalTarget = "first")
        draft.composer.text = "问题"
        draft.applyPreset("翻译")
        draft.replaceScreen(image("one"))
        draft.target = "second"
        assertEquals("翻译\n\n问题", draft.composer.text)
        assertEquals(listOf("image/jpeg" to "one"), draft.outgoingImages())
        draft.replaceScreen(image("two"))
        draft.clearPreset()
        assertEquals("问题", draft.composer.text)
        assertEquals(listOf("image/jpeg" to "two"), draft.outgoingImages())
        assertEquals("second", draft.target)
    }

    @Test fun encodedScreenIsBothThePreviewAndOutgoingAttachment() = runBlocking {
        val converted = ComposerState()
        val bitmap = Bitmap.createBitmap(240, 480, Bitmap.Config.ARGB_8888)
        assertTrue(addBitmap(ApplicationProvider.getApplicationContext(), converted, bitmap))
        val attachment = converted.images.single()
        assertTrue(attachment.base64.isNotBlank())
        val draft = QuickDraftState().showScreen(ComposerState("chat"), null)
        draft.replaceScreen(attachment)
        assertSame(attachment.thumb, draft.composer.images.single().thumb)
        assertEquals(listOf("image/jpeg" to attachment.base64), draft.outgoingImages())
        assertTrue(draft.canSend(acceptsImages = true))
        assertFalse(draft.canSend(acceptsImages = false))
        draft.busy = true
        draft.removeImage(attachment)
        assertFalse(draft.canSend(acceptsImages = true))
        assertSame(attachment, draft.composer.images.single())
        draft.busy = false
        draft.removeImage(attachment)
        assertTrue(draft.outgoingImages().isEmpty())
        assertFalse(draft.canSend(acceptsImages = true))
    }

    @Test fun failedCaptureCannotSubmitOnlyTheQuestionAndReshootKeepsEdits() {
        val source = ComposerState("chat").apply { text = "这是什么？" }
        val draft = QuickDraftState().showScreen(source, null)
        draft.captureFailed(R.string.quick_capture_protected)
        assertEquals(R.string.quick_capture_protected, draft.captureError)
        assertFalse(draft.canSend(true))
        assertEquals(source.text, draft.composer.text)
        draft.replaceScreen(image("first"))
        draft.composer.text = "请解释右边的图标"
        draft.captureFailed(R.string.quick_capture_obscured)
        assertEquals(R.string.quick_capture_obscured, draft.captureError)
        assertEquals(listOf("image/jpeg" to "first"), draft.outgoingImages())
        draft.replaceScreen(image("second"))
        assertNull(draft.captureError)
        assertEquals("请解释右边的图标", draft.composer.text)
        assertEquals(listOf("image/jpeg" to "second"), draft.outgoingImages())
    }

    @Test fun removalDropsOnlyAutomaticInstructionsAndAllowsExplicitText() {
        val source = ComposerState("chat").apply { text = "保留这句话" }
        val draft = QuickDraftState().showScreen(source, "翻译")
        val attachment = image("screen")
        draft.replaceScreen(attachment)
        draft.applyPreset("提取文字")
        assertEquals("提取文字\n\n保留这句话", draft.composer.text)
        draft.removeImage(attachment)
        assertEquals("保留这句话", draft.composer.text)
        assertTrue(draft.canSend(false))
        assertTrue(draft.outgoingImages().isEmpty())
    }

    @Test fun cancelAndSuccessfulSendProtectOtherDraftsAndNewEdits() {
        val source = ComposerState("chat").apply { text = "原问题" }
        val drafts = QuickDraftState()
        val cancelled = drafts.showScreen(source, null)
        cancelled.replaceScreen(image("screen"))
        drafts.clear()
        assertTrue(cancelled.outgoingImages().isEmpty())
        assertEquals("原问题", source.text)
        val draft = drafts.showScreen(source, null)
        val other = ComposerState("other").apply { text = source.text }
        assertFalse(draft.consumeQuestion(other))
        source.text = "新的问题"
        assertFalse(draft.consumeQuestion(source))
        assertEquals("新的问题", source.text)
        drafts.clear()
        assertTrue(drafts.showScreen(source, null).consumeQuestion(source))
        assertTrue(source.isEmpty)
    }

    @Test fun shareImportsOnlyExplicitExternalContentUrisAndText() {
        val input = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_TEXT, "Please summarize")
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(
                Uri.parse("content://source.example/doc/report.pdf"),
                Uri.parse("content://source.example/doc/report.pdf"),
                Uri.parse("content://private.app.workspace/private.pdf"),
                Uri.parse("file:///data/local/report.pdf"),
            ))
        }.sharedDraftInput("private.app")!!
        assertEquals("Please summarize", input.text)
        assertEquals(listOf(Uri.parse("content://source.example/doc/report.pdf")), input.uris)
        assertNull(Intent(Intent.ACTION_VIEW).sharedDraftInput("private.app"))
    }

    @Test fun sanitizesSharedNamesBeforeCreatingPrivateFiles() {
        assertEquals("_draft_report.pdf", draftFileName("../draft\\report.pdf"))
        assertEquals("attachment", draftFileName(".."))
    }
}
