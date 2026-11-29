package com.todo.lite.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.todo.lite.data.Due
import com.todo.lite.data.Repeat
import com.todo.lite.data.Subtask
import com.todo.lite.data.Todo
import kotlinx.collections.immutable.toImmutableList
import ui.feice.mochi.basic.MochiBarIconButton
import ui.feice.mochi.basic.MochiChip
import ui.feice.mochi.basic.MochiSheetContent
import ui.feice.mochi.basic.MochiSheetHeader
import ui.feice.mochi.basic.MochiSwitch
import ui.feice.mochi.basic.MochiTextField
import ui.feice.mochi.icons.MochiIonicon
import java.time.LocalDate
import java.time.LocalTime
import java.time.Month
import java.util.Calendar

/** 打开编辑页的请求：新建或者编辑某一条。 */
sealed interface EditorRequest {
    data object New : EditorRequest
    data class Edit(val todo: Todo) : EditorRequest
}

/** 新建/编辑表单，作为 MochiSheet 的内容使用。 */
@Composable
fun TodoEditorContent(
    request: EditorRequest,
    onClose: () -> Unit,
    onSubmit: (title: String, note: String, due: String, repeat: String, pinned: Boolean, tags: List<String>, subtasks: List<Subtask>) -> Unit,
    onDelete: () -> Unit,
) {
    val original = (request as? EditorRequest.Edit)?.todo
    var title by remember { mutableStateOf(original?.title.orEmpty()) }
    var note by remember { mutableStateOf(original?.note.orEmpty()) }
    var due by remember { mutableStateOf(original?.due.orEmpty()) }

    // 旧数据的截止日期没有年份，打开编辑页时补全，和列表展示保持一致
    LaunchedEffect(Unit) {
        if (due.contains('月') && !due.contains('年')) {
            Due.dueEndMillis(due)?.let { due = Due.format(it, due.contains(':')) }
        }
    }
    var repeat by remember { mutableStateOf(original?.repeat.orEmpty()) }
    var pinned by remember { mutableStateOf(original?.pinned ?: false) }
    var tags by remember { mutableStateOf(original?.tags.orEmpty()) }
    var tagInput by remember { mutableStateOf("") }
    var subtasks by remember { mutableStateOf(original?.subtasks.orEmpty()) }
    var subtaskInput by remember { mutableStateOf("") }
    var confirmDelete by remember { mutableStateOf(false) }
    var showPicker by remember { mutableStateOf(false) }
    val canSave = title.isNotBlank()
    val repeatScroll = rememberScrollState()
    val tagScroll = rememberScrollState()

    LaunchedEffect(confirmDelete) {
        if (confirmDelete) {
            kotlinx.coroutines.delay(3000)
            confirmDelete = false
        }
    }

    MochiSheetHeader(
        if (original == null) "新建待办" else "编辑待办",
        navigationIcon = {
            MochiBarIconButton(onClick = onClose) {
                MochiIonicon("close", size = 20.dp)
            }
        },
    )

    MochiSheetContent {
        Column(modifier = Modifier.fillMaxWidth()) {
            GroupTitle("标题", topPadding = 0.dp)
            Spacer(Modifier.height(8.dp))
            FieldBox(
                value = title,
                onValueChange = { if (it.length <= 60) title = it },
                placeholder = "要做什么？",
            )

            // 选日期时收起备注，给两行滚筒腾出空间
            AnimatedVisibility(
                visible = !showPicker,
                enter = expandVertically(
                    animationSpec = spring(dampingRatio = 0.85f, stiffness = 380f),
                ) + fadeIn(tween(180)),
                exit = shrinkVertically(
                    animationSpec = spring(dampingRatio = 0.85f, stiffness = 380f),
                ) + fadeOut(tween(140)),
            ) {
                Column {
                    Spacer(Modifier.height(18.dp))
                    GroupTitle("备注", topPadding = 0.dp)
                    Spacer(Modifier.height(8.dp))
                    FieldBox(
                        value = note,
                        onValueChange = { if (it.length <= 300) note = it },
                        placeholder = "补充说明（可选）",
                        singleLine = false,
                    )
                }
            }

            Spacer(Modifier.height(18.dp))
            GroupTitle("截止日期", topPadding = 0.dp)
            Spacer(Modifier.height(10.dp))
            val chipScroll = rememberScrollState()
            val weekend = weekendDue()
            val presetValues = listOf("", "今天", "明天", weekend)
            val isCustom = due.isNotEmpty() && due !in presetValues
            // 自定义文案较长，自动滚到最右露出选中的 chip；文案变长（补上年份）时也会重新对齐
            LaunchedEffect(isCustom, chipScroll.maxValue) {
                if (isCustom) chipScroll.animateScrollTo(chipScroll.maxValue)
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(chipScroll),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val presets = listOf(
                    "" to "无截止",
                    "今天" to "今天",
                    "明天" to "明天",
                    weekend to "本周末",
                )
                presets.forEach { (value, label) ->
                    DueChip(label, due == value) { due = value }
                }
                DueChip(if (isCustom) due else "自定义", isCustom) {
                    showPicker = !showPicker
                }
            }

            // 麻薯滚筒：年 + 月 + 日 + 时 + 分，实时写回截止文案（保留具体时间）
            AnimatedVisibility(
                visible = showPicker,
                enter = expandVertically(
                    animationSpec = spring(dampingRatio = 0.85f, stiffness = 380f),
                ) + fadeIn(tween(180)),
                exit = shrinkVertically(
                    animationSpec = spring(dampingRatio = 0.85f, stiffness = 380f),
                ) + fadeOut(tween(140)),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    val initial = remember(showPicker) { parseDue(due) }
                    var monthIndex by remember(showPicker) { mutableIntStateOf(initial.month - 1) }
                var dayIndex by remember(showPicker) { mutableIntStateOf(initial.day - 1) }
                var hourIndex by remember(showPicker) { mutableIntStateOf(initial.hour) }
                var minuteIndex by remember(showPicker) { mutableIntStateOf(initial.minute) }
                val yearStart = remember(initial.year) {
                    minOf(LocalDate.now().year - 1, initial.year)
                }
                val yearItems = remember(initial.year, yearStart) {
                    val end = maxOf(LocalDate.now().year + 10, initial.year)
                    (yearStart..end).map { "${it}年" }.toImmutableList()
                }
                var yearIndex by remember(showPicker) {
                    mutableIntStateOf((initial.year - yearStart).coerceIn(0, yearItems.size - 1))
                }

                fun selectedYear(): Int = yearStart + yearIndex

                fun daysIn(month: Int): Int = LocalDate.of(selectedYear(), month, 1).lengthOfMonth()

                fun writeDue() {
                    val month = monthIndex + 1
                    val day = (dayIndex + 1).coerceAtMost(daysIn(month))
                    due = "%d年%d月%d日 %02d:%02d".format(selectedYear(), month, day, hourIndex, minuteIndex)
                }

                // 展开选择器就把滚筒当前值写回 due：
                // 不滚动直接保存时截止不至为空；「今天」等相对文案也顺手归一成绝对日期
                LaunchedEffect(showPicker) {
                    if (showPicker) writeDue()
                }

                val monthItems = remember {
                    (1..12).map { "${it}月" }.toImmutableList()
                }
                val dayItems = remember(monthIndex, yearIndex) {
                    (1..daysIn(monthIndex + 1)).map { "${it}日" }.toImmutableList()
                }
                val hourItems = remember {
                    (0..23).map { "%02d时".format(it) }.toImmutableList()
                }
                val minuteItems = remember {
                    (0..59).map { "%02d分".format(it) }.toImmutableList()
                }

                // 两行滚筒（自绘，mochi 滚筒实例会合并渲染到同一位置、无法分两行）：年月日一行、时分一行
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp, bottom = 20.dp),
                ) {
                    TimeWheelColumn(
                        items = yearItems,
                        selectedIndex = yearIndex,
                        onSelectedIndexChange = { index ->
                            yearIndex = index
                            if (dayIndex >= daysIn(monthIndex + 1)) dayIndex = daysIn(monthIndex + 1) - 1
                            writeDue()
                        },
                        modifier = Modifier.weight(1f),
                    )
                    TimeWheelColumn(
                        items = monthItems,
                        selectedIndex = monthIndex,
                        onSelectedIndexChange = { index ->
                            monthIndex = index
                            if (dayIndex >= daysIn(index + 1)) dayIndex = daysIn(index + 1) - 1
                            writeDue()
                        },
                        modifier = Modifier.weight(1f),
                    )
                    TimeWheelColumn(
                        items = dayItems,
                        selectedIndex = dayIndex.coerceAtMost(dayItems.size - 1),
                        onSelectedIndexChange = { index ->
                            dayIndex = index
                            writeDue()
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 20.dp, bottom = 4.dp),
                ) {
                    TimeWheelColumn(
                        items = hourItems,
                        selectedIndex = hourIndex,
                        onSelectedIndexChange = { index ->
                            hourIndex = index
                            writeDue()
                        },
                        modifier = Modifier.weight(1f),
                    )
                    TimeWheelColumn(
                        items = minuteItems,
                        selectedIndex = minuteIndex,
                        onSelectedIndexChange = { index ->
                            minuteIndex = index
                            writeDue()
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
                }
            }

            Spacer(Modifier.height(18.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    T("强制置顶", size = 16, weight = FontWeight.Medium)
                    Spacer(Modifier.height(2.dp))
                    T("不管截止时间，始终排在最前面", size = 12, color = Ink.Hint)
                }
                MochiSwitch(checked = pinned, onCheckedChange = { pinned = it })
            }

            Spacer(Modifier.height(18.dp))
            GroupTitle("重复", topPadding = 0.dp)
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(repeatScroll),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Repeat.options.forEach { (value, label) ->
                    DueChip(label, repeat == value) {
                        repeat = value
                        // 选了重复但还没定截止时间时，默认从今天开始
                        if (value.isNotEmpty() && due.isEmpty()) due = "今天"
                    }
                }
            }
            if (repeat.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                T("完成后会自动生成下一次，子任务进度会重置。", size = 12, color = Ink.Hint)
            }

            Spacer(Modifier.height(18.dp))
            GroupTitle("标签", topPadding = 0.dp)
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                FieldBox(
                    value = tagInput,
                    onValueChange = { if (it.length <= 12) tagInput = it },
                    placeholder = "输入标签，如 工作",
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                MiniAction("添加") {
                    // 允许用户带 # 输入，统一去掉前缀后再存
                    val value = tagInput.trim().trimStart('#').trim()
                    if (value.isNotEmpty() && tags.size < 6 && value !in tags) {
                        tags = tags + value
                        tagInput = ""
                    }
                }
            }
            if (tags.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(tagScroll),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    tags.forEach { tag ->
                        MochiChip(
                            label = "#$tag",
                            selected = false,
                            onClick = { tags = tags - tag },
                        )
                    }
                }
            }

            Spacer(Modifier.height(18.dp))
            GroupTitle("子任务", topPadding = 0.dp)
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                FieldBox(
                    value = subtaskInput,
                    onValueChange = { if (it.length <= 60) subtaskInput = it },
                    placeholder = "拆成更小的步骤（可选）",
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                MiniAction("添加") {
                    val text = subtaskInput.trim()
                    if (text.isNotEmpty() && subtasks.size < 20) {
                        val id = maxOf(
                            System.currentTimeMillis(),
                            (subtasks.maxOfOrNull { it.id } ?: 0L) + 1L,
                        )
                        subtasks = subtasks + Subtask(id = id, text = text)
                        subtaskInput = ""
                    }
                }
            }
            if (subtasks.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                subtasks.forEachIndexed { index, sub ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CheckCircle(checked = sub.done) {
                            subtasks = subtasks.map {
                                if (it.id == sub.id) it.copy(done = !it.done) else it
                            }
                        }
                        Spacer(Modifier.width(10.dp))
                        T(
                            sub.text,
                            size = 15,
                            color = if (sub.done) Ink.Sub else Ink.Text,
                            maxLines = 2,
                            modifier = Modifier.weight(1f),
                        )
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .clickable { subtasks = subtasks.filterNot { it.id == sub.id } },
                            contentAlignment = Alignment.Center,
                        ) {
                            MochiIonicon("close", size = 16.dp, tint = Ink.Hint)
                        }
                    }
                    if (index != subtasks.lastIndex) RowDivider(inset = 0.dp)
                }
            }

            Spacer(Modifier.height(18.dp))
            PillButton(
                text = "保存",
                modifier = Modifier.fillMaxWidth(),
                enabled = canSave,
                onClick = {
                    onSubmit(
                        title,
                        note,
                        due,
                        if (due.isEmpty()) "" else repeat,
                        pinned,
                        tags,
                        subtasks,
                    )
                },
            )

            if (original != null) {
                Spacer(Modifier.height(12.dp))
                DeleteButton(
                    confirming = confirmDelete,
                    onClick = {
                        if (confirmDelete) onDelete() else confirmDelete = true
                    },
                )
            }
            Spacer(Modifier.height(10.dp))
        }
    }
}

