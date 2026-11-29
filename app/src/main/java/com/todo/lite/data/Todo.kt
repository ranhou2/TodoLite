package com.todo.lite.data

import android.content.Context
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import com.todo.lite.widget.TodoWidgetSync
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Calendar
import java.util.TimeZone

/** 子任务：挂在一条待办下面的轻量步骤。 */
data class Subtask(
    val id: Long,
    val text: String,
    val done: Boolean = false,
)

/** 一条待办。dueAt 为结构化的截止时刻（含年份），0 表示未设置或旧数据待回填。 */
data class Todo(
    val id: Long,
    val title: String,
    val note: String = "",
    val due: String = "",
    val dueAt: Long = 0L,
    val done: Boolean = false,
    val createdAt: Long = 0L,
    val doneAt: Long = 0L,
    /** 手动排序序号，越小越靠前；0 表示旧数据待分配。 */
    val order: Long = 0L,
    /** 重复规则：空 / daily / weekly / monthly。 */
    val repeat: String = "",
    val tags: List<String> = emptyList(),
    val subtasks: List<Subtask> = emptyList(),
    /** 强制置顶：无论是否逾期，都排在所有任务之前。 */
    val pinned: Boolean = false,
)

/**
 * 文件存储：写盘走「tmp + rename」保证任何时刻断电/崩溃都不会留下写了一半的数据，
 * 每次成功写入前把上一份好档留成 .bak；主档读不出来时先用 .bak 恢复，坏档留底排查。
 */
class TodoStore(context: Context) {
    private val file = File(context.filesDir, "todos.json")
    private val tmpFile = File(context.filesDir, "todos.json.tmp")
    private val bakFile = File(context.filesDir, "todos.json.bak")
    private val corruptFile = File(context.filesDir, "todos.json.corrupt")
    private val prefs = context.getSharedPreferences("todo_lite", Context.MODE_PRIVATE)

    fun load(): List<Todo> {
        migrateFromPrefsIfNeeded()
        if (!file.exists()) return emptyList()
        val raw = runCatching { file.readText() }.getOrDefault("")
        runCatching { TodoJson.decode(raw) }.getOrNull()?.let { return it }
        // 主档损坏：坏档留底，再尝试上一份备份
        runCatching { file.copyTo(corruptFile, overwrite = true) }
        val fromBak = bakFile.takeIf { it.exists() }
            ?.let { bak -> runCatching { TodoJson.decode(bak.readText()) }.getOrNull() }
        if (fromBak != null) {
            runCatching { bakFile.copyTo(file, overwrite = true) }
            return fromBak
        }
        return emptyList()
    }

    fun save(items: List<Todo>) {
        runCatching {
            val json = TodoJson.encode(items, pretty = false)
            tmpFile.writeText(json)
            // 先把当前好档留成备份，再原子地用 tmp 覆盖主档
            if (file.exists()) file.copyTo(bakFile, overwrite = true)
            if (!tmpFile.renameTo(file)) file.writeText(json)
        }
    }

    /** 旧版 SharedPreferences 数据一次性搬到文件存储，之后不再读它。 */
    private fun migrateFromPrefsIfNeeded() {
        if (file.exists()) return
        val legacy = prefs.getString(KEY, null) ?: return
        runCatching { TodoJson.decode(legacy) }.getOrNull()?.let { save(it) }
        prefs.edit().remove(KEY).apply()
    }

    private companion object {
        const val KEY = "items_v1"
    }
}

/** 本地存储与导入导出共用的 JSON 编解码。 */
object TodoJson {

