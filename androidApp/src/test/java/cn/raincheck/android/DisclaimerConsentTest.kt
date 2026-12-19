package cn.raincheck.android

import cn.raincheck.android.data.DisclaimerConsent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DisclaimerConsentTest {
    private val notice = "# RainCheck 免责声明\n\n## 作者免责声明\n正文"

    @Test fun onlyExplicitAcceptanceUnlocksTheCurrentNotice() {
        var saved: String? = null
        var writes = 0
        fun launch(markdown: String = notice) = DisclaimerConsent(markdown, saved) {
            writes++
            saved = it
        }
        assertFalse(launch().accepted)
        assertNull(saved)
        val reopened = launch()
        assertFalse(reopened.accepted)
        reopened.accept()
        reopened.accept()
        assertTrue(reopened.accepted)
        assertEquals(1, writes)
        assertTrue(launch().accepted)
        assertTrue(launch(notice.replace("\n", "\r\n")).accepted)
        assertFalse(launch(notice + "已更新").accepted)
        assertEquals(1, writes)
    }

    @Test fun missingOrInvalidNoticeCannotBeAccepted() {
        for (text in listOf(null, "", "   ", "# 只有标题", "缺少标题\n正文")) {
            val consent = DisclaimerConsent(text, null) { error("Invalid notice saved") }
            consent.accept()
            assertFalse(consent.accepted)
            assertTrue(consent.lines.isEmpty())
        }
    }
}
