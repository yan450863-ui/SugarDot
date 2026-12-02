package io.github.jackwener.dsh.feature.quick

import android.content.Intent
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class QuickDraftTest {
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
