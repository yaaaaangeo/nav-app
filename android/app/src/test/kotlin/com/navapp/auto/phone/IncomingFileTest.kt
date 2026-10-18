package com.navapp.auto.phone

import com.navapp.auto.data.RoutePackage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File

/** 카카오톡·Quick Share 등에서 받은 경로 파일 읽기 */
class IncomingFileTest {

    private val sample = File("../../tests/fixtures/route_package_sample.json").readText()

    @Test
    fun `받은 파일을 그대로 읽으면 보조자와 같은 검증 코드`() {
        val text = IncomingFile.readText(ByteArrayInputStream(sample.toByteArray()), RoutePackage.MAX_BYTES)
        val created = java.time.Instant.parse(org.json.JSONObject(text).getString("createdAt")).toEpochMilli()
        val a = RoutePackage.parse(sample, created + 1000)
        val b = RoutePackage.parse(text, created + 1000)
        assertEquals(a.sha256, b.sha256)
        assertEquals(a.code, b.code)
    }

    @Test
    fun `앞에 BOM 이 붙어 와도 읽는다`() {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + sample.toByteArray()
        val text = IncomingFile.readText(ByteArrayInputStream(bom), RoutePackage.MAX_BYTES)
        assertTrue(text.startsWith("{"))
    }

    @Test
    fun `크기 제한을 넘으면 끝까지 읽지 않고 거부`() {
        try {
            IncomingFile.readText(ByteArrayInputStream(ByteArray(2 * 1024 * 1024)), 1024 * 1024)
            fail("받으면 안 됩니다")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("너무 큽니다"))
        }
    }
}
