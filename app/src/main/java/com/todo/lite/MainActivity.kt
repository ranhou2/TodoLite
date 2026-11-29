package com.todo.lite

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.todo.lite.data.EXTRA_FOCUS_TODO
import com.todo.lite.data.ReminderScheduler
import com.todo.lite.data.SettingsStore
import com.todo.lite.data.Todo
import com.todo.lite.data.TodoState
import com.todo.lite.data.TodoStore
import com.todo.lite.ui.AppearanceScreen
import com.todo.lite.widget.WidgetData
import com.todo.lite.ui.DoneScreen
import com.todo.lite.ui.RemindScreen
import com.todo.lite.ui.WelcomeDialog
import com.todo.lite.ui.EditorRequest
import com.todo.lite.ui.Ink
import com.todo.lite.ui.ProfileScreen
import com.todo.lite.ui.TodoEditorContent
import com.todo.lite.ui.TodoScreen
import com.todo.lite.ui.UpdateDialog
import com.todo.lite.update.AppUpdater
import com.todo.lite.update.DownloadResult
import com.todo.lite.update.InstallResult
import com.todo.lite.update.UpdateInfo
import com.todo.lite.update.UpdateResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ui.feice.mochi.basic.MochiSheet
import ui.feice.mochi.basic.MochiSheetDetent
import ui.feice.mochi.basic.MochiToastHost
import ui.feice.mochi.basic.mochiSheetBackdrop
import ui.feice.mochi.basic.rememberMochiSheetState
import ui.feice.mochi.basic.rememberMochiToastState
import ui.feice.mochi.effect.overscroll.ProvideMochiOverscroll
import ui.feice.mochi.theme.MochiTheme
import ui.feice.mochi.theme.PaletteStyle
import ui.feice.mochi.theme.darkColorScheme
import ui.feice.mochi.theme.lightColorScheme
import ui.feice.mochi.utils.mochiEnableEdgeToEdge

private const val TabTodo = 0
private const val TabDone = 1
private const val TabProfile = 2

/** 桌面长按图标的「新建待办」快捷方式动作。 */
const val ACTION_NEW_TODO = "com.todo.lite.NEW_TODO"

class MainActivity : ComponentActivity() {

    /** 通知点击带来的「定位这条待办」请求；null 表示没有。 */
    var focusRequest by mutableStateOf<Long?>(null)
        private set

