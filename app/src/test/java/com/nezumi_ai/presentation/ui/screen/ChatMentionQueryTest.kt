package com.nezumi_ai.presentation.ui.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertNull
import org.junit.Test

class ChatMentionQueryTest {
    @Test
    fun findsSlashAndAtQueriesAtTheCursor() {
        assertEquals(MentionQuery(5, 11, "skill"), findMentionQuery("text /skill", 11))
        assertEquals(MentionQuery(5, 10, "tool"), findMentionQuery("text @tool", 10))
    }

    @Test
    fun ignoresTriggersThatAreNotAtTheCurrentWord() {
        assertNull(findMentionQuery("path/to/file", 12))
        assertNull(findMentionQuery("text @tool tail", 15))
    }

    @Test
    fun supportsTriggerAtStartAndRejectsInvalidCursor() {
        assertEquals(MentionQuery(0, 1, ""), findMentionQuery("/", 1))
        assertNull(findMentionQuery("@tool", 6))
    }

    @Test
    fun emptyFilterShowsEveryOptionAndPartialFilterMatchesNames() {
        val skill = ChatMentionOption("スキル", "review", "skill review", "review-code")
        val tool = ChatMentionOption("ツール", "現在時刻", "Tool getCurrentTime", "getCurrentTime")
        val options = listOf(skill, tool)

        assertEquals(options, filterMentionOptions("", options))
        assertEquals(listOf(tool), filterMentionOptions("current", options))
    }

    @Test
    fun manualSlashNameResolvesToOneExactOptionOnly() {
        val skill = ChatMentionOption("スキル", "review", "skill review")
        val tool = ChatMentionOption("ツール", "現在時刻", "Tool getCurrentTime")

        assertSame(skill, resolveExactMention("review", listOf(skill, tool)))
        assertSame(tool, resolveExactMention("GETCURRENTTIME", listOf(skill, tool)))
        assertNull(resolveExactMention("rev", listOf(skill, tool)))
        assertNull(resolveExactMention("same", listOf(skill, skill.copy(kind = "ツール"))))
    }
}
