package io.github.kenb4u.lockwidget

import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** 利用者に見せる文を message に持つ失敗 */
class LockException(message: String, cause: Throwable? = null) : Exception(message, cause)

enum class LockAction { LOCK, UNLOCK }

/** 並び順がロックの返す値（0〜7）と一致する */
enum class LockStatus {
    LOCKED,
    UNLOCKED,
    LOCKING,
    UNLOCKING,
    LOCKING_BLOCKED,
    UNLOCKING_BLOCKED,
    NOT_FULLY_LOCKED,
    HALF_LOCKED,
}

/**
 * SwitchBot ロック（WoLock / WoLockLite）の BLE のコマンド。
 * 仕様の出典は pySwitchbot の switchbot/devices/lock.py と device.py
 */
object LockProtocol {
    val SUPPORTED_MODELS = setOf("WoLock", "WoLockLite")

    /** すべてのコマンドの先頭に付く 1 バイト。ここだけは暗号化しない */
    const val HEADER: Byte = 0x57

    val COMMAND_STATUS = "0f4f8101".hexToByteArray()
    private val COMMAND_LOCK = "0f4e01011000".hexToByteArray()
    private val COMMAND_UNLOCK = "0f4e01011080".hexToByteArray()
    private val COMMAND_GET_IV = "0f2103".hexToByteArray()

    /** 1 は成功、6 は成功したが電池の残りが少ない */
    private val SUCCESS_CODES = setOf<Byte>(1, 6)
    private const val STATUS_SHIFT = 4
    private const val STATUS_MASK = 0b111

    fun command(action: LockAction): ByteArray = when (action) {
        LockAction.LOCK -> COMMAND_LOCK
        LockAction.UNLOCK -> COMMAND_UNLOCK
    }

    fun target(action: LockAction): LockStatus = when (action) {
        LockAction.LOCK -> LockStatus.LOCKED
        LockAction.UNLOCK -> LockStatus.UNLOCKED
    }

    /** 接続のたびに変わる IV をもらう、暗号化しない要求 */
    fun ivRequest(keyId: Byte): ByteArray = byteArrayOf(HEADER, 0, 0, 0) + COMMAND_GET_IV + keyId

    fun isSuccess(response: ByteArray): Boolean = response.isNotEmpty() && response[0] in SUCCESS_CODES

    /** 状態の問い合わせへの、復号済みの応答（先頭は結果コード）を読む */
    fun parseStatus(response: ByteArray): LockStatus {
        if (!isSuccess(response) || response.size < 2) {
            throw LockException("鍵の状態を読めませんでした")
        }
        return LockStatus.entries[(response[1].toInt() shr STATUS_SHIFT) and STATUS_MASK]
    }
}

/** 1 回の接続の間だけ使う暗号。IV の要求への応答から作る */
class LockCipher(key: ByteArray, private val keyId: Byte, ivResponse: ByteArray) {
    private enum class Mode(val ivLength: Int) { CTR(16), GCM(12) }

    private val keySpec = SecretKeySpec(key, "AES")
    private val mode: Mode
    private var iv: ByteArray

    init {
        if (ivResponse.size < IV_OFFSET + Mode.CTR.ivLength || ivResponse[0] != IV_SUCCESS) {
            throw LockException("鍵との暗号通信を始められませんでした")
        }
        mode = when (ivResponse[MODE_OFFSET].toInt()) {
            0 -> Mode.CTR
            1 -> Mode.GCM
            else -> throw LockException("この鍵の暗号方式には対応していません")
        }
        iv = ivResponse.copyOfRange(IV_OFFSET, IV_OFFSET + mode.ivLength)
    }

    /** 送る形（ヘッダー、鍵の番号、2 バイトの検査値、暗号文）にする */
    fun encrypt(command: ByteArray): ByteArray {
        val (check, body) = when (mode) {
            Mode.CTR -> iv.copyOf(CHECK_LENGTH) to ctr(iv, command)

            Mode.GCM -> {
                // run の中では iv が Cipher.getIV() を指すので、外で作る
                val parameters = GCMParameterSpec(GCM_TAG_BITS, iv)
                val sealed = Cipher.getInstance("AES/GCM/NoPadding").run {
                    init(Cipher.ENCRYPT_MODE, keySpec, parameters)
                    doFinal(command)
                }
                val tag = sealed.copyOfRange(command.size, command.size + CHECK_LENGTH)
                tag to sealed.copyOf(command.size)
            }
        }
        return byteArrayOf(LockProtocol.HEADER, keyId) + check + body
    }

    /** 応答を復号し、結果コード 1 バイトと中身をつなげて返す。コマンド 1 つにつき 1 回だけ呼ぶ */
    fun decrypt(response: ByteArray): ByteArray {
        if (response.size < IV_OFFSET) throw LockException("鍵からの応答が短すぎます")
        val body = response.copyOfRange(IV_OFFSET, response.size)
        val plain = when (mode) {
            Mode.CTR -> ctr(iv, body)

            // 応答には検査値が 2 バイトしか無く GCM として検証できない。GCM の本文は、
            // カウンターが 2 から始まる CTR と同じなので、CTR で復号する
            Mode.GCM -> ctr(iv + byteArrayOf(0, 0, 0, 2), body).also { iv = increment(iv) }
        }
        return byteArrayOf(response[0]) + plain
    }

    private fun ctr(counter: ByteArray, data: ByteArray): ByteArray = Cipher.getInstance("AES/CTR/NoPadding").run {
        init(Cipher.ENCRYPT_MODE, keySpec, IvParameterSpec(counter))
        doFinal(data)
    }

    private fun increment(value: ByteArray): ByteArray {
        val next = value.copyOf()
        for (i in next.indices.reversed()) {
            next[i]++
            if (next[i] != 0.toByte()) break
        }
        return next
    }

    private companion object {
        const val IV_SUCCESS: Byte = 1
        const val MODE_OFFSET = 2
        const val IV_OFFSET = 4
        const val CHECK_LENGTH = 2
        const val GCM_TAG_BITS = 128
    }
}
