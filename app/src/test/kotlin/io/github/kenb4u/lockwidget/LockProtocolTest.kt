package io.github.kenb4u.lockwidget

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** 暗号の期待値は、同じ鍵と IV を pySwitchbot に与えて出した値 */
class LockProtocolTest {
    private val key = "00112233445566778899aabbccddeeff".hexToByteArray()
    private val ctrIv = "01000000101112131415161718191a1b1c1d1e1f".hexToByteArray()
    private val gcmIv = "01000100101112131415161718191a1b00000000".hexToByteArray()
    private val response = "01000000a1b2c3d4e5f6".hexToByteArray()

    private fun cipher(ivResponse: ByteArray) = LockCipher(key, 0xab.toByte(), ivResponse)

    @Test
    fun ctrMatchesReference() {
        val cipher = cipher(ctrIv)
        assertEquals("57ab1011ecf3ad7c", cipher.encrypt(LockProtocol.COMMAND_STATUS).toHexString())
        assertEquals("01420eefa96b3f", cipher.decrypt(response).toHexString())
        assertEquals("57ab1011ecf22d7c9ec9", cipher.encrypt(LockProtocol.command(LockAction.LOCK)).toHexString())
        assertEquals("01420eefa96b3f", cipher.decrypt(response).toHexString())
    }

    @Test
    fun gcmMatchesReferenceAndAdvancesIv() {
        val cipher = cipher(gcmIv)
        assertEquals("57ab79bb870ba802", cipher.encrypt(LockProtocol.COMMAND_STATUS).toHexString())
        assertEquals("0129f6ead7c93d", cipher.decrypt(response).toHexString())
        assertEquals("57abb9c87afbac542b5e", cipher.encrypt(LockProtocol.command(LockAction.LOCK)).toHexString())
        assertEquals("01d4076e81dea8", cipher.decrypt(response).toHexString())
    }

    @Test
    fun rejectsBrokenIvResponse() {
        assertThrows(LockException::class.java) { cipher(byteArrayOf(1, 0, 0, 0)) }
        assertThrows(LockException::class.java) { cipher(ctrIv.copyOf().also { it[0] = 7 }) }
        assertThrows(LockException::class.java) { cipher(ctrIv.copyOf().also { it[2] = 9 }) }
    }

    @Test
    fun rejectsShortResponse() {
        assertThrows(LockException::class.java) { cipher(ctrIv).decrypt(byteArrayOf(7)) }
    }

    @Test
    fun buildsIvRequest() {
        assertEquals("570000000f2103ab", LockProtocol.ivRequest(0xab.toByte()).toHexString())
    }

    @Test
    fun lockAndUnlockAreDifferentCommands() {
        assertArrayEquals("0f4e01011000".hexToByteArray(), LockProtocol.command(LockAction.LOCK))
        assertArrayEquals("0f4e01011080".hexToByteArray(), LockProtocol.command(LockAction.UNLOCK))
        assertEquals(LockStatus.LOCKED, LockProtocol.target(LockAction.LOCK))
        assertEquals(LockStatus.UNLOCKED, LockProtocol.target(LockAction.UNLOCK))
    }

    @Test
    fun readsStatusFromUpperBits() {
        val expected = mapOf(
            0x80 to LockStatus.LOCKED,
            0x94 to LockStatus.UNLOCKED,
            0xa0 to LockStatus.LOCKING,
            0xd0 to LockStatus.UNLOCKING_BLOCKED,
        )
        expected.forEach { (byte, status) -> assertEquals(status, LockProtocol.parseStatus(byteArrayOf(1, byte.toByte(), 0))) }
        assertEquals(LockStatus.LOCKED, LockProtocol.parseStatus(byteArrayOf(6, 0x80.toByte())))
    }

    @Test
    fun rejectsFailedStatusResponse() {
        assertThrows(LockException::class.java) { LockProtocol.parseStatus(byteArrayOf(3, 0)) }
        assertThrows(LockException::class.java) { LockProtocol.parseStatus(byteArrayOf(1)) }
        assertThrows(LockException::class.java) { LockProtocol.parseStatus(byteArrayOf()) }
    }
}