    fun encode(items: List<Todo>, pretty: Boolean = true): String {
        val array = JSONArray()
        items.forEach { todo ->
            array.put(
                JSONObject().apply {
                    put("id", todo.id)
                    put("title", todo.title)
                    put("note", todo.note)
                    put("due", todo.due)
                    // 结构化截止时刻；0 时不写出，保持旧版本可读
                    if (todo.dueAt != 0L) put("dueAt", todo.dueAt)
                    put("done", todo.done)
                    put("createdAt", todo.createdAt)
                    put("doneAt", todo.doneAt)
                    if (todo.order > 0L) put("order", todo.order)
                    if (todo.repeat.isNotEmpty()) put("repeat", todo.repeat)
                    if (todo.tags.isNotEmpty()) put("tags", JSONArray(todo.tags))
                    if (todo.pinned) put("pinned", true)
                    if (todo.subtasks.isNotEmpty()) {
                        put(
                            "subtasks",
                            JSONArray().apply {
                                todo.subtasks.forEach { sub ->
                                    put(
                                        JSONObject().apply {
                                            put("id", sub.id)
                                            put("text", sub.text)
                                            put("done", sub.done)
                                        }
                                    )
                                }
                            },
                        )
                    }
                }
            )
        }
        return if (pretty) array.toString(2) else array.toString()
    }

    /** 解析失败或结构不对时直接抛异常，由调用方提示。 */
    fun decode(raw: String): List<Todo> {
        val array = JSONArray(raw)
        return (0 until array.length()).map { index ->
            val o = array.getJSONObject(index)
            val id = o.optLong("id", 0L)
            require(id > 0L) { "缺少有效的 id" }
            val due = o.optString("due")
            // 旧数据没有 dueAt：按当前语义用文案解析回填
            var dueAt = o.optLong("dueAt")
            if (dueAt <= 0L && due.isNotBlank()) {
                dueAt = Due.dueEndMillis(due) ?: 0L
            }
            val tags = o.optJSONArray("tags")?.let { array ->
                (0 until array.length()).mapNotNull { index ->
                    array.optString(index).trim().takeIf { it.isNotEmpty() }
                }
            }.orEmpty()
            val subtasks = o.optJSONArray("subtasks")?.let { array ->
                (0 until array.length()).mapNotNull { index ->
                    val sub = array.optJSONObject(index) ?: return@mapNotNull null
                    val text = sub.optString("text").trim()
                    if (text.isEmpty()) return@mapNotNull null
                    Subtask(
                        id = sub.optLong("id"),
                        text = text,
                        done = sub.optBoolean("done"),
                    )
                }
            }.orEmpty()
            Todo(
                id = id,
                title = o.optString("title"),
                note = o.optString("note"),
                due = due,
                dueAt = dueAt,
                done = o.optBoolean("done"),
                createdAt = o.optLong("createdAt"),
                doneAt = o.optLong("doneAt"),
                order = o.optLong("order", 0L),
                repeat = o.optString("repeat"),
                tags = tags,
                subtasks = subtasks,
                pinned = o.optBoolean("pinned"),
            )
        }
    }
}

/**
 * 截止日期的解析：兼容「今天 / 明天 / 后天 / 11月29日」这几种本地写法。
 * 解析结果按日期文本做缓存，列表滚动时不会反复创建 Calendar 和正则。
 */
object Due {
    private const val DAY_MILLIS = 86_400_000L
    private val PATTERN = Regex("""(?:(\d{4})年)?(\d{1,2})月(\d{1,2})日""")
    private val TIME_PATTERN = Regex("""(\d{1,2}):(\d{2})""")

    private var cachedTodayKey = Long.MIN_VALUE
    private var cachedToday = 0L

    /** 缓存文本 → 当天零点时间戳；跨天时整体失效。 */
    private val cache = HashMap<String, Long?>()

    /** 缓存文本 → 截止时刻时间戳。 */
    private val endCache = HashMap<String, Long?>()

    /** 换算成当天零点的时间戳，用于排序和逾期判断；无法识别时返回 null。
     *  主线程（列表排序）和 IO 线程（提醒重排）都会调用，加锁保护解析缓存。 */
    @Synchronized
    fun dayOf(text: String): Long? {
        val value = text.trim()
        if (value.isEmpty()) return null
        ensureToday()
        cache[value]?.let { return it }
        val result = parse(value)
        cache[value] = result
        return result
    }