    /** 快捷方式新建请求计数，每来一次加一。 */
    var newTodoRequest by mutableStateOf(0)
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        mochiEnableEdgeToEdge()
        super.onCreate(savedInstanceState)
        focusRequest = intent?.getLongExtra(EXTRA_FOCUS_TODO, 0L)?.takeIf { it > 0L }
        if (intent?.action == ACTION_NEW_TODO) newTodoRequest++
        setContent {
            TodoLiteApp(
                focus = focusRequest,
                newTodoRequest = newTodoRequest,
                onFocusConsumed = { focusRequest = null },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // 应用在前台时点通知 / 快捷方式走这里；singleTop 复用现有实例
        if (intent.action == ACTION_NEW_TODO) {
            newTodoRequest++
            return
        }
        intent.getLongExtra(EXTRA_FOCUS_TODO, 0L).takeIf { it > 0L }?.let { focusRequest = it }
    }
}

@Composable
private fun TodoLiteApp(focus: Long?, newTodoRequest: Int, onFocusConsumed: () -> Unit) {
    val appContext = LocalContext.current.applicationContext
    val settings = remember { SettingsStore(appContext) }
    var accent by remember { mutableStateOf(settings.loadAccent()) }
    var themeMode by remember { mutableStateOf(settings.loadThemeMode()) }
    val dark = when (themeMode) {
        SettingsStore.THEME_LIGHT -> false
        SettingsStore.THEME_DARK -> true
        else -> isSystemInDarkTheme()
    }
    // 主题色切换时做 380ms 的颜色过渡，按钮、勾选框、标签一起渐变而不是瞬间跳变
    val animatedAccent by animateColorAsState(
        targetValue = accent,
        animationSpec = tween(durationMillis = 380, easing = FastOutSlowInEasing),
        label = "accentTransition",
    )
    SideEffect {
        Ink.Accent = animatedAccent
        Ink.applyDark(dark)
    }
    val colorScheme = remember(animatedAccent, dark) {
        if (dark) darkColorScheme(animatedAccent, PaletteStyle.Fidelity)
        else lightColorScheme(animatedAccent, PaletteStyle.Fidelity)
    }

    MochiTheme(colors = colorScheme) {
        val toast = rememberMochiToastState()
        // 与桌面小组件共用同一份状态，避免小组件勾选被内存旧数据覆盖
        val state = remember { WidgetData.get(appContext) }
        val sheet = rememberMochiSheetState(detents = listOf(MochiSheetDetent.Large))
        var tab by remember { mutableIntStateOf(TabTodo) }
        var sheetRequest by remember { mutableStateOf<EditorRequest>(EditorRequest.New) }
        var editorKey by remember { mutableIntStateOf(0) }
        var showAppearance by remember { mutableStateOf(false) }
        var showRemind by remember { mutableStateOf(false) }
        var remindLead by remember { mutableStateOf(settings.loadRemindLead()) }
        val scope = rememberCoroutineScope()
        var showWelcome by remember { mutableStateOf(!settings.hasSeenWelcome()) }
        val message: (String) -> Unit = remember { { toast.show(it) } }
        val selectTab: (Int) -> Unit = remember { { tab = it } }

        val updater = remember { AppUpdater(appContext) }
        var updateInfo by remember { mutableStateOf<UpdateInfo?>(null) }
        var updateChecking by remember { mutableStateOf(false) }
        var updateDownloading by remember { mutableStateOf(false) }

        val openExternal: (String) -> Unit = { url ->
            runCatching {
                appContext.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse(url))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }.onFailure {
                message(appContext.getString(R.string.update_error_no_browser))
            }
        }

        // manual 为 true 时每个结果都给提示；静默检查失败只写 AppUpdate 日志
        val checkForUpdate: (Boolean) -> Unit = { manual ->
            if (!updateChecking) {
                updateChecking = true
                if (manual) message(appContext.getString(R.string.update_check_manual_checking))
                updater.check { result ->
                    updateChecking = false
                    when (result) {
                        is UpdateResult.Available -> {
                            if (updateInfo == null) updateInfo = result.info
                        }
                        is UpdateResult.UpToDate -> if (manual) {
                            message(
                                appContext.getString(
                                    R.string.update_check_latest,
                                    result.currentVersionName,
                                )
                            )
                        }
                        is UpdateResult.Ignored -> if (manual) {
                            message(
                                appContext.getString(
                                    R.string.update_check_ignored,
                                    result.versionName,
                                )
                            )
                        }
                        is UpdateResult.Failed -> if (manual) {
                            message(
                                appContext.getString(
                                    R.string.update_check_failed,
                                    result.reason,
                                )
                            )
                        }
                    }
                }
            }
        }

        val toggle: (Todo) -> Unit = { todo ->
            val willRepeat = !todo.done && todo.repeat.isNotEmpty()
            state.toggle(todo.id)
            message(
                when {
                    todo.done -> "已放回待办"
                    willRepeat -> "已完成，下一次已自动排好"
                    else -> "完成了一件，真不错"
                }
            )
        }

        val delete: (Todo) -> Unit = { todo ->
            state.remove(todo.id)
            // 提示条保留 3 秒，点一下即可放回
            toast.show("已删除", "点此撤销", null, 3000L) {
                state.restore(todo)
            }
        }

        val openEditor: (EditorRequest) -> Unit = { request ->
            sheetRequest = request
            editorKey++
            sheet.show()
        }

        // 桌面快捷方式「新建待办」：每来一次请求就打开新建面板
        LaunchedEffect(newTodoRequest) {
            if (newTodoRequest > 0) openEditor(EditorRequest.New)
        }

        // 二级页（外观 / 提醒）打开时，返回手势或返回键先回到「我的」，而不是退出应用
        BackHandler(enabled = showAppearance || showRemind) {
            showAppearance = false
            showRemind = false
        }

        // 启动时按最新设置与数据重排一遍截止提醒
        LaunchedEffect(Unit) {
            withContext(Dispatchers.IO) {
                ReminderScheduler.rescheduleAll(appContext)
            }
        }

        // 冷启动静默检查更新：延迟 1.5 秒，失败不打扰用户
        LaunchedEffect(Unit) {
            delay(1500)
            checkForUpdate(false)
        }

        // 通知点击直达：切到待办页，由 TodoScreen 滚动定位并高亮
        LaunchedEffect(focus) {
            if (focus != null) tab = TabTodo
        }

        ProvideMochiOverscroll {
            Box(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .mochiSheetBackdrop(sheet),
                ) {
                    // 页面瞬时切换（跟手）：切页动画交给底栏指示器的弹簧滑动表达
                    when (tab) {
                        TabDone -> DoneScreen(
                            state = state,
                            onSelectTab = selectTab,
                            onToggle = toggle,
                            onOpen = { openEditor(EditorRequest.Edit(it)) },
                            onDelete = delete,
                        )
                        TabProfile -> ProfileScreen(
                            state = state,
                            onSelectTab = selectTab,
                            onMessage = message,
                            accent = accent,
                            remindLead = remindLead,
                            themeMode = themeMode,
                            updateChecking = updateChecking,
                            onCheckUpdate = { checkForUpdate(true) },
                            onOpenAppearance = { showAppearance = true },
                            onOpenRemind = { showRemind = true },
                        )
                        else -> TodoScreen(
                            state = state,
                            onSelectTab = selectTab,
                            onAdd = { openEditor(EditorRequest.New) },
                            onOpen = { openEditor(EditorRequest.Edit(it)) },
                            onToggle = toggle,
                            onDelete = delete,
                            onMove = { id, index -> state.move(id, index) },
                            onToggleSubtask = { todoId, subId -> state.toggleSubtask(todoId, subId) },
                            focusTodoId = focus,
                            onFocusHandled = onFocusConsumed,
                        )
                    }
                }

                // 二级选色页：模拟 iOS push，从右侧滑入，返回时滑出
                AnimatedVisibility(
                    visible = showAppearance,
                    enter = slideInHorizontally(
                        animationSpec = tween(320, easing = FastOutSlowInEasing),
                    ) { it } + fadeIn(tween(180)),
                    exit = slideOutHorizontally(
                        animationSpec = tween(300, easing = FastOutSlowInEasing),
                    ) { it } + fadeOut(tween(150)),
                ) {
                    Box(modifier = Modifier.fillMaxSize().background(Ink.Bg)) {
                        AppearanceScreen(
                            accent = accent,
                            onAccentChange = {
                                accent = it
                                settings.saveAccent(it)
                            },
                            themeMode = themeMode,
                            onThemeModeChange = {
                                themeMode = it
                                settings.saveThemeMode(it)
                            },
                            onBack = { showAppearance = false },
                            onSelectTab = {
                                tab = it
                                showAppearance = false
                            },
                        )
                    }
                }

                // 二级提醒设置页：与选色页同样的 push 动画
                AnimatedVisibility(
                    visible = showRemind,
                    enter = slideInHorizontally(
                        animationSpec = tween(320, easing = FastOutSlowInEasing),
                    ) { it } + fadeIn(tween(180)),
                    exit = slideOutHorizontally(
                        animationSpec = tween(300, easing = FastOutSlowInEasing),
                    ) { it } + fadeOut(tween(150)),
                ) {
                    Box(modifier = Modifier.fillMaxSize().background(Ink.Bg)) {
                        RemindScreen(
                            lead = remindLead,
                            onLeadChange = { lead ->
                                remindLead = lead
                                settings.saveRemindLead(lead)
                                scope.launch(Dispatchers.IO) {
                                    ReminderScheduler.rescheduleAll(appContext)
                                }
                            },
                            onBack = { showRemind = false },
                            onSelectTab = {
                                tab = it
                                showRemind = false
                            },
                            onMessage = message,
                        )
                    }
                }

                MochiSheet(sheet, onDismiss = { }, color = Ink.Bg) {
                    key(editorKey) {
                        TodoEditorContent(
                            request = sheetRequest,
                            onClose = { sheet.hide() },
                            onSubmit = { title, note, due, repeat, pinned, tags, subtasks ->
                                val editing = sheetRequest as? EditorRequest.Edit
                                if (editing == null) {
                                    state.add(title, note, due, repeat, tags, subtasks, pinned)
                                    message("已添加：$title")
                                } else {
                                    state.update(editing.todo.id, title, note, due, repeat, tags, subtasks, pinned)
                                    message("已保存修改")
                                }
                                sheet.hide()
                            },
                            onDelete = {
                                (sheetRequest as? EditorRequest.Edit)?.let { editing ->
                                    delete(editing.todo)
                                }
                                sheet.hide()
                            },
                        )
                    }
                }

                MochiToastHost(toast)

                if (showWelcome) {
                    WelcomeDialog(
                        onStart = {
                            settings.markWelcomeSeen()
                            showWelcome = false
                        },
                    )
                }

                updateInfo?.let { info ->
                    UpdateDialog(
                        info = info,
                        downloading = updateDownloading,
                        onDismiss = { updateInfo = null },
                        onIgnore = {
                            updater.ignore(info.versionCode)
                            updateInfo = null
                        },
                        onPrimary = {
                            if (info.panUrl.isNotEmpty()) {
                                openExternal(info.panUrl)
                            } else {
                                updateDownloading = true
                                message(appContext.getString(R.string.update_downloading))
                                updater.download(info) { result ->
                                    updateDownloading = false
                                    when (result) {
                                        is DownloadResult.Success -> {
                                            updateInfo = null
                                            when (val install = updater.install(result.file)) {
                                                InstallResult.STARTED -> Unit
                                                InstallResult.NEED_PERMISSION -> message(
                                                    appContext.getString(R.string.update_install_permission)
                                                )
                                                InstallResult.NO_INSTALLER -> message(
                                                    appContext.getString(R.string.update_install_no_handler)
                                                )
                                            }
                                        }
                                        is DownloadResult.Failed -> message(
                                            appContext.getString(
                                                R.string.update_download_failed,
                                                result.reason,
                                            )
                                        )
                                    }
                                }
                            }
                        },
                    )
                }
            }
        }
    }
}
