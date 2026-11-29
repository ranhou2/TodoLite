package com.todo.lite.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import com.todo.lite.MainActivity
import com.todo.lite.R
import com.todo.lite.data.Due
import com.todo.lite.data.EXTRA_FOCUS_TODO
import com.todo.lite.data.Todo
import com.todo.lite.data.TodoState
import com.todo.lite.data.TodoStore
import com.todo.lite.data.sortPendingTodos

/** 勾选小组件条目的动作（列表模板广播统一入口）。 */
const val WIDGET_ACTION_TOGGLE = "com.todo.lite.widget.ACTION_TOGGLE"
private const val EXTRA_WIDGET_TODO_ID = "widget_todo_id"
private const val EXTRA_WIDGET_KIND = "widget_kind"
private const val KIND_TOGGLE = "toggle"
private const val KIND_OPEN = "open"

/**
 * 应用与小组件共用的 TodoState 入口：
 * 小组件回调里也能拿到与界面同一份内存状态，避免两边互覆。
 */
object WidgetData {
    @Volatile
    private var state: TodoState? = null

    fun get(context: Context): TodoState {
        state?.let { return it }
        synchronized(this) {
            state?.let { return it }
            val app = context.applicationContext
            return TodoState(TodoStore(app), app).also { state = it }
        }
    }
}

/** 数据变化后由 TodoState.commit 调用：刷新所有小组件。 */
object TodoWidgetSync {
    fun updateAll(context: Context) {
        val app = context.applicationContext
        val manager = AppWidgetManager.getInstance(app) ?: return
        val ids = manager.getAppWidgetIds(ComponentName(app, TodoWidgetProvider::class.java))
        if (ids.isEmpty()) return
        pushWidgetUpdate(app, manager, ids)
        manager.notifyAppWidgetViewDataChanged(ids, R.id.widget_list)
    }
}

/** 推送小组件框架（标题计数 / 空态）；列表数据由 RemoteViewsService 单独刷新。 */
internal fun pushWidgetUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
    val app = context.applicationContext
    val pendingCount = sortPendingTodos(TodoStore(app).load()).size
    ids.forEach { id ->
        manager.updateAppWidget(id, buildWidgetRemoteViews(app, pendingCount))
    }
}

private fun buildWidgetRemoteViews(context: Context, pendingCount: Int): RemoteViews {
    val remote = RemoteViews(context.packageName, R.layout.widget_todo)
    remote.setTextViewText(
        R.id.widget_count,
        if (pendingCount == 0) "全部完成" else "$pendingCount 项待办",
    )
    @Suppress("DEPRECATION")
    remote.setRemoteAdapter(
        R.id.widget_list,
        Intent(context, TodoWidgetService::class.java),
    )
    // 无待办时由 setEmptyView 自动切换空态
    remote.setEmptyView(R.id.widget_list, R.id.widget_empty)
    remote.setOnClickPendingIntent(R.id.widget_header, openAppPendingIntent(context, null))
    remote.setOnClickPendingIntent(R.id.widget_empty, openAppPendingIntent(context, null))
    // 列表条目统一走模板 + fillIn（现代桌面只认这套，条目上直接设 PendingIntent 会被忽略）
    // 注意：fillIn 只能合并进 MUTABLE 的 PendingIntent，IMMUTABLE 会被静默丢弃
    val template = PendingIntent.getBroadcast(
        context,
        0,
        Intent(context, TodoWidgetProvider::class.java).setAction(WIDGET_ACTION_TOGGLE),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
    )
    remote.setPendingIntentTemplate(R.id.widget_list, template)
    return remote
}

