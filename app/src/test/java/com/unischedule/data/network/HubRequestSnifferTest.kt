package com.unischedule.data.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HubRequestSnifferTest {

    @Test
    fun `课表XHR地址被识别`() {
        assertTrue(HubRequestSniffer.isCandidate("https://hub.hust.edu.cn/api/kb/query?date=2026-12-22"))
        assertTrue(HubRequestSniffer.isCandidate("https://hub.hust.edu.cn/teach/schedule/dayList?day=2026-12-22"))
        assertTrue(HubRequestSniffer.isCandidate("http://hub.hust.edu.cn/jx/lesson/query?rq=2026-12-22"))
    }

    @Test
    fun `静态资源与认证页不捕获`() {
        assertFalse(HubRequestSniffer.isCandidate(""))
        assertFalse(HubRequestSniffer.isCandidate("https://hub.hust.edu.cn/js/app.js?t=1"))
        assertFalse(HubRequestSniffer.isCandidate("https://hub.hust.edu.cn/css/main.css"))
        assertFalse(HubRequestSniffer.isCandidate("https://hub.hust.edu.cn/images/logo.png"))
        assertFalse(HubRequestSniffer.isCandidate("https://hub.hust.edu.cn/cas/login?service=hub"))
        assertFalse(HubRequestSniffer.isCandidate("https://hub.hust.edu.cn/hustpass.jsp"))
        assertFalse(HubRequestSniffer.isCandidate("ftp://hub.hust.edu.cn/api/kb/query"))
    }

    @Test
    fun `具体日期替换为占位符`() {
        assertEquals(
            "https://hub.hust.edu.cn/api/kb/query?date={date}",
            HubRequestSniffer.toDateTemplate("https://hub.hust.edu.cn/api/kb/query?date=2026-12-22")
        )
        assertEquals(
            "https://hub.hust.edu.cn/api/kb/week?from={date}&to={date}",
            HubRequestSniffer.toDateTemplate("https://hub.hust.edu.cn/api/kb/week?from=2026-09-01&to=2027-01-10")
        )
    }
}
