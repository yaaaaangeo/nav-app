package com.navapp.auto.event

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class EventWordsTest {
    @Test fun `저장소의 event_words_json — 유형 단어와 방향 말을 겹치지 않게 모두 읽는다`() {
        val f = listOf(File("../../event_words.json"), File("../event_words.json"), File("event_words.json")).first { it.isFile }
        val words = EventWords.parse(f.readText(Charsets.UTF_8))
        assertTrue(words.size >= 150)
        assertTrue("칼치기" in words && "라바콘" in words && "지하차도" in words)
        assertEquals(words.size, words.toSet().size)
    }

    @Test fun `빈칸과 중복은 뺀다`() {
        val w = EventWords.parse("""{"groups":[{"type":"a","words":["끼어들기"," ","끼어들기"]}],"positions":["좌측"],"places":["청담동"]}""")
        assertEquals(listOf("끼어들기", "좌측", "청담동"), w)
    }
}
