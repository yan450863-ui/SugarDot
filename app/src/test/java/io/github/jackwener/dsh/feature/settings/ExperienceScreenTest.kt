package io.github.jackwener.dsh.feature.settings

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

    @Test fun tabsAndAppGroupsKeepDisabledSavedAndMoveOldVersionsToPending() {
        val store = AppNotes(temporary.root.resolve("notes.json"), { if (it == pkg) "2" else null })
        val saved = AppNotes.Note("saved", pkg, "2", "订单入口", AppNotes.Kind.entry, 1, 3, approved = true, enabled = false)
        val old = saved.copy(id = "old", appVersion = "1", createdAt = 4)
        val unknown = saved.copy(id = "missing", pkg = "example.missing")
        val suggestion = saved.copy(id = "new", approved = false, createdAt = 5)
        val library = ExperienceLibrary(listOf(saved, old, unknown, suggestion), store) { "同名应用" }

        assertEquals(listOf("待确认", "已保存", "学习"), ExperienceTab.entries.map { it.title })
        assertEquals(listOf(suggestion, old, unknown), library.pending.map { it.note })
        assertEquals(listOf(saved), library.saved.map { it.note })
        assertFalse(library.pending.first().stale)
        assertTrue(library.pending.drop(1).all { it.stale })
        assertEquals(listOf(pkg, unknown.pkg), library.groups.map { it.key.pkg })
        assertEquals(listOf(suggestion, old, saved), library.groups.first().value.map { it.note })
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
        val library = ExperienceLibrary(store.all.value, store) { "商城" }
        assertEquals(result.note, library.pending.single().note)
        assertTrue(library.saved.isEmpty())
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
