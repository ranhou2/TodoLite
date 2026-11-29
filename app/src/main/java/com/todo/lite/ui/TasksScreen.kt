package com.todo.lite.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.todo.lite.data.Due
import com.todo.lite.data.Repeat
import com.todo.lite.data.Subtask
import com.todo.lite.data.Todo
import com.todo.lite.data.TodoState
import com.todo.lite.data.isTodoOverdue
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import ui.feice.mochi.basic.MochiChip
import ui.feice.mochi.icons.MochiIonicon

@Composable
fun TodoScreen(
    state: TodoState,
    onSelectTab: (Int) -> Unit,
    onAdd: () -> Unit,
    onOpen: (Todo) -> Unit,
    onToggle: (Todo) -> Unit,
    onDelete: (Todo) -> Unit,
    onMove: (Long, Int) -> Unit = { _, _ -> },
    onToggleSubtask: (Long, Long) -> Unit = { _, _ -> },
    focusTodoId: Long? = null,
    onFocusHandled: () -> Unit = {},
) {
    val listState = rememberLazyListState()
    val haptics = LocalHapticFeedback.current
    var query by remember { mutableStateOf("") }
    var activeTag by remember { mutableStateOf<String?>(null) }
    var expandedIds by remember { mutableStateOf(setOf<Long>()) }
    var draggingId by remember { mutableStateOf<Long?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    var dragTop by remember { mutableFloatStateOf(0f) }
    var dragHeight by remember { mutableFloatStateOf(0f) }

    val allTags = remember(state.items) {
        state.items.flatMap { it.tags }.distinct().sorted()
    }
    val filterActive = query.isNotBlank() || activeTag != null
    fun matches(todo: Todo): Boolean {
        if (activeTag != null && activeTag !in todo.tags) return false
        val keyword = query.trim()
        if (keyword.isEmpty()) return true
        return todo.title.contains(keyword, ignoreCase = true) ||
            todo.note.contains(keyword, ignoreCase = true) ||
            todo.tags.any { it.contains(keyword, ignoreCase = true) } ||
            todo.subtasks.any { it.text.contains(keyword, ignoreCase = true) }
    }
    val pending = remember(state.pending, query, activeTag) { state.pending.filter(::matches) }
    val done = remember(state.done, query, activeTag) { state.done.filter(::matches) }
    val overdue = pending.count { isTodoOverdue(it) }
    val subtitle = when {
        state.items.isEmpty() -> "还没有待办，先写下第一件事"
        filterActive && pending.isEmpty() && done.isEmpty() -> "没有匹配的待办"
        filterActive -> "找到 ${pending.size + done.size} 项"
        pending.isEmpty() -> "全部完成，给自己一点奖励"
        overdue > 0 -> "有 $overdue 项已逾期，先处理它们"
        else -> "还有 ${pending.size} 项待完成"
    }

    // 通知点击直达：滚动到对应条目，高亮展示 1.6 秒后回调清除
    LaunchedEffect(focusTodoId, pending.size, done.size) {
        val id = focusTodoId ?: return@LaunchedEffect
        val pendingIndex = pending.indexOfFirst { it.id == id }
        val doneIndex = done.indexOfFirst { it.id == id }
        val target = when {
            pendingIndex >= 0 -> pendingIndex + 1
            doneIndex in 0 until InlineDoneLimit ->
                (if (pending.isNotEmpty()) pending.size + 1 else 0) + 1 + doneIndex
            else -> -1
        }
        if (target >= 0) {
            listState.animateScrollToItem(target)
            kotlinx.coroutines.delay(1600)
        }
        onFocusHandled()
    }

    // 长按拖拽排序：按下时记录条目位置，松手时按拖动中心计算目标下标
    val resetDrag = {
        draggingId = null
        dragOffset = 0f
        dragTop = 0f
        dragHeight = 0f
    }
    val startDrag: (Long) -> Unit = { id ->
        val info = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == id }
        if (info != null) {
            draggingId = id
            dragOffset = 0f
            dragTop = info.offset.toFloat()
            dragHeight = info.size.toFloat()
        }
    }
    val dragBy: (Float) -> Unit = { delta -> if (draggingId != null) dragOffset += delta }
    val endDrag: () -> Unit = {
        val id = draggingId
        if (id != null && dragHeight > 0f) {
            val center = dragTop + dragOffset + dragHeight / 2f
            val pendingIds = state.pending.map { it.id }
            val visiblePending = listState.layoutInfo.visibleItemsInfo.filter {
                val key = it.key as? Long ?: return@filter false
                key in pendingIds
            }
            val firstVisibleId = visiblePending.firstOrNull()?.key as? Long
            val firstVisibleIndex = if (firstVisibleId != null) pendingIds.indexOf(firstVisibleId) else 0
            val from = pendingIds.indexOf(id)
            if (from >= 0) {
                var before = firstVisibleIndex
                if (from < firstVisibleIndex) before -= 1
                before += visiblePending.count {
                    it.key != id && it.offset + it.size / 2f < center
                }
                val target = before.coerceIn(0, pendingIds.size - 1)
                if (target != from) {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onMove(id, target)
                }
            }
        }
        resetDrag()
    }

    AppScaffold(
        title = "待办",
        subtitle = subtitle,
        selectedTab = 0,
        onSelectTab = onSelectTab,
        showVersion = false,
        listState = listState,
        floating = { FabButton(onClick = onAdd) },
        action = {
            // 与「待办」标题同一行、各占一半，做成紧凑的胶囊搜索框
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(40.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(Ink.Fill)
                    .padding(start = 12.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MochiIonicon("search", size = 15.dp, tint = Ink.Hint)
                Spacer(Modifier.width(6.dp))
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    textStyle = TextStyle(fontSize = 13.sp, color = Ink.Text),
                    cursorBrush = SolidColor(Ink.Accent),
                    decorationBox = { inner ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (query.isEmpty()) T("搜索", size = 13, color = Ink.Hint)
                            inner()
                        }
                    },
                )
                if (query.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(RoundedCornerShape(13.dp))
                            .clickable { query = "" },
                        contentAlignment = Alignment.Center,
                    ) {
                        MochiIonicon("close", size = 14.dp, tint = Ink.Hint)
                    }
                }
            }
        },
        header = {
            if (allTags.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MochiChip(
                        label = "全部",
                        selected = activeTag == null,
                        onClick = { activeTag = null },
                    )
                    allTags.forEach { tag ->
                        MochiChip(
                            label = "#$tag",
                            selected = activeTag == tag,
                            onClick = { activeTag = if (activeTag == tag) null else tag },
                        )
                    }
                }
            }
        },
    ) {
        when {
            state.items.isEmpty() -> item {
                EmptyCard(
                    icon = "list",
                    tint = Ink.Blue,
                    title = "开始今天的清单",
                    desc = "点右下角的 + 新建一条待办。",
                )
            }
            filterActive && pending.isEmpty() && done.isEmpty() -> item {
                EmptyCard(
                    icon = "search",
                    tint = Ink.Purple,
                    title = "没有找到匹配的待办",
                    desc = "换个关键词，或点「全部」清除标签筛选。",
                )
            }
            else -> {
                if (pending.isNotEmpty()) {
                    item { GroupTitle("待完成 · ${pending.size}") }
                    itemsIndexed(
                        items = pending,
                        key = { _, todo -> todo.id },
                    ) { index, todo ->
                        TodoRowItem(
                            modifier = Modifier.animateItem(
                                fadeInSpec = spring(dampingRatio = 0.9f, stiffness = 500f),
                                placementSpec = spring(dampingRatio = 0.9f, stiffness = 500f),
                                fadeOutSpec = tween(durationMillis = 140),
                            ),
                            shape = groupShape(index, pending.size),
                            showDivider = index != pending.lastIndex,
                            todo = todo,
                            highlight = todo.id == focusTodoId,
                            expanded = todo.id in expandedIds,
                            onToggleExpand = {
                                expandedIds = if (todo.id in expandedIds) {
                                    expandedIds - todo.id
                                } else {
                                    expandedIds + todo.id
                                }
                            },
                            onToggleSubtask = { sub -> onToggleSubtask(todo.id, sub.id) },
                            dragging = draggingId == todo.id,
                            dragOffset = { if (draggingId == todo.id) dragOffset else 0f },
                            onDragStart = if (!filterActive) {
                                {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    startDrag(todo.id)
                                }
                            } else {
                                null
                            },
                            onDrag = dragBy,
                            onDragEnd = endDrag,
                            onToggle = { onToggle(todo) },
                            onClick = { onOpen(todo) },
                            onDelete = { onDelete(todo) },
                        )
                    }
                }

                if (done.isNotEmpty()) {
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectTab(1) }
                                .padding(horizontal = 4.dp, vertical = 2.dp)
                                .padding(top = 14.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            T("已完成 ${done.size} 项", size = 14, color = Ink.Sub)
                            Spacer(Modifier.weight(1f))
                            MochiIonicon("chevron-forward", size = 16.dp, tint = Ink.Chevron)
                        }
                    }
                    // 完成的条目就近展示，勾选后由 animateItem 从待完成组滑入这里
                    val inlineDone = done.take(InlineDoneLimit)
                    itemsIndexed(
                        items = inlineDone,
                        key = { _, todo -> todo.id },
                    ) { index, todo ->
                        TodoRowItem(
                            modifier = Modifier.animateItem(
                                fadeInSpec = spring(dampingRatio = 0.9f, stiffness = 500f),
                                placementSpec = spring(dampingRatio = 0.9f, stiffness = 500f),
                                fadeOutSpec = tween(durationMillis = 140),
                            ),
                            shape = groupShape(index, inlineDone.size),
                            showDivider = index != inlineDone.lastIndex,
                            todo = todo,
                            highlight = todo.id == focusTodoId,
                            expanded = todo.id in expandedIds,
                            onToggleExpand = {
                                expandedIds = if (todo.id in expandedIds) {
                                    expandedIds - todo.id
                                } else {
                                    expandedIds + todo.id
                                }
                            },
                            onToggleSubtask = { sub -> onToggleSubtask(todo.id, sub.id) },
                            onToggle = { onToggle(todo) },
                            onClick = { onOpen(todo) },
                            onDelete = { onDelete(todo) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun DoneScreen(
    state: TodoState,
    onSelectTab: (Int) -> Unit,
    onToggle: (Todo) -> Unit,
    onOpen: (Todo) -> Unit,
    onDelete: (Todo) -> Unit,
) {
    val done = state.done

    AppScaffold(
        title = "完成",
        subtitle = if (done.isEmpty()) "还没有完成的任务" else "共完成 ${done.size} 项，继续保持",
        selectedTab = 1,
        onSelectTab = onSelectTab,
    ) {
        if (done.isEmpty()) {
            item {
                EmptyCard(
                    icon = "checkmark-done-circle",
                    tint = Ink.Green,
                    title = "这里空空的",
                    desc = "勾选待办后，任务会出现在这里。",
                )
            }
        } else {
            item { GroupTitle("已完成 · ${done.size}") }
            itemsIndexed(
                items = done,
                key = { _, todo -> todo.id },
            ) { index, todo ->
                TodoRowItem(
                    modifier = Modifier.animateItem(
                        fadeInSpec = spring(dampingRatio = 0.9f, stiffness = 500f),
                        placementSpec = spring(dampingRatio = 0.9f, stiffness = 500f),
                        fadeOutSpec = tween(durationMillis = 140),
                    ),
                    shape = groupShape(index, done.size),
                    showDivider = index != done.lastIndex,
                    todo = todo,
                    onToggle = { onToggle(todo) },
                    onClick = { onOpen(todo) },
                    onDelete = { onDelete(todo) },
                )
            }
            item {
                T(
                    "轻点圆圈可以把任务放回待办",
                    size = 13,
                    color = Ink.Hint,
                    modifier = Modifier
                        .padding(horizontal = 4.dp)
                        .padding(top = 14.dp),
                )
            }
        }
    }
}

/**
 * 单条列表行：作为 LazyColumn 的独立 item，由 animateItem 负责
 * 出现、移动和移除的动画（与 iOS / Mochi 列表一致的顺滑手感）。
 */
@Composable
private fun TodoRowItem(
    modifier: Modifier = Modifier,
    shape: Shape,
    showDivider: Boolean,
    todo: Todo,
    highlight: Boolean = false,
    expanded: Boolean = false,
    onToggleExpand: (() -> Unit)? = null,
    onToggleSubtask: ((Subtask) -> Unit)? = null,
    dragging: Boolean = false,
    dragOffset: () -> Float = { 0f },
    onDragStart: (() -> Unit)? = null,
    onDrag: ((Float) -> Unit)? = null,
    onDragEnd: (() -> Unit)? = null,
    onToggle: () -> Unit,
    onClick: () -> Unit,
    onDelete: () -> Unit,
) {
    val dragModifier = if (onDragStart != null) {
        Modifier.pointerInput(todo.id) {
            detectDragGesturesAfterLongPress(
                onDragStart = { onDragStart() },
                onDrag = { change, amount ->
                    change.consume()
                    onDrag?.invoke(amount.y)
                },
                onDragEnd = { onDragEnd?.invoke() },
                onDragCancel = { onDragEnd?.invoke() },
            )
        }
    } else {
        Modifier
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(if (dragging) Modifier.zIndex(2f) else Modifier)
            .graphicsLayer {
                if (dragging) {
                    translationY = dragOffset()
                    scaleX = 1.02f
                    scaleY = 1.02f
                }
            }
            .clip(shape)
            .background(Ink.Card)
            .then(dragModifier),
    ) {
        SwipeToDelete(onDelete = onDelete) {
            TodoRow(
                todo = todo,
                onToggle = onToggle,
                onClick = onClick,
                highlight = highlight,
                onToggleExpand = onToggleExpand,
                showDragHandle = onDragStart != null,
            )
        }
        AnimatedVisibility(
            visible = expanded && todo.subtasks.isNotEmpty(),
            enter = expandVertically(animationSpec = spring(dampingRatio = 0.85f, stiffness = 380f)),
            exit = shrinkVertically(animationSpec = spring(dampingRatio = 0.85f, stiffness = 380f)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 46.dp, end = 16.dp, bottom = 12.dp),
            ) {
                todo.subtasks.forEach { sub ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(38.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CheckCircle(checked = sub.done) { onToggleSubtask?.invoke(sub) }
                        Spacer(Modifier.width(10.dp))
                        T(
                            sub.text,
                            size = 14,
                            color = if (sub.done) Ink.Sub else Ink.Text,
                            maxLines = 2,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
        if (showDivider) RowDivider(inset = 56.dp)
    }
}

/** 分组行圆角：首行带上圆角、末行带下圆角，中间直角，拼成一张完整卡片。 */
private fun groupShape(index: Int, count: Int): Shape {
    val r = 26.dp
    return when {
        count == 1 -> RoundedCornerShape(r)
        index == 0 -> RoundedCornerShape(topStart = r, topEnd = r)
        index == count - 1 -> RoundedCornerShape(bottomStart = r, bottomEnd = r)
        else -> RoundedCornerShape(0.dp)
    }
}

/** 左滑露出红色删除区，滑过阈值或快速左滑即删除。 */
@Composable
private fun SwipeToDelete(onDelete: () -> Unit, content: @Composable () -> Unit) {
    val haptics = LocalHapticFeedback.current
    val revealPx = with(LocalDensity.current) { 88.dp.toPx() }
    var offset by remember { mutableFloatStateOf(0f) }
    var width by remember { mutableIntStateOf(0) }
    val maxDrag = if (width > 0) width.toFloat() else revealPx * 3

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .onSizeChanged { width = it.width },
    ) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .background(Ink.Red),
            contentAlignment = Alignment.CenterEnd,
        ) {
            val progress = (-offset / revealPx).coerceIn(0f, 1f)
            Box(
                modifier = Modifier
                    .padding(end = 24.dp)
                    .graphicsLayer {
                        alpha = progress
                        scaleX = 0.75f + 0.25f * progress
                        scaleY = 0.75f + 0.25f * progress
                    },
            ) {
                MochiIonicon("trash", size = 20.dp, tint = Color.White)
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset(offset.roundToInt(), 0) }
                .background(Ink.Card)
                .draggable(
                    state = rememberDraggableState { delta ->
                        offset = (offset + delta).coerceIn(-maxDrag, 0f)
                    },
                    orientation = Orientation.Horizontal,
                    onDragStopped = { velocity ->
                        val shouldDelete = offset < -revealPx || velocity < -900f
                        if (shouldDelete) {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            animate(
                                initialValue = offset,
                                targetValue = -maxDrag,
                                animationSpec = tween(durationMillis = 160),
                            ) { value, _ -> offset = value }
                            onDelete()
                        } else {
                            animate(
                                initialValue = offset,
                                targetValue = 0f,
                                animationSpec = spring(dampingRatio = 0.72f, stiffness = 380f),
                            ) { value, _ -> offset = value }
                        }
                    },
                ),
        ) {
            content()
        }
    }
}

@Composable
private fun TodoRow(
    todo: Todo,
    onToggle: () -> Unit,
    onClick: () -> Unit,
    highlight: Boolean = false,
    onToggleExpand: (() -> Unit)? = null,
    showDragHandle: Boolean = false,
) {
    val haptics = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    // 刚被勾选时整行闪一下淡绿，和勾选框、划线一起形成完整的完成反馈
    var flash by remember { mutableStateOf(false) }
    var wasDone by remember { mutableStateOf(todo.done) }
    LaunchedEffect(todo.done) {
        if (todo.done && !wasDone) {
            flash = true
            kotlinx.coroutines.delay(520)
            flash = false
        }
        wasDone = todo.done
    }
    val flashBg by animateColorAsState(
        targetValue = if (flash) Ink.Green.copy(alpha = 0.13f) else Color.Transparent,
        animationSpec = tween(durationMillis = if (flash) 120 else 420),
        label = "doneFlash",
    )
    val rowBg by animateColorAsState(
        targetValue = if (pressed) Ink.Divider.copy(alpha = 0.7f) else Color.Transparent,
        animationSpec = tween(120),
        label = "rowPress",
    )
    // 通知直达定位时的高亮底色，淡入淡出避免生硬
    val highlightBg by animateColorAsState(
        targetValue = if (highlight) Ink.Blue.copy(alpha = 0.10f) else Color.Transparent,
        animationSpec = tween(durationMillis = if (highlight) 250 else 500),
        label = "rowHighlight",
    )
    val rowScale by animateFloatAsState(
        targetValue = if (pressed) 0.985f else 1f,
        animationSpec = spring(dampingRatio = 0.8f, stiffness = 600f),
        label = "rowScale",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = rowScale
                scaleY = rowScale
            }
            .background(rowBg)
            .background(highlightBg)
            .background(flashBg)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CheckCircle(checked = todo.done) {
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            onToggle()
        }
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            val titleColor by animateColorAsState(
                targetValue = if (todo.done) Ink.Sub else Ink.Text,
                animationSpec = tween(220),
                label = "titleColor",
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (todo.pinned) {
                    MochiIonicon("pin", size = 15.dp, tint = Ink.Orange)
                    Spacer(Modifier.width(6.dp))
                }
                StrikeText(
                    text = todo.title,
                    done = todo.done,
                    color = titleColor,
                    modifier = Modifier.weight(1f),
                )
            }
            val meta = remember(todo) { rowMeta(todo) }
            val dueText = meta?.dueText
            val noteText = meta?.note.orEmpty()
            val hasSubs = todo.subtasks.isNotEmpty()
            if (dueText != null || noteText.isNotEmpty() || todo.repeat.isNotEmpty() ||
                todo.tags.isNotEmpty() || hasSubs
            ) {
                Spacer(Modifier.height(3.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    var appended = false
                    if (dueText != null) {
                        val dueColor = when (meta.dueLevel) {
                            -1 -> Ink.Red
                            0, 1 -> Ink.Orange
                            else -> Ink.Blue
                        }
                        T(dueText, size = 13, color = dueColor, maxLines = 1)
                        appended = true
                    }
                    if (noteText.isNotEmpty()) {
                        if (appended) T(" · ", size = 13, color = Ink.Hint)
                        T(noteText, size = 13, color = Ink.Sub, maxLines = 1)
                        appended = true
                    }
                    if (todo.repeat.isNotEmpty()) {
                        if (appended) T(" · ", size = 13, color = Ink.Hint)
                        T(Repeat.label(todo.repeat), size = 13, color = Ink.Purple, maxLines = 1)
                        appended = true
                    }
                    todo.tags.take(2).forEach { tag ->
                        if (appended) T(" · ", size = 13, color = Ink.Hint)
                        T("#$tag", size = 13, color = Ink.Sub, maxLines = 1)
                        appended = true
                    }
                    if (hasSubs) {
                        if (appended) Spacer(Modifier.width(6.dp))
                        val doneCount = todo.subtasks.count { it.done }
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(Ink.Fill)
                                .clickable { onToggleExpand?.invoke() }
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            T(
                                "$doneCount/${todo.subtasks.size}",
                                size = 12,
                                weight = FontWeight.Medium,
                                color = Ink.Sub,
                            )
                        }
                    }
                }
            }
        }
        if (showDragHandle) {
            // 拖拽手柄只是视觉提示，长按整行即可拖动排序
            Box(
                modifier = Modifier.size(36.dp),
                contentAlignment = Alignment.Center,
            ) {
                MochiIonicon("reorder-three", size = 20.dp, tint = Ink.Hint)
            }
            Spacer(Modifier.width(2.dp))
        }
        Spacer(Modifier.width(8.dp))
        MochiIonicon("chevron-forward", size = 16.dp, tint = Ink.Chevron)
    }
}

/** 行内次级信息：截止日期（按紧迫程度着色）加上备注，已完成显示完成时间。 */
private class RowMeta(val dueText: String?, val dueLevel: Int, val note: String)

/** 紧迫程度：-1 逾期，0 今天，1 明天，2 普通。 */
private fun rowMeta(todo: Todo): RowMeta? {
    val dueText: String?
    val dueLevel: Int
    if (todo.done || todo.due.isEmpty()) {
        dueText = null
        dueLevel = 2
    } else {
        // 优先用结构化截止时刻（写入时已含年份），旧数据回退文案解析
        val days = if (todo.dueAt > 0L) Due.daysUntilMillis(todo.dueAt) else Due.daysUntil(todo.due)
        val pastDue = if (todo.dueAt > 0L) {
            todo.dueAt < System.currentTimeMillis()
        } else {
            Due.isPastDue(todo.due)
        }
        val hasTime = todo.due.contains(':')
        // 统一按结构化时间展示，旧数据也能补上年份
        val dueLabel = if (todo.dueAt > 0L) Due.format(todo.dueAt, hasTime) else todo.due
        when {
            days == null -> {
                dueText = "截止 $dueLabel"
                dueLevel = 2
            }
            days < 0 -> {
                dueText = "已逾期"
                dueLevel = -1
            }
            days == 0 && pastDue -> {
                dueText = "已逾期"
                dueLevel = -1
            }
            days == 0 && !hasTime -> {
                dueText = "今天到期"
                dueLevel = 0
            }
            days == 1 && !hasTime -> {
                dueText = "明天到期"
                dueLevel = 1
            }
            else -> {
                dueText = "截止 $dueLabel"
                dueLevel = if (days == 0) 0 else if (days == 1) 1 else 2
            }
        }
    }
    val note = when {
        todo.note.isNotEmpty() -> todo.note
        todo.done && todo.doneAt > 0L -> "完成于 ${formatDay(todo.doneAt)}"
        else -> ""
    }
    if (dueText == null && note.isEmpty()) return null
    return RowMeta(dueText, dueLevel, note)
}

/** 只在主线程使用，复用同一个格式化实例，避免每次创建。 */
private val DayFormat = SimpleDateFormat("yyyy年M月d日", Locale.CHINA)

private fun formatDay(millis: Long): String = DayFormat.format(Date(millis))

/** 待办页就近展示的完成条目上限，更早的记录去「完成」页查看。 */
private const val InlineDoneLimit = 10

/**
 * 带划线动画的标题：勾选后线条从左到右划过（多行时逐行进行），取消勾选时反向收回。
 * 不用静态 textDecoration，改用 drawBehind 手绘线条才有「划过去」的过程感。
 */
@Composable
private fun StrikeText(text: String, done: Boolean, color: Color, modifier: Modifier = Modifier) {
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val progress by animateFloatAsState(
        targetValue = if (done) 1f else 0f,
        animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing),
        label = "strikeProgress",
    )
    BasicText(
        text = text,
        modifier = modifier.drawBehind {
            val result = layout ?: return@drawBehind
            if (progress <= 0f) return@drawBehind
            val scaled = progress * result.lineCount
            for (line in 0 until result.lineCount) {
                val lineProgress = (scaled - line).coerceIn(0f, 1f)
                if (lineProgress <= 0f) break
                val left = result.getLineLeft(line)
                val width = result.getLineRight(line) - left
                val y = (result.getLineTop(line) + result.getLineBottom(line)) / 2f
                drawLine(
                    color = color,
                    start = Offset(left, y),
                    end = Offset(left + width * lineProgress, y),
                    strokeWidth = 1.5.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }
        },
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { layout = it },
        style = TextStyle(
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium,
            color = color,
            lineHeight = (16 * 1.45f).sp,
        ),
    )
}
