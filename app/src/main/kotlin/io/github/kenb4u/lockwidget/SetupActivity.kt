package io.github.kenb4u.lockwidget

import android.app.Activity
import android.app.AlertDialog
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import kotlin.concurrent.thread

/** ロックの登録。メールアドレスとパスワードは、暗号鍵を取り出す間だけ使い、保存しない */
class SetupActivity : Activity() {
    private val store by lazy { LockStore(this) }
    private val email by lazy { findViewById<EditText>(R.id.email) }
    private val password by lazy { findViewById<EditText>(R.id.password) }
    private val message by lazy { findViewById<TextView>(R.id.message) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContentView(R.layout.activity_setup)
        findViewById<View>(R.id.root).setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsets.CONSUMED
        }
        findViewById<Button>(R.id.login).setOnClickListener { withPermissions(::login) }
        findViewById<Button>(R.id.test).setOnClickListener { withPermissions(::test) }
        findViewById<Button>(R.id.add_widget).setOnClickListener { addWidget() }
        findViewById<Button>(R.id.unregister).setOnClickListener { confirmUnregister() }
        showRegistration()
    }

    private fun showRegistration() {
        val lock = store.load()
        findViewById<View>(R.id.login_card).visibility = if (lock == null) View.VISIBLE else View.GONE
        findViewById<View>(R.id.lock_card).visibility = if (lock == null) View.GONE else View.VISIBLE
        findViewById<TextView>(R.id.lock_name).text = lock?.name
    }

    private fun withPermissions(action: () -> Unit) {
        if (Permissions.granted(this)) {
            action()
        } else {
            message.setText(R.string.setup_permission)
            requestPermissions(Permissions.REQUIRED, 0)
        }
    }

    private fun login() {
        val address = email.text.toString().trim()
        val secret = password.text.toString()
        if (address.isEmpty() || secret.isEmpty()) {
            message.setText(R.string.setup_empty)
            return
        }
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(password.windowToken, 0)
        background(R.string.setup_logging_in) {
            val account = SwitchBotAccount.login(address, secret)
            val locks = account.locks()
            runOnUiThread {
                password.text.clear()
                when (locks.size) {
                    0 -> message.setText(R.string.setup_no_lock)
                    1 -> register(account, locks.single())
                    else -> choose(account, locks)
                }
            }
        }
    }

    private fun choose(account: SwitchBotAccount, locks: List<AccountLock>) {
        message.text = null
        AlertDialog.Builder(this)
            .setTitle(R.string.setup_choose)
            .setItems(locks.map { it.name }.toTypedArray()) { _, index -> register(account, locks[index]) }
            .show()
    }

    /** 鍵のそばで実際に通信できることを確かめてから保存する */
    private fun register(account: SwitchBotAccount, lock: AccountLock) = background(R.string.setup_searching) {
        val key = account.communicationKey(lock.mac)
        val device = LockConnection.find(this, lock.mac)
        val registered = RegisteredLock(lock.name, device.address, device.addressType, key)
        val status = LockConnection.open(this, registered).use { it.status() }
        store.save(registered)
        runOnUiThread {
            showRegistration()
            message.text = getString(R.string.setup_registered, getString(statusText(status)))
            LockWidget.render(this, LockService.state)
        }
    }

    private fun test() = background(R.string.setup_connecting) {
        val lock = checkNotNull(store.load())
        val status = LockConnection.open(this, lock).use { it.status() }
        runOnUiThread { message.text = getString(R.string.setup_connected, getString(statusText(status))) }
    }

    private fun addWidget() {
        val requested = AppWidgetManager.getInstance(this)
            .requestPinAppWidget(ComponentName(this, LockWidget::class.java), null, null)
        if (!requested) message.setText(R.string.setup_pin_unsupported)
    }

    private fun confirmUnregister() {
        AlertDialog.Builder(this)
            .setMessage(R.string.setup_unregister_confirm)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.setup_unregister) { _, _ ->
                store.clear()
                message.text = null
                showRegistration()
                LockWidget.render(this, LockService.state)
            }
            .show()
    }

    /** 通信を別のスレッドで行い、その間はボタンを押せなくする */
    private fun background(progress: Int, work: () -> Unit) {
        message.setText(progress)
        setButtonsEnabled(false)
        thread(name = "setup") {
            val failure = try {
                work()
                null
            } catch (e: Exception) {
                Log.e(TAG, "設定の処理に失敗", e)
                (e as? LockException)?.message ?: getString(R.string.error_unexpected)
            }
            runOnUiThread {
                failure?.let { message.text = it }
                setButtonsEnabled(true)
            }
        }
    }

    private fun setButtonsEnabled(enabled: Boolean) =
        listOf(R.id.login, R.id.test, R.id.unregister).forEach { findViewById<View>(it).isEnabled = enabled }

    private fun statusText(status: LockStatus): Int = when (status) {
        LockStatus.LOCKED -> R.string.status_locked
        LockStatus.UNLOCKED -> R.string.status_unlocked
        else -> R.string.status_other
    }

    private companion object {
        const val TAG = "SetupActivity"
    }
}
