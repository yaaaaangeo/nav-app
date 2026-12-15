package com.navapp.auto.phone

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TripLogStoreTest {

    @get:Rule val tmp = TemporaryFolder()

    private fun row(id: String, time: String = "14:00:00") =
        JSONObject().put("_id", id).put("type", "gps").put("date", "2026-10-10").put("time", time).put("pos", "37.5, 127.0").toString()

    private fun ids(json: String) = JSONArray(json).let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("_id") } }

    @Test fun `선택한 기록만 삭제하고 내보내기 이후 기록은 남긴다`() {
        val f = File(tmp.root, "log.jsonl")
        val store = TripLogStore(f)
        store.append(row("002")); store.append(row("003")); store.append(row("001"))
        assertEquals(2, store.deleteIds(setOf("002", "003")))
        assertEquals(listOf("001"), ids(TripLogStore(f).allJson()))
    }

    @Test fun `붙이고 읽기 — _id 순서, 내용 그대로`() {
        val s = TripLogStore(File(tmp.root, "log.jsonl"))
        s.append(row("1760100000002_b", "14:00:02"))
        s.append(row("1760100000001_a", "14:00:01"))
        assertEquals(2, s.count())
        assertEquals(listOf("1760100000001_a", "1760100000002_b"), ids(s.allJson()))
        assertEquals("14:00:02", JSONArray(s.allJson()).getJSONObject(1).getString("time"))
    }

    @Test fun `앱을 다시 켜도(새 객체) 파일에서 그대로 읽는다`() {
        val f = File(tmp.root, "log.jsonl")
        TripLogStore(f).apply { append(row("1760100000001_a")); append(row("1760100000002_b")) }
        assertEquals(listOf("1760100000001_a", "1760100000002_b"), ids(TripLogStore(f).allJson()))
    }

    @Test fun `업로드 뒤 리셋 — upTo 까지만 지우고 그 뒤 기록은 남긴다 (다시 읽어도 같다)`() {
        val f = File(tmp.root, "log.jsonl")
        val s = TripLogStore(f)
        listOf("1760100000001_a", "1760100000002_b", "1760100000105_c").forEach { s.append(row(it)) }
        assertEquals(2, s.deleteUpTo("1760100000002_b"))
        assertEquals(listOf("1760100000105_c"), ids(s.allJson()))
        assertEquals(listOf("1760100000105_c"), ids(TripLogStore(f).allJson()))
        assertEquals(0, s.deleteUpTo("1760100000002_b"))     // 두 번 불러도 더 지우지 않는다
    }

    @Test fun `잘린 마지막 줄·깨진 행은 건너뛴다`() {
        val f = File(tmp.root, "log.jsonl")
        f.writeText(row("1760100000001_a") + "\n" + "{\"_id\":\"17601000000")   // 쓰다가 꺼짐
        val s = TripLogStore(f)
        assertEquals(1, s.count())
        assertFalse(s.append("깨진 행"))
        assertTrue(s.append(row("1760100000003_c")))
        assertEquals(listOf("1760100000001_a", "1760100000003_c"), ids(TripLogStore(f).allJson()))
    }

    @Test fun `바꿔 끼우다 꺼져 임시 파일만 남았어도 되살린다`() {
        val f = File(tmp.root, "log.jsonl")
        File(f.path + ".tmp").writeText(row("1760100000105_c") + "\n")
        assertEquals(listOf("1760100000105_c"), ids(TripLogStore(f).allJson()))
    }

    @Test fun `같은 행을 연달아 두 번 받으면 하나만, 전체 지우기`() {
        val s = TripLogStore(File(tmp.root, "log.jsonl"))
        s.append(row("1760100000001_a")); s.append(row("1760100000001_a"))
        assertEquals(1, s.count())
        s.clear()
        assertEquals(0, s.count())
        assertEquals("[]", s.allJson())
    }

    @Test fun `하루치(1초 × 86,400행)도 붙이기·읽기가 된다`() {
        val s = TripLogStore(File(tmp.root, "log.jsonl"))
        val t0 = System.nanoTime()
        for (i in 0 until 86_400) s.append(row("${1760100000000L + i * 1000L}_x"))
        val all = s.allJson()
        assertEquals(86_400, JSONArray(all).length())
        assertTrue("너무 느림", (System.nanoTime() - t0) / 1e9 < 30)
    }
}