/** 删除按钮：第一次点击变成红色确认态，3 秒内再次点击才执行删除。 */
@Composable
private fun DeleteButton(confirming: Boolean, onClick: () -> Unit) {
    val bg by animateColorAsState(
        targetValue = if (confirming) Ink.Red else Ink.Red.copy(alpha = 0.12f),
        animationSpec = spring(dampingRatio = 0.8f, stiffness = 600f),
        label = "deleteBg",
    )
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .clip(RoundedCornerShape(26.dp))
            .background(bg)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        T(
            if (confirming) "再次点击确认删除" else "删除这条待办",
            size = 17,
            weight = FontWeight.SemiBold,
            color = if (confirming) Color.White else Ink.Red,
        )
    }
}

/** 输入框，使用 Mochi 的 MochiTextField（单行 48dp 胶囊，多行自动增高）。 */
@Composable
private fun FieldBox(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    singleLine: Boolean = true,
    modifier: Modifier = Modifier,
) {
    MochiTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        placeholder = placeholder,
        singleLine = singleLine,
        maxLines = if (singleLine) 1 else 4,
    )
}

/** 输入框右侧的小号「添加」按钮。 */
@Composable
private fun MiniAction(text: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .height(48.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(Ink.Fill)
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        T(text, size = 15, weight = FontWeight.SemiBold, color = Ink.Blue)
    }
}

