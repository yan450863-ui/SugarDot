package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.session.PendingQuestion.Question
import org.junit.Assert.*
import org.junit.Test

class QuestionAnswersTest {
    private val questions = listOf("a", "b", "c").map {
        Question(it, null, it, null, emptyList(), multi = it == "b")
    }
    private val form = QuestionAnswers(questions)
    private var sent: Map<String, Pair<List<String>, String?>>? = null
    private fun advance(skip: Boolean = false) = form.advance(skip) { sent = it }

    @Test fun skipIsLocalAndKeepsEarlierAnswers() {
        form.choose("one")
        advance()
        form.choose("two")
        form.choose("three")
        advance(skip = true)
        assertEquals(2, form.page)
        assertNull(sent)
        form.type("my answer")
        advance()
        assertEquals(listOf("one"), sent!!["a"]!!.first)
        assertEquals(emptyList<String>() to null, sent!!["b"])
        assertEquals("my answer", sent!!["c"]!!.second)
    }

    @Test fun backCanFillSkippedAnswerWithoutChangingFollowingAnswers() {
        form.type("discard")
        advance(skip = true)
        form.choose("two")
        form.choose("three")
        form.back()
        assertFalse(form.answered)
        advance()
        assertEquals(0, form.page)
        form.choose("one")
        advance()
        assertEquals(listOf("two", "three"), form.selected)
        advance()
        form.type("discard too")
        advance(skip = true)
        assertEquals(listOf("one"), sent!!["a"]!!.first)
        assertEquals(listOf("two", "three"), sent!!["b"]!!.first)
        assertEquals(emptyList<String>() to null, sent!!["c"])
    }

    @Test fun noImplicitSelectionOrCustomAnswerOnSkip() {
        repeat(3) { advance(skip = true) }
        assertEquals(listOf("a", "b", "c"), sent!!.keys.toList())
        assertTrue(sent!!.values.all { it.first.isEmpty() && it.second == null })
    }

    @Test fun customAndSuggestedAnswersReplaceEachOther() {
        form.choose("recommended")
        form.type("different")
        assertTrue(form.selected.isEmpty())
        form.choose("other")
        assertEquals("", form.custom)
        assertEquals(listOf("other"), form.selected)
    }
}
