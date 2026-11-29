package com.todo.lite.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.todo.lite.R
import com.todo.lite.update.UpdateInfo
import ui.feice.mochi.icons.MochiIconStyle
import ui.feice.mochi.icons.MochiIonicon

/** 更新弹窗：普通更新可忽略/稍后，强制更新只能走主按钮。 */
@Composable
fun UpdateDialog(
    info: UpdateInfo,
    downloading: Boolean,
    onPrimary: () -> Unit,
    onIgnore: () -> Unit,
    onDismiss: () -> Unit,
) {
    val canDismiss = !info.force
    Dialog(
        onDismissRequest = { if (canDismiss) onDismiss() },
        properties = DialogProperties(
            dismissOnBackPress = canDismiss,
            dismissOnClickOutside = canDismiss,
        ),
    ) {
        // 入场动画：轻微放大 + 淡入，比直接闪现柔和
        var visible by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { visible = true }
        val scale by animateFloatAsState(
            targetValue = if (visible) 1f else 0.92f,
            animationSpec = spring(dampingRatio = 0.72f, stiffness = 420f),
            label = "updateScale",
        )
        val alpha by animateFloatAsState(
            targetValue = if (visible) 1f else 0f,
            animationSpec = tween(durationMillis = 160),
            label = "updateAlpha",
        )

        val accent = if (info.force) Ink.Red else Ink.Blue
        val icon = if (info.force) "alert-circle" else "cloud-download"

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    this.alpha = alpha
                }
                .shadow(elevation = 24.dp, shape = RoundedCornerShape(30.dp))
                .clip(RoundedCornerShape(30.dp))
                .background(Ink.Card)
                .padding(horizontal = 22.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // 顶部图标：普通更新为下载图标，强制更新换成警示图标
            Box(
                modifier = Modifier
                    .size(66.dp)
                    .clip(CircleShape)
                    .background(accent.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                MochiIonicon(icon, size = 34.dp, style = MochiIconStyle.Filled, tint = accent)
            }

            Spacer(Modifier.height(14.dp))
            T(
                stringResource(R.string.update_dialog_title, info.versionName),
                size = 20,
                weight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            )

            Spacer(Modifier.height(18.dp))

            // 更新日志放进浅色分组卡片，和关于页的卡片风格保持一致
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(Ink.Bg)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                T(
                    stringResource(R.string.update_log_title),
                    size = 13,
                    weight = FontWeight.SemiBold,
                    color = Ink.Sub,
                )
                Spacer(Modifier.height(10.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 232.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    if (info.changelog.isEmpty()) {
                        T(
                            stringResource(R.string.update_log_default),
                            size = 14,
                            color = Ink.Sub,
                        )
                    } else {
                        info.changelog.forEachIndexed { index, item ->
                            if (index > 0) Spacer(Modifier.height(9.dp))
                            Row(verticalAlignment = Alignment.Top) {
                                Box(
                                    modifier = Modifier
                                        .padding(top = 7.dp)
                                        .size(5.dp)
                                        .clip(CircleShape)
                                        .background(accent.copy(alpha = 0.85f)),
                                )
                                Spacer(Modifier.width(9.dp))
                                T(item, size = 14, color = Ink.Text)
                            }
                        }
                    }
                }
            }

            if (info.force) {
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Ink.Red.copy(alpha = 0.12f))
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MochiIonicon(
                        "alert-circle",
                        size = 17.dp,
                        style = MochiIconStyle.Filled,
                        tint = Ink.Red,
                    )
                    Spacer(Modifier.width(8.dp))
                    T(
                        stringResource(R.string.update_force_note),
                        size = 13,
                        weight = FontWeight.Medium,
                        color = Ink.Red,
                    )
                }
            }

            Spacer(Modifier.height(22.dp))
            val primaryLabel = when {
                downloading -> stringResource(R.string.update_downloading_button)
                info.panUrl.isNotEmpty() -> stringResource(R.string.update_download_pan)
                else -> stringResource(R.string.update_install_now)
            }
            // 不用 PillButton：深色模式下它的主题色偏浅，白字对比度不够
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .clip(RoundedCornerShape(25.dp))
                    .background(if (downloading) Ink.Fill else Ink.Blue)
                    .clickable(enabled = !downloading, onClick = onPrimary),
                contentAlignment = Alignment.Center,
            ) {
                T(
                    primaryLabel,
                    size = 17,
                    weight = FontWeight.SemiBold,
                    color = if (downloading) Ink.Sub else Color.White,
                )
            }

            if (canDismiss) {
                Spacer(Modifier.height(6.dp))
                // 忽略与稍后同为次要操作，合并成一行文字按钮，避免按钮堆叠过重
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(22.dp))
                            .clickable(onClick = onIgnore),
                        contentAlignment = Alignment.Center,
                    ) {
                        T(
                            stringResource(R.string.update_ignore_version),
                            size = 14,
                            weight = FontWeight.Medium,
                            color = Ink.Sub,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .width(1.dp)
                            .height(15.dp)
                            .background(Ink.Divider),
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(22.dp))
                            .clickable(onClick = onDismiss),
                        contentAlignment = Alignment.Center,
                    ) {
                        T(
                            stringResource(R.string.update_later),
                            size = 14,
                            weight = FontWeight.Medium,
                            color = Ink.Sub,
                        )
                    }
                }
            }
        }
    }
}