    /** 截止时刻：带「HH:mm」的取当天该时刻，否则取当天结束（24:00）。 */
    @Synchronized
    fun dueEndMillis(text: String): Long? {
        val value = text.trim()
        if (value.isEmpty()) return null
        ensureToday()
        endCache[value]?.let { return it }
        val day = parse(value)
        val result = if (day == null) {
            null
        } else {
            val time = TIME_PATTERN.find(value)
            if (time != null) {
                val hour = time.groupValues[1].toIntOrNull() ?: 0
                val minute = time.groupValues[2].toIntOrNull() ?: 0
                if (hour in 0..23 && minute in 0..59) {
                    day + hour * 3_600_000L + minute * 60_000L
                } else day + DAY_MILLIS
            } else day + DAY_MILLIS
        }
        endCache[value] = result
        return result
    }

    /** 把结构化截止时刻写回界面文案；纯日期截止按 24:00 存储，展示时回退到前一天。 */
    fun format(millis: Long, withTime: Boolean): String {
        val target = if (withTime) millis else millis - 1
        val calendar = Calendar.getInstance().apply { timeInMillis = target }
        val date = "${calendar.get(Calendar.YEAR)}年${calendar.get(Calendar.MONTH) + 1}月${calendar.get(Calendar.DAY_OF_MONTH)}日"
        if (!withTime) return date
        return "%s %02d:%02d".format(
            date,
            calendar.get(Calendar.HOUR_OF_DAY),
            calendar.get(Calendar.MINUTE),
        )
    }

    /** 截止时刻是否已经过去。 */
    fun isPastDue(text: String): Boolean =
        dueEndMillis(text)?.let { it < System.currentTimeMillis() } ?: false

    /** 距离今天还有几天，负数表示已逾期。 */
    fun daysUntil(text: String): Int? =
        dayOf(text)?.let { ((it - startOfToday()) / DAY_MILLIS).toInt() }

    /**
     * 结构化截止时刻（dueAt）所在的自然日距今天的天数，负数表示已逾期。
     * 恰为当天 24:00（即次日 0 点）的纯日期截止仍算作当天。
     */
    fun daysUntilMillis(millis: Long): Int {
        val timeOfDay = (millis + TimeZone.getDefault().getOffset(millis)) % DAY_MILLIS
        val adjusted = if (timeOfDay == 0L) millis - 1 else millis
        val calendar = Calendar.getInstance()
        calendar.timeInMillis = adjusted
        calendar.set(Calendar.HOUR_OF_DAY, 0)
        calendar.set(Calendar.MINUTE, 0)
        calendar.set(Calendar.SECOND, 0)
        calendar.set(Calendar.MILLISECOND, 0)
        return ((calendar.timeInMillis - startOfToday()) / DAY_MILLIS).toInt()
    }

    private fun parse(value: String): Long? {
        val calendar = Calendar.getInstance()
        when (value) {
            "今天" -> Unit
            "明天" -> calendar.add(Calendar.DAY_OF_YEAR, 1)
            "后天" -> calendar.add(Calendar.DAY_OF_YEAR, 2)
            else -> {
                val match = PATTERN.find(value) ?: return null
                val explicitYear = match.groupValues[1].toIntOrNull()
                val month = match.groupValues[2].toIntOrNull() ?: return null
                val day = match.groupValues[3].toIntOrNull() ?: return null
                if (month !in 1..12 || day !in 1..31) return null
                if (explicitYear != null && explicitYear in 1900..2200) {
                    // 新数据带年份，直接按年份解析
                    calendar.set(Calendar.YEAR, explicitYear)
                    calendar.set(Calendar.MONTH, month - 1)
                    calendar.set(Calendar.DAY_OF_MONTH, day)
                } else {
                    calendar.set(Calendar.MONTH, month - 1)
                    calendar.set(Calendar.DAY_OF_MONTH, day)
                    // 旧数据没有年份：「1月3日」写在年底时按明年算
                    if (calendar.timeInMillis < startOfToday() - 180 * DAY_MILLIS) {
                        calendar.add(Calendar.YEAR, 1)
                    }
                }
            }
        }
        calendar.set(Calendar.HOUR_OF_DAY, 0)
        calendar.set(Calendar.MINUTE, 0)
        calendar.set(Calendar.SECOND, 0)
        calendar.set(Calendar.MILLISECOND, 0)
        return calendar.timeInMillis
    }