@Composable
private fun DueChip(label: String, selected: Boolean, onClick: () -> Unit) {
    MochiChip(
        label = label,
        selected = selected,
        onClick = onClick,
    )
}

/** 最近的周日，返回 “2026年11月29日” 这样的文案。 */
private fun weekendDue(): String {
    val now = Calendar.getInstance()
    val dow = now.get(Calendar.DAY_OF_WEEK)
    val daysToSunday = if (dow == Calendar.SUNDAY) 0 else 8 - dow
    val target = now.clone() as Calendar
    target.add(Calendar.DAY_OF_YEAR, daysToSunday)
    return "${target.get(Calendar.YEAR)}年${target.get(Calendar.MONTH) + 1}月${target.get(Calendar.DAY_OF_MONTH)}日"
}

/** 滚筒初始选中值。 */
private class PickerInitial(val year: Int, val month: Int, val day: Int, val hour: Int, val minute: Int)

/**
 * 自绘时间滚筒列（居中高亮带 + 上下渐隐 + 吸附滚动 + 无限循环）。
 * mochi 的滚筒实例会合并渲染到同一个位置、无法排成两行，时分列因此自行实现并对齐其视觉。
 *
 * 循环实现：把数据虚拟重复 100 份铺成超长列表，定位在中间段起步，上下都「滚不到头」；
 * 选中值对外仍报 0..size-1 的真实下标（对虚拟下标取模）。
 */
