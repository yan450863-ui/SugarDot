package io.github.jackwener.dsh.feature.settings

import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.capability.AppNotes
import io.github.jackwener.dsh.service.TeachingPhase
import io.github.jackwener.dsh.service.TeachingState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExperienceScreenTest {
    @get:Rule val temporary = TemporaryFolder()
    private val pkg = "example.store"
    private val steps = listOf("点击「我的」", "点击「设置」", "点击「全部订单」")

    @Test fun twoTabsKeepSuggestionsAndSavedEntriesInTheirOwnPackage() {
        val saved = AppNotes.Note("saved", pkg, "2", "订单入口", AppNotes.Kind.entry, 1, 9, approved = true)
        val old = saved.copy(id = "old", appVersion = "1", createdAt = 4, lastConfirmedAt = 5)
        val other = saved.copy(id = "other", pkg = "example.other")
        val suggestion = saved.copy(id = "new", approved = false, createdAt = 2, lastConfirmedAt = 0)
        val library = ExperienceLibrary(listOf(other, old, saved, suggestion)) { "同名应用" }

        assertEquals(listOf(R.string.experience_ui_tab, R.string.experience_ui_learn), ExperienceTab.entries.map { it.title })
        assertEquals(4, library.count)
        assertEquals(listOf(pkg, other.pkg), library.groups.map { it.app.pkg })
        assertEquals(listOf(suggestion, saved, old), library.groups.first().rows.map { it.note })
        assertEquals(listOf(1, 0), library.groups.map { it.pendingCount })
        assertEquals(other, library.groups.last().rows.single().note)
        assertTrue(ExperienceLibrary(emptyList()) { it }.groups.isEmpty())
    }

    @Test fun reopeningAfterUpdateKeepsApprovalAndManualOptOut() {
        val file = temporary.root.resolve("upgrade.json")
        val store = AppNotes(file, { "1" })
        val result = store.addTeaching(pkg, "查看全部订单", listOf(steps.first(), steps.last())) as AppNotes.Outcome.Saved
        val id = result.note.id
        requireNotNull(store.approve(id))
        fun reopen(version: String): ExperienceEntry {
            val reopened = AppNotes(file, { version })
            return ExperienceLibrary(reopened.all.value) { "商城" }.groups.single().rows.single()
        }
        val active = reopen("2")
        assertFalse(active.pending)
        assertTrue(active.note.enabled)
        assertTrue(active.status.startsWith("已启用"))
        assertEquals(reopen("1").status, active.status)

        requireNotNull(store.setEnabled(id, false))
        val disabled = reopen("3")
        assertFalse(disabled.pending)
        assertFalse(disabled.note.enabled)
        assertTrue(disabled.status.startsWith("已停用"))
        assertEquals(reopen("1").status, disabled.status)
    }

    @Test fun onlyTheDisplayedReviewForTheSelectedPackageCanBeSubmitted() {
        val review = TeachingState(TeachingPhase.Review, pkg, steps.size, steps)
        assertNull(review.reviewSteps("other.app", review, emptySet()))
        assertNull(review.reviewSteps(pkg, review.copy(), emptySet()))
        assertNull(review.reviewSteps(pkg, review, steps.indices.toSet()))
        val recording = review.copy(phase = TeachingPhase.Recording)
        assertNull(recording.reviewSteps(pkg, recording, emptySet()))
        assertEquals(listOf(steps.first(), steps.last()), review.reviewSteps(pkg, review, setOf(1)))
    }

    @Test fun reviewedStepsRemainPendingAndRenderAsPlainEntryNames() {
        val store = AppNotes(temporary.root.resolve("notes.json"), { "2" })
        val review = TeachingState(TeachingPhase.Review, pkg, steps.size, steps)
        val checked = requireNotNull(review.reviewSteps(pkg, review, setOf(1)))
        val result = store.addTeaching(pkg, "查看全部订单", checked) as AppNotes.Outcome.Saved
        fun group() = ExperienceLibrary(store.all.value) { "商城" }.groups.single()
        assertEquals(result.note, group().rows.single().note)
        assertEquals(1, group().pendingCount)
        val approved = requireNotNull(store.approve(result.note.id))
        assertEquals(0, group().pendingCount)
        assertEquals(approved, group().rows.single().note)
        assertEquals(checked, result.note.steps)
        assertEquals(listOf("我的", "全部订单"), result.note.experienceSteps())
        assertEquals("点击「我的」 → 点击「收藏」", result.note.correctedRoute("我的 / 收藏"))
        assertNull(result.note.correctedRoute("我的 / 123456"))
        val legacy = result.note.copy(steps = emptyList(), text = "到「下载」：分类 → 下载")
        assertEquals(listOf("分类", "下载"), legacy.experienceSteps())
        assertEquals("到「收藏」：我的 → 收藏", legacy.correctedRoute("我的\n收藏"))
        assertTrue(legacy.copy(kind = AppNotes.Kind.fact).experienceSteps().isEmpty())
    }
}
