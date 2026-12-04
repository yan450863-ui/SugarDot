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
}