    private fun startOfToday(): Long {
        ensureToday()
        return cachedToday
    }

    /** 日期变化时刷新「今天」并清空解析缓存；key 用本地日序号，不创建对象。 */
    private fun ensureToday() {
        val now = System.currentTimeMillis()
        val key = (now + TimeZone.getDefault().getOffset(now)) / DAY_MILLIS
        if (key != cachedTodayKey) {
            cachedTodayKey = key
            cachedToday = parseStartOfToday()
            cache.clear()
        }
    }

    private fun parseStartOfToday(): Long {
        val calendar = Calendar.getInstance()
        calendar.set(Calendar.HOUR_OF_DAY, 0)
        calendar.set(Calendar.MINUTE, 0)
        calendar.set(Calendar.SECOND, 0)
        calendar.set(Calendar.MILLISECOND, 0)
        return calendar.timeInMillis
    }
}

/** 旧版默认排序：截止时刻早的排前面，无时刻的按创建时间倒序。仅用于首次分配手动序号。 */
private fun defaultSortPendingTodos(list: List<Todo>): List<Todo> = list
    .filter { !it.done }
    .sortedWith(
        compareBy<Todo> {
            if (it.dueAt > 0L) it.dueAt else Due.dueEndMillis(it.due) ?: Long.MAX_VALUE
        }.thenByDescending { it.createdAt }
    )

/** 是否已经逾期：优先用结构化 dueAt，旧数据回退解析截止文案。 */
fun isTodoOverdue(todo: Todo, now: Long = System.currentTimeMillis()): Boolean {
    val at = if (todo.dueAt > 0L) todo.dueAt else Due.dueEndMillis(todo.due) ?: return false
    return at < now
}

/** 分组：0 为强制置顶，1 为已逾期，2 为其余待完成。 */
private fun pendingGroup(todo: Todo): Int = when {
    todo.pinned -> 0
    isTodoOverdue(todo) -> 1
    else -> 2
}

/** 待完成列表的统一排序：逾期组永远在前，组内按用户手动拖拽的序号排列。 */
fun sortPendingTodos(list: List<Todo>): List<Todo> = list
    .filter { !it.done }
    .sortedWith(
        compareBy<Todo> { pendingGroup(it) }
            .thenBy { if (it.order > 0L) it.order else Long.MAX_VALUE }
            .thenByDescending { it.createdAt }
    )

/** 重复规则：完成一条重复任务后，按原截止时刻推进并自动生成下一条。 */
object Repeat {
    const val NONE = ""
    const val DAILY = "daily"
    const val WEEKLY = "weekly"
    const val MONTHLY = "monthly"

    val options = listOf(
        NONE to "不重复",
        DAILY to "每天",
        WEEKLY to "每周",
        MONTHLY to "每月",
    )

    fun label(value: String): String =
        options.firstOrNull { it.first == value }?.second ?: "不重复"

    /** 返回下一次的截止时刻；没有截止时间或规则为空时返回 null。 */
    fun next(from: Long, repeat: String): Long? {
        if (from <= 0L) return null
        val calendar = Calendar.getInstance().apply { timeInMillis = from }
        when (repeat) {
            DAILY -> calendar.add(Calendar.DAY_OF_YEAR, 1)
            WEEKLY -> calendar.add(Calendar.WEEK_OF_YEAR, 1)
            MONTHLY -> calendar.add(Calendar.MONTH, 1)
            else -> return null
        }
        return calendar.timeInMillis
    }
}

