package io.github.kenb4u.lockwidget

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SwitchBotAccountTest {
    @Test
    fun picksOnlySupportedLocks() {
        val body = JSONObject(
            """{"Items":[
            {"device_mac":"aabbccddeeff","device_name":"玄関","device_detail":{"device_type":"WoLock"}},
            {"device_mac":"112233445566","device_name":"カーテン","device_detail":{"device_type":"WoCurtain"}},
            {"device_name":"壊れた項目"}]}""",
        )
        assertEquals(listOf(AccountLock("AA:BB:CC:DD:EE:FF", "玄関", "WoLock")), SwitchBotAccount.parseLocks(body))
    }

    @Test
    fun readsCommunicationKey() {
        val body = JSONObject("""{"communicationKey":{"keyId":"ab","key":"00112233445566778899aabbccddeeff"}}""")
        val key = SwitchBotAccount.parseCommunicationKey(body)
        assertEquals(0xab.toByte(), key.keyId)
        assertEquals("00112233445566778899aabbccddeeff", key.key.toHexString())
    }

    @Test
    fun rejectsMalformedCommunicationKey() {
        val body = JSONObject("""{"communicationKey":{"keyId":"ab","key":"0011"}}""")
        assertThrows(LockException::class.java) { SwitchBotAccount.parseCommunicationKey(body) }
    }

    @Test
    fun reportsServerMessage() {
        val error = assertThrows(LockException::class.java) {
            SwitchBotAccount.parseResponse("""{"statusCode":2001,"message":"wrong password","body":{}}""")
        }
        assertTrue(error.message!!.contains("wrong password"))
    }

    @Test
    fun returnsBodyOnSuccess() {
        assertEquals("x", SwitchBotAccount.parseResponse("""{"statusCode":100,"body":{"a":"x"}}""").getString("a"))
    }
}
