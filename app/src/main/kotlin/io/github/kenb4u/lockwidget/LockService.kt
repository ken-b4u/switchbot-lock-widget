package io.github.kenb4u.lockwidget

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.widget.Toast
import kotlin.concurrent.thread

/**
 * ウィジェットのボタンを受けて鍵を動かす。結果の表示を元に戻すまで動き続ける
 * （途中で終わると、OS がアプリを止め、表示が結果のまま残ることがある）
 */
class LockService : Service() {
    private val handler = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        val action = LockAction.valueOf(requireNotNull(intent.action))
        when {
            state?.button == ButtonState.RUNNING -> Unit

            // 押し間違いで開けないよう、解錠だけは続けて 2 回押した時に動かす
            action == LockAction.UNLOCK && state?.button != ButtonState.ARMED -> {
                show(WidgetState(action, ButtonState.ARMED))
                finishAfter(CONFIRM_MS)
            }

            else -> run(action)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        show(null)
    }

    private fun run(action: LockAction) {
        handler.removeCallbacksAndMessages(null)
        show(WidgetState(action, ButtonState.RUNNING))
        thread(name = "lock-operation") {
            val failure = try {
                operate(action)
                null
            } catch (e: Exception) {
                Log.e(TAG, "鍵の操作に失敗: $action", e)
                (e as? LockException)?.message ?: getString(R.string.error_unexpected)
            }
            handler.post {
                show(WidgetState(action, if (failure == null) ButtonState.SUCCESS else ButtonState.FAILURE))
                failure?.let { Toast.makeText(this, it, Toast.LENGTH_LONG).show() }
                finishAfter(RESULT_MS)
            }
        }
    }

    private fun operate(action: LockAction) {
        if (!Permissions.granted(this)) throw LockException(getString(R.string.error_permission))
        val lock = LockStore(this).load() ?: throw LockException(getString(R.string.widget_not_registered))
        LockConnection.open(this, lock).use { it.operate(action) }
    }

    private fun show(next: WidgetState?) {
        state = next
        LockWidget.render(this, next)
    }

    private fun finishAfter(delayMs: Long) {
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed(::stopSelf, delayMs)
    }

    private fun notification(): Notification {
        val channel = NotificationChannel(CHANNEL, getString(R.string.notification_channel), NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.notification_title))
            .build()
    }

    companion object {
        private const val TAG = "LockService"
        private const val CHANNEL = "operation"
        private const val NOTIFICATION_ID = 1
        private const val CONFIRM_MS = 3_000L
        private const val RESULT_MS = 3_000L

        /** 表示中の状態。メインスレッドだけで読み書きする。プロセスが終われば null（待っている時）に戻る */
        var state: WidgetState? = null
            private set

        fun pendingIntent(context: Context, action: LockAction): PendingIntent {
            val intent = Intent(context, LockService::class.java).setAction(action.name)
            return PendingIntent.getForegroundService(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        }
    }
}
