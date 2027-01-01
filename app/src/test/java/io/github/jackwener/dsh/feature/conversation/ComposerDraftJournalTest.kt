package io.github.jackwener.dsh.feature.conversation

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.jackwener.dsh.core.workspace.WorkspaceFiles
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class ComposerDraftJournalTest {
    @Test fun editingAndRestoringKeepFileReferencesOutOfTheEditor() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val state = ComposerState("sample").apply { text = "请查看" }
        val file = FileAttachment("报告.pdf", "/storage/emulated/0/项目/attachments/报告.pdf", 123)
        state.files.add(file)
        val sent = state.outgoingText(context)
        assertTrue(sent.contains(file.path))
        state.clear()
        state.edit(EditTarget("message", emptyList()), sent)
        assertEquals("请查看", state.text)
        assertEquals(file.path, state.files.single().path)
        assertEquals(sent, state.outgoingText(context))
        state.cancelEdit()
        assertTrue(state.isEmpty)
        state.restoreMessage(sent)
        assertEquals(sent, state.outgoingText(context))
        state.files.clear()
        assertEquals("请查看", state.outgoingText(context))
    }

    @Test fun quoteIsSeparateFromQuestion() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val state = ComposerState("sample").apply { text = "解释一下" }
        state.askAbout("甲\n乙")
        assertEquals("解释一下\n\n引用内容\n> 甲\n> 乙", state.outgoingText(context))
        state.quote = null
        assertEquals("解释一下", state.outgoingText(context))
        state.askAbout("丙")
        state.clear()
        assertNull(state.quote)
        assertTrue(state.isEmpty)
    }
    @Test fun `deleted conversations cannot recreate an unsent draft`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val id = UUID.randomUUID().toString()
        val state = ComposerState(id).apply { text = "synthetic unsent text" }
        ComposerDraftJournal.capture(context, state)
        assertEquals("synthetic unsent text", ComposerDraftJournal.read(context, id)?.text)
        ComposerDraftJournal.forget(context, id)
        ComposerDraftJournal.capture(context, state)
        assertNull(ComposerDraftJournal.read(context, id))
        assertFalse(File(context.filesDir, "composer-drafts/${WorkspaceFiles.digest(id.toByteArray())}.json").exists())
    }

    @Test fun `streamed draft keeps ordered attachments but never trusts a restored scan`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File.createTempFile("attachment", ".txt", context.cacheDir)
        try {
            val image = encodeImage(android.graphics.Bitmap.createBitmap(800, 400, android.graphics.Bitmap.Config.ARGB_8888))
            assertEquals(256, image.thumb.width)
            assertEquals(128, image.thumb.height)
            val text = "草稿\n\"/\\🙂".repeat(500)
            val attachment = FileAttachment("中文.txt", file.path, 0L)
            val composer = ComposerState("chat").apply {
                attachComponent("协作画布", "初稿", "region1")
                attachComponent("协作画布", "修改稿", "region1", "调整箭头")
            }
            assertEquals("修改稿", composer.outgoingText(context))
            val draft = ComposerDraftJournal.Draft(text, List(50) {
                image.copy(privacyChecked = true, boardId = if (it == 0) "region1" else null)
            }, listOf(attachment), composer.components)
            val output = java.io.StringWriter()
            ComposerDraftJournal.writeDraft(android.util.JsonWriter(output), draft)
            val json = org.json.JSONObject(output.toString())
            assertEquals(text, json.getString("text"))
            val restored = ComposerDraftJournal.readDraft(android.util.JsonReader(json.put("extra", true).toString().reader()))
            assertEquals(text, restored.text)
            assertEquals(listOf(attachment), restored.files)
            assertEquals(listOf(DraftComponent("协作画布", "修改稿", "region1", "调整箭头")), restored.components)
            assertEquals(50, restored.images.size)
            assertEquals("region1", restored.images.first().boardId)
            composer.images.addAll(restored.images)
            composer.removeComponent(restored.components.single())
            assertEquals(49, composer.images.size)
            assertTrue(restored.images.all { !it.privacyChecked && it.base64 == image.base64 })
        } finally { file.delete() }
    }
}