/** 待办数据的唯一状态源，任何修改都会立即写入本地。 */
class TodoState(private val store: TodoStore, private val appContext: Context) {
    /** 写盘放到单线程后台，避免主线程做 JSON 编码造成掉帧。 */
    private val saveScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    var items by mutableStateOf(emptyList<Todo>())
        private set

    init {
        val loaded = store.load()
        // 旧数据没有手动序号：按原排序一次性分配，保证升级后列表顺序不变
        val normalized = normalizeOrders(loaded)
        items = normalized
        if (normalized != loaded) {
            saveScope.launch { store.save(normalized) }
        }
    }

    /** 未完成：按用户拖拽后的手动序号排列；未分配序号的旧数据排在最后。 */
    val pending: List<Todo> by derivedStateOf { sortPendingTodos(items) }

    val done: List<Todo> by derivedStateOf {
        items.filter { it.done }.sortedByDescending { it.doneAt }
    }

    fun add(
        title: String,
        note: String,
        due: String,
        repeat: String = "",
        tags: List<String> = emptyList(),
        subtasks: List<Subtask> = emptyList(),
        pinned: Boolean = false,
    ) {
        val now = System.currentTimeMillis()
        val todo = Todo(
            id = maxOf(now, (items.maxOfOrNull { it.id } ?: 0L) + 1L),
            title = title.trim(),
            note = note.trim(),
            due = due,
            dueAt = Due.dueEndMillis(due) ?: 0L,
            createdAt = now,
            repeat = repeat,
            tags = tags,
            subtasks = subtasks,
            pinned = pinned,
        )
        // 新任务放到所属分组（置顶/普通）的最前面
        commit(items + todo, topId = todo.id)
    }

    fun update(
        id: Long,
        title: String,
        note: String,
        due: String,
        repeat: String = "",
        tags: List<String> = emptyList(),
        subtasks: List<Subtask> = emptyList(),
        pinned: Boolean = false,
    ) {
        val dueAt = Due.dueEndMillis(due) ?: 0L
        commit(
            items.map {
                if (it.id == id) {
                    it.copy(
                        title = title.trim(),
                        note = note.trim(),
                        due = due,
                        dueAt = dueAt,
                        repeat = repeat,
                        tags = tags,
                        subtasks = subtasks,
                        pinned = pinned,
                    )
                } else it
            },
            topId = if (pinned) id else null,
        )
    }

    fun toggle(id: Long) {
        val now = System.currentTimeMillis()
        val source = items.firstOrNull { it.id == id } ?: return
        val completing = !source.done
        // 完成重复任务时，按原截止时刻生成下一次；子任务进度重置
        val nextOccurrence = if (completing && source.repeat.isNotEmpty()) {
            Repeat.next(source.dueAt, source.repeat)?.let { nextDueAt ->
                source.copy(
                    id = maxOf(now, (items.maxOfOrNull { it.id } ?: 0L) + 1L),
                    due = Due.format(nextDueAt, withTime = source.due.contains(':')),
                    dueAt = nextDueAt,
                    done = false,
                    createdAt = now,
                    doneAt = 0L,
                    order = 0L,
                    subtasks = source.subtasks.map { it.copy(done = false) },
                )
            }
        } else {
            null
        }
        val next = items.map {
            if (it.id != id) it else it.copy(done = completing, doneAt = if (completing) now else 0L)
        }
        if (nextOccurrence == null) commit(next) else commit(next + nextOccurrence, topId = nextOccurrence.id)
    }

    /** 勾选/取消子任务，不改变父任务状态。 */
    fun toggleSubtask(todoId: Long, subtaskId: Long) {
        commit(
            items.map { todo ->
                if (todo.id != todoId) todo else todo.copy(
                    subtasks = todo.subtasks.map { sub ->
                        if (sub.id == subtaskId) sub.copy(done = !sub.done) else sub
                    },
                )
            }
        )
    }

