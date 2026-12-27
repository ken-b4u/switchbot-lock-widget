package io.github.kenb4u.lockwidget

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.util.Log
import java.io.Closeable
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * ロックとの BLE の接続 1 回分。応答を待って止まるので、メインスレッドで使わない。
 * BLUETOOTH_CONNECT / BLUETOOTH_SCAN の許可は、呼び出し側が先に確かめる
 */
@SuppressLint("MissingPermission")
class LockConnection private constructor(context: Context, device: BluetoothDevice, key: CommunicationKey) : Closeable {
    private sealed interface Event {
        data object Connected : Event
        data class Disconnected(val status: Int) : Event
        data class Completed(val status: Int) : Event
        class Received(val value: ByteArray) : Event
    }

    private val events = LinkedBlockingQueue<Event>()
    private val gatt: BluetoothGatt
    private lateinit var writer: BluetoothGattCharacteristic
    private lateinit var cipher: LockCipher

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> events.put(Event.Connected)
                BluetoothProfile.STATE_DISCONNECTED -> events.put(Event.Disconnected(status))
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) = events.put(Event.Completed(status))

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) =
            events.put(Event.Completed(status))

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) =
            events.put(Event.Received(value))
    }

    init {
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            ?: throw LockException("Bluetooth を使えません")
        try {
            await<Event.Connected>(CONNECT_TIMEOUT_MS)
            check(gatt.discoverServices())
            awaitCompletion()
            val service = gatt.getService(SERVICE) ?: throw LockException("SwitchBot のロックではない機器です")
            writer = service.getCharacteristic(WRITE)
            subscribe(service.getCharacteristic(NOTIFY))
            cipher = LockCipher(key.key, key.keyId, exchange(LockProtocol.ivRequest(key.keyId)))
        } catch (e: Exception) {
            close()
            throw e
        }
    }

    fun status(): LockStatus = LockProtocol.parseStatus(send(LockProtocol.COMMAND_STATUS))

    /** 鍵を動かし、目的の状態で止まったことを確かめてから戻る */
    fun operate(action: LockAction) {
        val target = LockProtocol.target(action)
        if (status() == target) return
        if (!LockProtocol.isSuccess(send(LockProtocol.command(action)))) throw LockException("鍵が操作を受け付けませんでした")

        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(MOVE_TIMEOUT_MS)
        while (System.nanoTime() < deadline) {
            Thread.sleep(POLL_INTERVAL_MS)
            when (status()) {
                target -> return

                LockStatus.LOCKING_BLOCKED, LockStatus.UNLOCKING_BLOCKED ->
                    throw LockException("鍵が途中で止まりました。ドアを確かめてください")

                else -> Unit
            }
        }
        throw LockException("鍵が動いたことを確かめられませんでした。ドアを確かめてください")
    }

    override fun close() {
        gatt.disconnect()
        gatt.close()
    }

    private fun send(command: ByteArray): ByteArray = cipher.decrypt(exchange(cipher.encrypt(command)))

    private fun exchange(request: ByteArray): ByteArray {
        val result = gatt.writeCharacteristic(writer, request, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
        if (result != BluetoothStatusCodes.SUCCESS) throw LockException("鍵に送信できませんでした ($result)")
        return await<Event.Received>(RESPONSE_TIMEOUT_MS).value
    }

    private fun subscribe(characteristic: BluetoothGattCharacteristic) {
        check(gatt.setCharacteristicNotification(characteristic, true))
        val result = gatt.writeDescriptor(
            characteristic.getDescriptor(CLIENT_CONFIG),
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE,
        )
        if (result != BluetoothStatusCodes.SUCCESS) throw LockException("鍵からの通知を受け取れません ($result)")
        awaitCompletion()
    }

    private fun awaitCompletion() {
        val status = await<Event.Completed>(RESPONSE_TIMEOUT_MS).status
        if (status != BluetoothGatt.GATT_SUCCESS) throw LockException("鍵との通信に失敗しました ($status)")
    }

    private inline fun <reified T : Event> await(timeoutMs: Long): T {
        val event = events.poll(timeoutMs, TimeUnit.MILLISECONDS)
            ?: throw LockException("鍵から応答がありません。近くにいるか確かめてください")
        if (event is Event.Disconnected) throw LockException("鍵との接続が切れました (${event.status})")
        return event as? T ?: error("想定外の順番の応答: $event")
    }

    companion object {
        private const val TAG = "LockConnection"
        private const val CONNECT_TIMEOUT_MS = 8_000L
        private const val RESPONSE_TIMEOUT_MS = 5_000L
        private const val MOVE_TIMEOUT_MS = 12_000L
        private const val POLL_INTERVAL_MS = 400L
        private const val SCAN_TIMEOUT_MS = 15_000L

        private const val MANUFACTURER_ID = 2409
        private const val MAC_BYTES = 6
        private val SERVICE = UUID.fromString("cba20d00-224d-11e6-9fb8-0002a5d5c51b")
        private val WRITE = UUID.fromString("cba20002-224d-11e6-9fb8-0002a5d5c51b")
        private val NOTIFY = UUID.fromString("cba20003-224d-11e6-9fb8-0002a5d5c51b")
        private val CLIENT_CONFIG = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        fun open(context: Context, lock: RegisteredLock): LockConnection {
            val adapter = adapter(context)
            val device = adapter.getRemoteLeDevice(lock.mac, lock.addressType)
            return try {
                LockConnection(context, device, lock.key)
            } catch (e: LockException) {
                // BLE の接続は、電波の具合で最初の 1 回だけ失敗することがある。まだ鍵は動かしていないので、やり直してよい
                Log.w(TAG, "接続をやり直す", e)
                LockConnection(context, device, lock.key)
            }
        }

        /** 近くにあるロックを MAC アドレスで探す。広告データの先頭 6 バイトが MAC アドレス */
        fun find(context: Context, mac: String): BluetoothDevice {
            val scanner = adapter(context).bluetoothLeScanner ?: throw LockException("Bluetooth が OFF です")
            val found = LinkedBlockingQueue<Result<BluetoothDevice>>()
            val callback = object : ScanCallback() {
                override fun onScanResult(callbackType: Int, result: ScanResult) {
                    found.offer(Result.success(result.device))
                }

                override fun onScanFailed(errorCode: Int) {
                    found.offer(Result.failure(LockException("Bluetooth の検索に失敗しました ($errorCode)")))
                }
            }
            val address = mac.replace(":", "").hexToByteArray()
            val filter = ScanFilter.Builder()
                .setManufacturerData(MANUFACTURER_ID, address, ByteArray(MAC_BYTES) { -1 })
                .build()
            val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
            scanner.startScan(listOf(filter), settings, callback)
            try {
                return found.poll(SCAN_TIMEOUT_MS, TimeUnit.MILLISECONDS)?.getOrThrow()
                    ?: throw LockException("近くに鍵が見つかりません。鍵のそばでやり直してください")
            } finally {
                scanner.stopScan(callback)
            }
        }

        private fun adapter(context: Context) = context.getSystemService(BluetoothManager::class.java).adapter?.takeIf { it.isEnabled }
            ?: throw LockException("Bluetooth が OFF です")
    }
}
