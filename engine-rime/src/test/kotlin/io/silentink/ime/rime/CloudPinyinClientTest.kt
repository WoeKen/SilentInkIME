package io.silentink.ime.rime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudPinyinClientTest {

    @Test
    fun strictPinyinSanitizationRejectsNonPinyinAndSecrets() {
        assertEquals("laosouxiwantong", CloudPinyinClient.sanitizePinyinOnly("laosouxiwantong"))
        assertEquals("nizhidaowozaiganma", CloudPinyinClient.sanitizePinyinOnly("NiZhiDaoWoZaiGanMa"))

        // Reject single char, digits, passwords, URLs, emails, spaces, Chinese, over-long strings
        assertNull(CloudPinyinClient.sanitizePinyinOnly("a"))
        assertNull(CloudPinyinClient.sanitizePinyinOnly("123456"))
        assertNull(CloudPinyinClient.sanitizePinyinOnly("P@ssw0rd!"))
        assertNull(CloudPinyinClient.sanitizePinyinOnly("user@gmail.com"))
        assertNull(CloudPinyinClient.sanitizePinyinOnly("https://example.com"))
        assertNull(CloudPinyinClient.sanitizePinyinOnly("ni hao"))
        assertNull(CloudPinyinClient.sanitizePinyinOnly("老叟"))
        assertNull(CloudPinyinClient.sanitizePinyinOnly("a".repeat(49)))
    }

    @Test
    fun parsesGoogleInputToolsJsonPayloadsAccurately() {
        val client = CloudPinyinClient()

        val payload1 = """["SUCCESS",[["laosouxiwantong",["老叟戏顽童","老","捞","劳","牢"],[],{"annotation":["lao sou xi wan tong","lao","lao","lao","lao"],"candidate_type":[0,0,0,0,0],"lc":["16 16 16 16 16","16","16","16","16"],"matched_length":[15,3,3,3,3]}]]]"""
        val res1 = client.parseGoogleInputToolsResponse(payload1, expectedQueryLen = 15)
        assertTrue(res1.isNotEmpty())
        assertEquals("老叟戏顽童", res1.first().text)
        assertEquals(CandidateSource.CLOUD, res1.first().source)
        assertEquals("☁", res1.first().comment)
        assertEquals(15, res1.first().consumedLength)

        val payload2 = """["SUCCESS",[["mingtianwanshangqidianbanzaijingdongmaigeerji",["明天晚上七点半在京东买个耳机","明天","名"],[],{"matched_length":[45,8,4]}]]]"""
        val res2 = client.parseGoogleInputToolsResponse(payload2, expectedQueryLen = 45)
        assertEquals("明天晚上七点半在京东买个耳机", res2.first().text)
        assertEquals(45, res2.first().consumedLength)

        // Malformed or error payloads return empty cleanly
        assertTrue(client.parseGoogleInputToolsResponse("""["FAILED",[]]""", 5).isEmpty())
        assertTrue(client.parseGoogleInputToolsResponse("not json", 5).isEmpty())
        assertTrue(client.parseGoogleInputToolsResponse("", 5).isEmpty())
    }
}
