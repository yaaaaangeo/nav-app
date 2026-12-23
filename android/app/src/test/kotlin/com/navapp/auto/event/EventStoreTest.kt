package com.navapp.auto.event

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class EventStoreTest {

    @get:Rule val tmp = TemporaryFolder()

    private fun ev(id: String, vehicle: String = "토레스 3호차", time: String = "14:23:05", lat: Double? = 37.5123456, speed: Double? = 41.6) =
        EventStore.Event(id, vehicle, "2026-12-23", time, lat, lat?.let { 127.0345678 }, speed)

    @Test fun `누르는 순간 저장하고 나중에 글자와 음성을 채운다 — 다시 열어도 남는다`() {
        val f = File(tmp.root, "events.json")
        val s = EventStore(f)
        s.add(ev("a"))
        s.update("a") { it.copy(text = "택시가 우측에서 끼어들었어", status = EventStore.STATUS_DONE, audio = "event_a.wav") }
        val back = EventStore(f).get("a")!!
        assertEquals("택시가 우측에서 끼어들었어", back.text)
        assertEquals(EventStore.STATUS_DONE, back.status)
        assertEquals(37.5123456, back.lat!!, 1e-9)
    }

    @Test fun `시트는 Route Viewer 형식 — 차량 행, 빈 행, 머리글, 시각 순`() {
        val s = EventStore(File(tmp.root, "e.json"))
        s.add(ev("b", time = "15:00:00"))
        s.add(ev("a", time = "14:00:00", lat = null, speed = null))
        s.add(ev("c", vehicle = "토레스 1호차"))
        val sheet = s.sheetFor("토레스 3호차")!!
        val rows = sheet.getJSONArray("rows")
        assertEquals("차량", rows.getJSONArray(0).getString(0))
        assertEquals("토레스 3호차", rows.getJSONArray(0).getString(1))
        assertEquals(0, rows.getJSONArray(1).length())
        assertEquals(EventStore.HEADERS, (0 until 9).map { rows.getJSONArray(2).getString(it) })
        assertEquals(5, rows.length())
        val first = rows.getJSONArray(3)
        assertEquals("a", first.getString(1))
        assertEquals("—", first.getString(4))           // GPS 없음
        assertEquals("—", first.get(5).toString())     // 속도 없음
        val second = rows.getJSONArray(4)
        assertEquals("37.512346, 127.034568", second.getString(4))
        assertEquals(42L, (second.get(5) as Number).toLong())
        assertEquals(listOf("a", "b"), (0 until 2).map { sheet.getJSONArray("ids").getString(it) })
    }

    @Test fun `올린 이벤트는 다음 시트에 다시 넣지 않는다`() {
        val s = EventStore(File(tmp.root, "e.json"))
        s.add(ev("a")); s.add(ev("b"))
        assertEquals(1, s.markExported(listOf("a")))
        assertEquals(1, s.pendingCount("토레스 3호차"))
        s.markExported(listOf("b"))
        assertNull(s.sheetFor("토레스 3호차"))
        assertEquals(2, s.countOn("토레스 3호차", "2026-12-23"))   // 오늘 몇 번째인지는 올린 것도 센다
    }

    @Test fun `음성 업로드 대기 — 녹음 중이거나 음성이 없거나 이미 올린 것은 빼고`() {
        val s = EventStore(File(tmp.root, "e.json"))
        s.add(ev("rec"))                                                          // 녹음 중
        s.add(ev("noaudio").copy(status = EventStore.STATUS_SILENT))
        s.add(ev("ok").copy(status = EventStore.STATUS_DONE, audio = "x.wav"))
        s.add(ev("up").copy(status = EventStore.STATUS_DONE, audio = "y.wav", audioUploaded = true))
        assertEquals(listOf("ok"), s.audioPending("토레스 3호차").map { it.id })
    }

    @Test fun `손상된 파일은 지우지 않고 옆에 남긴 뒤 새로 시작한다`() {
        val f = File(tmp.root, "e.json")
        f.writeText("{망가짐")
        val s = EventStore(f)
        s.add(ev("a"))
        assertEquals(1, EventStore(f).all().size)
        assertTrue(tmp.root.listFiles()!!.any { it.name.startsWith("e.json.broken-") })
    }

    @Test fun `다 끝난 오래된 기록만 정리한다 — 안 올렸거나 음성이 남았으면 둔다`() {
        val s = EventStore(File(tmp.root, "e.json"))
        s.add(ev("old-done").copy(date = "2026-12-01", exported = true))
        s.add(ev("old-audio").copy(date = "2026-12-01", exported = true, audio = "a.wav"))
        s.add(ev("old-pending").copy(date = "2026-12-01"))
        s.add(ev("today").copy(exported = true))
        assertEquals(1, s.pruneDone("2026-12-21"))
        assertEquals(listOf("old-audio", "old-pending", "today"), s.all().map { it.id })
    }
}