@Composable
private fun TimeWheelColumn(
    items: List<String>,
    selectedIndex: Int,
    onSelectedIndexChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val itemHeight = 36.dp
    val density = LocalDensity.current
    val itemHeightPx = with(density) { itemHeight.toPx() }
    val viewportCenterPx = itemHeightPx * 1.5f
    val listState = rememberLazyListState()
    val snapper = rememberSnapFlingBehavior(listState)

    val size = items.size
    // 中间段的起始虚拟下标；一次甩动远到不了边界，视觉上即无限循环
    val base = remember(size) { 50 * size }

    // 最近一次由滚筒上报的选中下标；与 selectedIndex 不一致说明是外部改值，需要跳段
    var reported by remember(size) { mutableIntStateOf(-1) }
    // 初始定位完成前不上报，避免开场误报把滚筒初始值冲掉
    var ready by remember(size) { mutableStateOf(false) }

    fun currentCenter(): Int {
        val first = listState.firstVisibleItemIndex
        val offset = listState.firstVisibleItemScrollOffset
        return ((first * itemHeightPx + offset + viewportCenterPx - itemHeightPx / 2f) / itemHeightPx).toInt()
    }

    // 初始定位与外部改值同步：跳到中间段的选中项（不播动画，模拟原生滚筒的循环感）
    LaunchedEffect(selectedIndex, size) {
        if (size == 0 || (ready && selectedIndex == reported)) return@LaunchedEffect
        ready = true
        reported = selectedIndex
        listState.scrollToItem(base + selectedIndex - 1, 0)
    }

    // 视口中心落在哪一项（换算成真实下标），变化即上报
    LaunchedEffect(size) {
        snapshotFlow { currentCenter() }.collect { center ->
            if (!ready || size == 0) return@collect
            val value = ((center % size) + size) % size
            if (value != reported) {
                reported = value
                onSelectedIndexChange(value)
            }
        }
    }

    Box(modifier = modifier.height(108.dp)) {
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth()
                .height(itemHeight)
                .clip(RoundedCornerShape(18.dp))
                .background(Ink.Fill),
        )
        LazyColumn(
            state = listState,
            flingBehavior = snapper,
            modifier = Modifier
                .fillMaxWidth()
                .height(108.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            items(size * 100) { virtual ->
                val item = items[virtual % size]
                val alpha = remember(virtual) {
                    derivedStateOf {
                        val info = listState.layoutInfo.visibleItemsInfo
                            .firstOrNull { it.index == virtual }
                        if (info == null) 0f
                        else {
                            val dist = kotlin.math.abs(info.offset + itemHeightPx / 2f - viewportCenterPx)
                            1f - (dist / viewportCenterPx).coerceIn(0f, 1f) * 0.8f
                        }
                    }
                }
                Box(
                    modifier = Modifier.height(itemHeight),
                    contentAlignment = Alignment.Center,
                ) {
                    T(
                        item,
                        size = 19,
                        weight = FontWeight.SemiBold,
                        modifier = Modifier.graphicsLayer { this.alpha = alpha.value },
                    )
                }
            }
        }
    }
}

