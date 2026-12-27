package io.github.kenb4u.lockwidget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews

/** ボタン 1 つの表示 */
enum class ButtonState { IDLE, ARMED, RUNNING, SUCCESS, FAILURE }

data class WidgetState(val action: LockAction, val button: ButtonState)

class LockWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = render(context, LockService.state)

    companion object {
        private val COMPACT_SIZE = SizeF(112f, 64f)
        private val INLINE_SIZE = SizeF(208f, 48f)

        /** 置いてあるすべてのウィジェットを描き直す。state が null なら、待っている時の表示 */
        fun render(context: Context, state: WidgetState?) {
            val name = LockStore(context).load()?.name
            val views = RemoteViews(
                mapOf(
                    COMPACT_SIZE to layout(context, R.layout.widget_compact, name, state),
                    INLINE_SIZE to layout(context, R.layout.widget_inline, name, state),
                ),
            )
            AppWidgetManager.getInstance(context).updateAppWidget(ComponentName(context, LockWidget::class.java), views)
        }

        private fun layout(context: Context, layout: Int, name: String?, state: WidgetState?): RemoteViews {
            val views = RemoteViews(context.packageName, layout)
            val open = Intent(context, SetupActivity::class.java)
            val openIntent = PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE)
            if (name == null) {
                views.setTextViewText(R.id.name, context.getString(R.string.widget_not_registered))
                views.setViewVisibility(R.id.actions, View.GONE)
                views.setOnClickPendingIntent(android.R.id.background, openIntent)
                return views
            }
            val armed = state?.button == ButtonState.ARMED
            views.setTextViewText(R.id.name, if (armed) context.getString(R.string.widget_confirm_unlock) else name)
            views.setViewVisibility(R.id.actions, View.VISIBLE)
            button(context, views, LockAction.UNLOCK, state, R.id.unlock, R.id.unlock_icon, R.id.unlock_progress, R.drawable.ic_unlock)
            button(context, views, LockAction.LOCK, state, R.id.lock, R.id.lock_icon, R.id.lock_progress, R.drawable.ic_lock)
            return views
        }

        private fun button(
            context: Context,
            views: RemoteViews,
            action: LockAction,
            state: WidgetState?,
            buttonId: Int,
            iconId: Int,
            progressId: Int,
            idleIcon: Int,
        ) {
            val button = state?.takeIf { it.action == action }?.button ?: ButtonState.IDLE
            val running = button == ButtonState.RUNNING
            views.setViewVisibility(progressId, if (running) View.VISIBLE else View.GONE)
            views.setViewVisibility(iconId, if (running) View.GONE else View.VISIBLE)
            views.setImageViewResource(
                iconId,
                when (button) {
                    ButtonState.SUCCESS -> R.drawable.ic_success
                    ButtonState.FAILURE -> R.drawable.ic_failure
                    else -> idleIcon
                },
            )
            val background = if (button == ButtonState.ARMED) R.drawable.button_armed else R.drawable.button
            views.setInt(buttonId, "setBackgroundResource", background)
            views.setOnClickPendingIntent(buttonId, LockService.pendingIntent(context, action))
        }
    }
}