    /** 长按拖拽结束后把任务移动到新位置，并重排手动序号。 */
    fun move(id: Long, toIndex: Int) {
        val pending = sortPendingTodos(items)
        val from = pending.indexOfFirst { it.id == id }
        if (from < 0) return
        // 只允许在同一组内拖动：逾期任务不能拖进普通区，普通任务也不能越过逾期区
        val group = pendingGroup(pending[from])
        val groupIndices = pending.indices.filter { pendingGroup(pending[it]) == group }
        val target = toIndex.coerceIn(groupIndices.first(), groupIndices.last())
        if (from == target) return
        val reordered = pending.toMutableList().apply { add(target, removeAt(from)) }
        val orderMap = reordered.mapIndexed { index, todo -> todo.id to index + 1L }.toMap()
        commit(items.map { if (it.done) it else it.copy(order = orderMap[it.id] ?: it.order) })
    }

    fun remove(id: Long) {
        commit(items.filterNot { it.id == id })
    }

    /** 撤销删除：同 id 不存在时放回，返回是否恢复成功。 */
    fun restore(todo: Todo): Boolean {
        if (items.any { it.id == todo.id }) return false
        commit(items + todo)
        return true
    }

    fun clearDone() {
        commit(items.filterNot { it.done })
    }

    fun clearAll() {
        commit(emptyList())
    }

    /** 导出为 JSON 文本，供「导出数据」写文件使用。 */
    fun exportJson(): String = TodoJson.encode(items)

    /** 合并导入：按 id 去重，保留本地已有记录，返回新增条数。 */
    fun importJson(raw: String): Int {
        val incoming = TodoJson.decode(raw)
        val merged = LinkedHashMap<Long, Todo>()
        items.forEach { merged[it.id] = it }
        var added = 0
        incoming.forEach { todo ->
            if (!merged.containsKey(todo.id)) {
                merged[todo.id] = todo
                added++
            }
        }
        if (added > 0) {
            commit(merged.values.sortedByDescending { it.createdAt })
        }
        return added
    }

    /**
     * 重排手动序号：topId 指定的任务置顶，其余按现有序号稳定排序。
     * 旧数据（全部为 0）则沿用旧的截止时间排序，避免升级后顺序突变。
     */
    private fun normalizeOrders(list: List<Todo>, topId: Long? = null): List<Todo> {
        val pending = list.filter { !it.done }
        if (pending.isEmpty()) return list
        val orderComparator = compareBy<Todo> { if (it.order > 0L) it.order else Long.MAX_VALUE }
            .thenByDescending { it.createdAt }
        val ordered = if (pending.none { it.order > 0L } && pending.none { it.pinned } && topId == null) {
            // 旧数据首次迁移：沿用原来的截止时间排序，逾期天然排在最前
            defaultSortPendingTodos(pending)
        } else {
            // 逾期组在前、普通组在后；新任务只置顶自己所在的组
            listOf(0, 1, 2).flatMap { group ->
                val itemsInGroup = pending
                    .filter { pendingGroup(it) == group }
                    .sortedWith(orderComparator)
                val top = if (topId != null) itemsInGroup.firstOrNull { it.id == topId } else null
                if (top != null) listOf(top) + itemsInGroup.filter { it.id != topId } else itemsInGroup
            }
        }
        val orderMap = ordered.mapIndexed { index, todo -> todo.id to index + 1L }.toMap()
        return list.map { if (it.done) it else it.copy(order = orderMap[it.id] ?: it.order) }
    }

    private fun commit(next: List<Todo>, topId: Long? = null) {
        val normalized = normalizeOrders(next, topId)
        items = normalized
        saveScope.launch {
            store.save(normalized)
            // 数据变化后按新列表重排截止提醒，并刷新桌面小组件
            ReminderScheduler.rescheduleAll(appContext)
            TodoWidgetSync.updateAll(appContext)
        }
    }
}