/** 把已有 due 文案（「2026年11月27日 14:30」）解析为滚筒初始值，无法识别时取当前日期时间。 */
private fun parseDue(due: String): PickerInitial {
    val dateMatch = Regex("""(?:(\d{4})年)?(\d{1,2})月(\d{1,2})日""").find(due)
    val timeMatch = Regex("""(\d{1,2}):(\d{2})""").find(due)
    val now = LocalTime.now()
    val today = LocalDate.now()
    val month = dateMatch?.groupValues?.get(2)?.toIntOrNull()?.coerceIn(1, 12)
        ?: today.monthValue
    val day = dateMatch?.groupValues?.get(3)?.toIntOrNull()?.coerceIn(1, 31)
        ?: today.dayOfMonth
    val explicitYear = dateMatch?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1900..2200 }
    val year = explicitYear ?: run {
        // 旧数据没有年份：沿用原来的跨年规则，已过去半年以上视为明年
        val candidate = LocalDate.of(today.year, month, day.coerceAtMost(Month.of(month).length(today.isLeapYear)))
        if (candidate.isBefore(today.minusDays(180))) today.year + 1 else today.year
    }
    val hour = timeMatch?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(0, 23) ?: now.hour
    val minute = timeMatch?.groupValues?.get(2)?.toIntOrNull()?.coerceIn(0, 59) ?: now.minute
    return PickerInitial(year, month, day, hour, minute)
}