/** 打开主界面；带上待办 id 时会定位并高亮该条（复用通知直达通道）。 */
internal fun openAppPendingIntent(context: Context, focusId: Long?): PendingIntent {
    val intent = Intent(context, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    if (focusId != null && focusId > 0L) intent.putExtra(EXTRA_FOCUS_TODO, focusId)
    return PendingIntent.getActivity(
        context,
        (focusId ?: 0L).toInt(),
        intent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}

/** 桌面小组件：今日待办列表 + 圈选勾掉；点行进 app 并定位该条。 */
class TodoWidgetProvider : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            WIDGET_ACTION_TOGGLE -> {
                val id = intent.getLongExtra(EXTRA_WIDGET_TODO_ID, 0L)
                if (id <= 0L) return
                when (intent.getStringExtra(EXTRA_WIDGET_KIND)) {
                    KIND_TOGGLE -> {
                        // 复用与主界面同一份状态；commit 内部会写盘、重排提醒并刷新小组件
                        WidgetData.get(context).toggle(id)
                    }
                    KIND_OPEN -> {
                        // 由桌面触发的广播，尝试直接把主界面带到前台并定位该条
                        runCatching {
                            context.startActivity(
                                Intent(context, MainActivity::class.java)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                    .putExtra(EXTRA_FOCUS_TODO, id),
                            )
                        }
                    }
                }
            }
            Intent.ACTION_BOOT_COMPLETED -> TodoWidgetSync.updateAll(context)
            else -> {
                val manager = AppWidgetManager.getInstance(context) ?: return
                val ids = intent.getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS)
                    ?: manager.getAppWidgetIds(ComponentName(context, TodoWidgetProvider::class.java))
                if (ids != null && ids.isNotEmpty()) {
                    pushWidgetUpdate(context, manager, ids)
                    manager.notifyAppWidgetViewDataChanged(ids, R.id.widget_list)
                }
            }
        }
    }
}

/** 为小组件列表提供条目视图。 */
class TodoWidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
        TodoWidgetFactory(applicationContext)
}

class TodoWidgetFactory(private val context: Context) : RemoteViewsService.RemoteViewsFactory {

    private var todos: List<Todo> = emptyList()

    override fun onCreate() {
        reload()
    }

    override fun onDataSetChanged() {
        reload()
    }

    private fun reload() {
        todos = sortPendingTodos(TodoStore(context).load())
    }

    override fun onDestroy() {
        todos = emptyList()
    }

    override fun getCount(): Int = todos.size

    override fun getViewAt(position: Int): RemoteViews {
        val todo = todos[position]
        val views = RemoteViews(context.packageName, R.layout.widget_todo_item)
        views.setTextViewText(R.id.wd_title, todo.title)
        val hasDue = todo.due.isNotEmpty()
        views.setViewVisibility(R.id.wd_due, if (hasDue) View.VISIBLE else View.GONE)
        if (hasDue) {
            views.setTextViewText(R.id.wd_due, todo.due)
            val days = if (todo.dueAt > 0L) {
                Due.daysUntilMillis(todo.dueAt)
            } else {
                Due.daysUntil(todo.due) ?: Int.MAX_VALUE
            }
            views.setTextColor(
                R.id.wd_due,
                when {
                    days < 0 -> 0xFFFF3B30.toInt()
                    days <= 1 -> 0xFFF2994A.toInt()
                    else -> 0xFF8A8A8E.toInt()
                },
            )
        }
        views.setImageViewResource(R.id.wd_check, R.drawable.ic_wd_unchecked)
        // 圈圈点击 = 勾掉这条（不打开应用）；整行点击 = 进 app 定位这条
        views.setOnClickFillInIntent(
            R.id.wd_check,
            Intent().putExtra(EXTRA_WIDGET_KIND, KIND_TOGGLE).putExtra(EXTRA_WIDGET_TODO_ID, todo.id),
        )
        views.setOnClickFillInIntent(
            R.id.wd_row,
            Intent().putExtra(EXTRA_WIDGET_KIND, KIND_OPEN).putExtra(EXTRA_WIDGET_TODO_ID, todo.id),
        )
        return views
    }

    override fun getLoadingView(): RemoteViews? = null

    override fun getViewTypeCount(): Int = 1

    override fun getItemId(position: Int): Long = todos[position].id

    override fun hasStableIds(): Boolean = true
}

