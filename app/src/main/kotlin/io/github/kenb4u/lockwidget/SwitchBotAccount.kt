package io.github.kenb4u.lockwidget

import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

/** アカウントに登録されているロック 1 台 */
data class AccountLock(val mac: String, val name: String, val model: String)

class CommunicationKey(val keyId: Byte, val key: ByteArray)

/**
 * SwitchBot アプリが使う API にログインし、ロックとの通信に使う暗号鍵を取り出す。
 * 公開されていない API で、仕様の出典は pySwitchbot の switchbot/devices/device.py
 */
class SwitchBotAccount private constructor(private val token: String, private val region: String) {

    fun locks(): List<AccountLock> =
        parseLocks(post("wonderlabs.$region", "wonder/device/v3/getdevice", JSONObject().put("required_type", "All"), token))

    fun communicationKey(mac: String): CommunicationKey {
        val request = JSONObject().put("device_mac", mac.replace(":", "")).put("keyType", "user")
        return parseCommunicationKey(post("wonderlabs.$region", "wonder/keys/v1/communicate", request, token))
    }

    companion object {
        /** SwitchBot の Android アプリに入っている値。利用者ごとの秘密ではない */
        private const val CLIENT_ID = "5nnwmhmsa9xxskm14hd85lm9bm"
        private const val API_SUCCESS = 100
        private const val TIMEOUT_MS = 10_000
        private const val DEFAULT_REGION = "us"
        private const val MAC_LENGTH = 12
        private const val KEY_LENGTH = 16

        fun login(email: String, password: String): SwitchBotAccount {
            val request = JSONObject()
                .put("clientId", CLIENT_ID)
                .put("username", email)
                .put("password", password)
                .put("grantType", "password")
                .put("verifyCode", "")
            val token = post("account", "account/api/v1/user/login", request, null).getString("access_token")
            val user = post("account", "account/api/v1/user/userinfo", JSONObject(), token)
            // 地域の無い古いアカウントは us に置かれている
            return SwitchBotAccount(token, user.optString("botRegion").ifEmpty { DEFAULT_REGION })
        }

        fun parseLocks(body: JSONObject): List<AccountLock> {
            val items = body.getJSONArray("Items")
            return (0 until items.length()).map(items::getJSONObject).mapNotNull { item ->
                val model = item.optJSONObject("device_detail")?.optString("device_type").orEmpty()
                val mac = item.optString("device_mac").replace(":", "").uppercase()
                if (model !in LockProtocol.SUPPORTED_MODELS || mac.length != MAC_LENGTH) return@mapNotNull null
                AccountLock(mac.chunked(2).joinToString(":"), item.optString("device_name").ifEmpty { model }, model)
            }
        }

        fun parseCommunicationKey(body: JSONObject): CommunicationKey {
            val json = body.getJSONObject("communicationKey")
            val keyId = json.getString("keyId").hexToByteArray()
            val key = json.getString("key").hexToByteArray()
            if (keyId.size != 1 || key.size != KEY_LENGTH) throw LockException("SwitchBot から届いた暗号鍵の形式が違います")
            return CommunicationKey(keyId[0], key)
        }

        /** 応答の外側の statusCode を確かめ、body を返す */
        fun parseResponse(text: String): JSONObject {
            val json = JSONObject(text)
            if (json.optInt("statusCode") != API_SUCCESS) {
                throw LockException("SwitchBot のエラー: ${json.optString("message")} (${json.optInt("statusCode")})")
            }
            return json.getJSONObject("body")
        }

        private fun post(subdomain: String, path: String, request: JSONObject, token: String?): JSONObject {
            val url = URI("https://$subdomain.api.switchbot.net/$path").toURL()
            val connection = url.openConnection() as HttpURLConnection
            try {
                connection.requestMethod = "POST"
                connection.connectTimeout = TIMEOUT_MS
                connection.readTimeout = TIMEOUT_MS
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                token?.let { connection.setRequestProperty("Authorization", it) }
                connection.outputStream.use { it.write(request.toString().toByteArray()) }
                val code = connection.responseCode
                if (code == HttpURLConnection.HTTP_UNAUTHORIZED || code == HttpURLConnection.HTTP_FORBIDDEN) {
                    throw LockException("ログインできませんでした。メールアドレスとパスワードを確かめてください")
                }
                if (code != HttpURLConnection.HTTP_OK) throw LockException("SwitchBot のサーバーのエラー (HTTP $code)")
                return parseResponse(connection.inputStream.bufferedReader().use { it.readText() })
            } catch (e: IOException) {
                throw LockException("SwitchBot のサーバーにつながりませんでした", e)
            } catch (e: JSONException) {
                throw LockException("SwitchBot からの応答を読めませんでした", e)
            } finally {
                connection.disconnect()
            }
        }
    }
}
