package io.silentink.ime.ui

import android.content.res.Configuration
import android.os.SystemClock
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.silentink.ime.handwriting.InkPoint
import io.silentink.ime.handwriting.InkStroke
import io.silentink.ime.privacy.ClipboardEntry
import io.silentink.ime.rime.InputSchema
import io.silentink.ime.voice.VoiceUiState
import kotlin.math.PI
import kotlin.math.sin

@Composable
private fun adaptivePanelHeight(): androidx.compose.ui.unit.Dp {
    return if (LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE) 164.dp else 216.dp
}

@Composable
fun ClipboardPanel(
    entries: List<ClipboardEntry>,
    customPhrases: Map<String, List<String>> = emptyMap(),
    burnAfterPaste: Boolean,
    palette: KeyboardPalette,
    onAction: (KeyboardAction) -> Unit,
) {
    // 0 = 剪贴板, 1 = 常用语
    var activeTab by remember { mutableIntStateOf(0) }
    val phraseList = remember(customPhrases) {
        customPhrases.entries.flatMap { (code, values) -> values.map { code to it } }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(adaptivePanelHeight())
            .padding(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            listOf("剪贴板", "常用语 (${phraseList.size})").forEachIndexed { idx, label ->
                val selected = activeTab == idx
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) palette.accentKeyBackground else palette.actionKeyBackground)
                        .clickable { activeTab = idx }
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = label,
                        color = if (selected) palette.accentKeyText else palette.keyText,
                        fontSize = 11.5.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
            Spacer(modifier = Modifier.weight(1f))
            if (activeTab == 0) {
                Text(
                    text = if (burnAfterPaste) "阅后即焚" else "纯内存零落盘",
                    color = palette.keySubText,
                    fontSize = 10.5.sp,
                    maxLines = 1,
                )
            } else {
                Text(
                    text = "+ 管理常用语",
                    color = palette.accentKeyBackground,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.clickable { onAction(KeyboardAction.OpenSettingsApp) },
                )
            }
        }
        Spacer(modifier = Modifier.height(6.dp))

        if (activeTab == 1) {
            if (phraseList.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "暂无常用语，点右上角「+ 管理常用语」即可加密添加",
                        color = palette.keySubText,
                        fontSize = 12.5.sp,
                    )
                }
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(phraseList) { (code, value) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(palette.keyBackground)
                                .clickable {
                                    onAction(KeyboardAction.CommitDirect(value))
                                    onAction(KeyboardAction.OpenPanel(KeyboardPanel.KEYBOARD))
                                }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(5.dp))
                                    .background(palette.actionKeyBackground)
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = code,
                                    color = palette.accentKeyBackground,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = value,
                                color = palette.keyText,
                                fontSize = 13.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        } else if (entries.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "剪贴板为空（或已随熄屏/超时自动销毁）",
                    color = palette.keySubText,
                    fontSize = 13.sp,
                )
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(entries, key = { it.id }) { entry ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(palette.keyBackground)
                            .clickable { onAction(KeyboardAction.ClipboardPaste(entry.id, entry.text)) }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = entry.text,
                            color = palette.keyText,
                            fontSize = 13.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(
                            imageVector = Icons.Rounded.PushPin,
                            contentDescription = "置顶",
                            tint = if (entry.pinned) palette.accentKeyBackground else palette.keySubText,
                            modifier = Modifier
                                .size(20.dp)
                                .clickable { onAction(KeyboardAction.ClipboardTogglePin(entry.id)) },
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Icon(
                            imageVector = Icons.Rounded.Delete,
                            contentDescription = "删除",
                            tint = palette.keySubText,
                            modifier = Modifier
                                .size(20.dp)
                                .clickable { onAction(KeyboardAction.ClipboardDelete(entry.id)) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun EmojiAndSymbolsPanel(
    startOnSymbols: Boolean,
    autoReturnAfterSymbol: Boolean = true,
    recentEmojis: List<String> = emptyList(),
    palette: KeyboardPalette,
    onAction: (KeyboardAction) -> Unit,
) {
    // Strictly separated Emoji categories vs Symbol categories (with dynamic Recent Emojis & paired brackets!)
    val emojiTabs = remember { listOf("常用", "情绪", "手势", "生活", "国旗", "颜文字") }
    val defaultCommonEmojis = remember {
        listOf(
            "😀", "😂", "🥹", "😍", "🤔", "😎", "🥳", "😭", "😅", "🤣",
            "👍", "🙏", "❤️", "🔥", "✨", "🎉", "👌", "🤝", "💪", "👀",
            "😊", "😁", "😉", "😌", "🥰", "🤩", "😴", "🤯",
        )
    }
    val mergedCommonEmojis = remember(recentEmojis) {
        (recentEmojis + defaultCommonEmojis).distinct().take(28)
    }
    val emojiItems = remember(mergedCommonEmojis) {
        listOf(
            mergedCommonEmojis,
            listOf(
                "😀", "😃", "😄", "😁", "😆", "😅", "😂", "🤣", "🥲", "😊",
                "😇", "🙂", "🙃", "😉", "😍", "🥰", "😘", "😋", "😜", "🤪",
                "🤨", "🧐", "🤓", "😎", "🥳", "😏", "😒", "😞", "😔", "😟",
                "😕", "🙁", "😣", "😖", "😫", "😩", "🥺", "😢", "😭", "😤",
                "😠", "😡", "🤬", "🤯", "😳", "🥵", "🥶", "😱", "😨", "😰",
            ),
            listOf(
                "👍", "👎", "👏", "🙌", "👐", "🤲", "🤝", "🙏", "✌️", "🤞",
                "🤟", "🤘", "🤙", "👌", "🤌", "🤏", "👈", "👉", "👆", "👇",
                "☝️", "✋", "🤚", "🖐️", "🖖", "👋", "💪", "✍️", "🫶", "❤️",
            ),
            listOf(
                "☕", "🍵", "🧋", "🍺", "🍜", "🍲", "🍔", "🍕", "🍰", "🍎",
                "📱", "💻", "⌨️", "🎧", "🎮", "📷", "🚀", "🚗", "✈️", "🏠",
                "🔒", "🛡️", "⚡", "🌙", "☀️", "🌧️", "📌", "🎯", "✅", "❌",
            ),
            listOf(
                "🇨🇳", "🇭🇰", "🇲🇴", "🇹🇼", "🇺🇸", "🇬🇧", "🇯🇵", "🇰🇷", "🇸🇬", "🇩🇪",
                "🇫🇷", "🇮🇹", "🇪🇸", "🇨🇦", "🇦🇺", "🇳🇿", "🇷🇺", "🇧🇷", "🇮🇳", "🇲🇾",
                "🇹🇭", "🇻🇳", "🇮🇩", "🇵🇭", "🇵🇰", "🇦🇪", "🇸🇦", "🇹🇷", "🇮🇱", "🇪🇬",
                "🇿🇦", "🇳🇬", "🇰🇪", "🇳🇱", "🇧🇪", "🇨🇭", "🇸🇪", "🇳🇴", "🇩🇰", "🇫🇮",
                "🇮🇪", "🇵🇹", "🇦🇹", "🇵🇱", "🇨🇿", "🇬🇷", "🇺🇦", "🇭🇺", "🇷🇴", "🇮🇸",
                "🇲🇽", "🇦🇷", "🇨🇱", "🇨🇴", "🇵🇪", "🇻🇪", "🇰🇵", "🇲🇳", "🇰🇿", "🇺🇿",
                "🇰🇭", "🇱🇦", "🇲🇲", "🇧🇩", "🇱🇰", "🇳🇵", "🇶🇦", "🇰🇼", "🇺🇳", "🇪🇺",
                "🏁", "🚩", "🎌", "🏴", "🏳️",
            ),
            listOf(
                "(・ω・)", "(≧▽≦)", "(╯°□°）╯︵ ┻━┻", "¯\\_(ツ)_/¯", "(T_T)",
                "(¬_¬)", "(ง •̀_•́)ง", "(｡•̀ᴗ-)✧", "(つ´ω`)つ", "(*^▽^*)",
                "QAQ", "Orz", "(●'◡'●)", "(づ￣ 3￣)づ", "(=^･ω･^=)",
            ),
        )
    }

    val symbolTabs = remember { listOf("中文", "英文", "成对括号", "数理", "箭头序号") }
    val symbolItems = remember {
        listOf(
            listOf(
                "，", "。", "、", "？", "！", "：", "；", "……", "——", "·",
                "～", "￥", "％", "＃", "＠", "＆", "＊", "＋", "－", "＝",
                "／", "｜", "＼", "＿", "＾", "｀",
            ),
            listOf(
                ",", ".", "?", "!", ":", ";", "'", "\"", "-", "_",
                "/", "\\", "|", "@", "#", "$", "%", "^", "&", "*",
                "+", "=", "~", "`", "<", ">",
            ),
            listOf(
                "（）", "“”", "《》", "【】", "「」", "『』", "‘’", "()", "[]", "{}",
                "（", "）", "【", "】", "《", "》", "「", "」", "“", "”",
                "(", ")", "[", "]", "{", "}", "<", ">",
            ),
            listOf(
                "+", "-", "×", "÷", "=", "≠", "≈", "≤", "≥", "±",
                "%", "‰", "°", "℃", "√", "∞", "∑", "π", "￥", "$",
                "€", "£", "§", "†", "‡", "•",
            ),
            listOf(
                "←", "→", "↑", "↓", "↔", "↕", "⇒", "⇐", "⇔", "↗",
                "↘", "①", "②", "③", "④", "⑤", "⑥", "⑦", "⑧", "⑨",
                "⑩", "★", "☆", "✓", "✗", "◆", "●", "○",
            ),
        )
    }

    var selectedTab by remember(startOnSymbols) { mutableIntStateOf(0) }
    var keepPanelLocked by remember { mutableStateOf(false) }

    val activeTabs = if (startOnSymbols) symbolTabs else emojiTabs
    val activeItems = if (startOnSymbols) symbolItems else emojiItems
    val safeTab = selectedTab.coerceIn(0, activeTabs.lastIndex)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(adaptivePanelHeight())
            .padding(6.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            activeTabs.forEachIndexed { idx, label ->
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (safeTab == idx) palette.accentKeyBackground else palette.actionKeyBackground)
                        .clickable { selectedTab = idx }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                ) {
                    Text(
                        text = label,
                        color = if (safeTab == idx) palette.accentKeyText else palette.keyText,
                        fontSize = 12.sp,
                        fontWeight = if (safeTab == idx) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
            if (autoReturnAfterSymbol) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (keepPanelLocked) palette.accentKeyBackground else palette.actionKeyBackground)
                        .clickable { keepPanelLocked = !keepPanelLocked }
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (keepPanelLocked) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                        contentDescription = if (keepPanelLocked) "已锁定连打" else "点击锁定连打",
                        tint = if (keepPanelLocked) palette.accentKeyText else palette.keyText,
                        modifier = Modifier.size(15.dp),
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
        val isKaomoji = !startOnSymbols && activeTabs[safeTab] == "颜文字"
        val cols = if (isKaomoji) 3 else 7
        LazyVerticalGrid(
            columns = GridCells.Fixed(cols),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(activeItems[safeTab]) { item ->
                Box(
                    modifier = Modifier
                        .height(38.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(palette.keyBackground)
                        .clickable {
                            if (!startOnSymbols && !isKaomoji) {
                                onAction(KeyboardAction.EmojiSelected(item))
                            } else {
                                onAction(KeyboardAction.CommitDirect(item))
                            }
                            if (autoReturnAfterSymbol && !keepPanelLocked) {
                                onAction(KeyboardAction.OpenPanel(KeyboardPanel.KEYBOARD))
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = item,
                        color = palette.keyText,
                        fontSize = if (isKaomoji) 11.sp else 17.sp,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
fun TextEditPanel(
    selectingMode: Boolean,
    palette: KeyboardPalette,
    onAction: (KeyboardAction) -> Unit,
) {
    val radius = RoundedCornerShape(8.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(adaptivePanelHeight())
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            EditActionTile("行首", palette, radius, Modifier.weight(1f)) {
                onAction(KeyboardAction.TextEdit(EditCommand.HOME))
            }
            EditIconTile(Icons.Rounded.ArrowUpward, "上移", palette, radius, Modifier.weight(1f)) {
                onAction(KeyboardAction.TextEdit(EditCommand.UP))
            }
            EditActionTile("行尾", palette, radius, Modifier.weight(1f)) {
                onAction(KeyboardAction.TextEdit(EditCommand.END))
            }
            EditActionTile("全选", palette, radius, Modifier.weight(1f)) {
                onAction(KeyboardAction.TextEdit(EditCommand.SELECT_ALL))
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            EditIconTile(Icons.AutoMirrored.Rounded.ArrowBack, "左移", palette, radius, Modifier.weight(1f)) {
                onAction(KeyboardAction.TextEdit(EditCommand.LEFT))
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxSize()
                    .clip(radius)
                    .background(if (selectingMode) palette.accentKeyBackground else palette.actionKeyBackground)
                    .clickable { onAction(KeyboardAction.TextEdit(EditCommand.TOGGLE_SELECT)) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (selectingMode) "选择中" else "选择",
                    color = if (selectingMode) palette.accentKeyText else palette.keyText,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            EditIconTile(Icons.AutoMirrored.Rounded.ArrowForward, "右移", palette, radius, Modifier.weight(1f)) {
                onAction(KeyboardAction.TextEdit(EditCommand.RIGHT))
            }
            EditActionTile("复制", palette, radius, Modifier.weight(1f)) {
                onAction(KeyboardAction.TextEdit(EditCommand.COPY))
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            EditActionTile("剪切", palette, radius, Modifier.weight(1f)) {
                onAction(KeyboardAction.TextEdit(EditCommand.CUT))
            }
            EditIconTile(Icons.Rounded.ArrowDownward, "下移", palette, radius, Modifier.weight(1f)) {
                onAction(KeyboardAction.TextEdit(EditCommand.DOWN))
            }
            EditActionTile("粘贴", palette, radius, Modifier.weight(1f)) {
                onAction(KeyboardAction.TextEdit(EditCommand.PASTE))
            }
            EditActionTile("返回键盘", palette, radius, Modifier.weight(1f)) {
                onAction(KeyboardAction.OpenPanel(KeyboardPanel.KEYBOARD))
            }
        }
    }
}

@Composable
private fun EditActionTile(
    label: String,
    palette: KeyboardPalette,
    radius: RoundedCornerShape,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .clip(radius)
            .background(palette.keyBackground)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = label, color = palette.keyText, fontSize = 14.sp)
    }
}

@Composable
private fun EditIconTile(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    palette: KeyboardPalette,
    radius: RoundedCornerShape,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .clip(radius)
            .background(palette.keyBackground)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(imageVector = icon, contentDescription = contentDescription, tint = palette.keyText)
    }
}

@Composable
fun OfflineVoicePanel(
    voiceState: VoiceUiState,
    palette: KeyboardPalette,
    onAction: (KeyboardAction) -> Unit,
) {
    val listeningState = voiceState as? VoiceUiState.Listening
    val decodingState = voiceState as? VoiceUiState.Decoding
    val isListening = listeningState != null
    val isDecoding = decodingState != null
    val isError = voiceState is VoiceUiState.Error
    val isPushToTalk = listeningState?.isPushToTalk == true
    val targetRms = listeningState?.rmsLevel ?: 0f
    val waveformBars = listeningState?.waveformBars.orEmpty()
    var isHoldingButton by remember { mutableStateOf(false) }

    val latestIsListening by rememberUpdatedState(isListening)
    val latestIsDecoding by rememberUpdatedState(isDecoding)
    val latestOnAction by rememberUpdatedState(onAction)

    val smoothRms by animateFloatAsState(
        targetValue = targetRms,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = 420f,
        ),
        label = "voice_rms",
    )

    val infiniteTransition = rememberInfiniteTransition(label = "voiceprint_anim")
    val wavePhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (isDecoding) 950 else 1500, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "voiceprint_phase",
    )
    val haloPhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1250, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "voiceprint_halo",
    )

    val engineBadge = when (voiceState) {
        is VoiceUiState.Listening -> voiceState.engineBadge
        is VoiceUiState.Decoding -> voiceState.engineBadge
        else -> "智能双轨语音"
    }
    val livePreview = when (voiceState) {
        is VoiceUiState.Listening -> voiceState.partialText
        is VoiceUiState.Decoding -> voiceState.previewText
        else -> ""
    }
    val barCountPerSide = 10
    val primaryWaveColor = when {
        isListening -> palette.dangerAccent
        isDecoding -> palette.accentKeyBackground
        isError -> palette.dangerAccent.copy(alpha = 0.35f)
        else -> palette.accentKeyBackground.copy(alpha = 0.48f)
    }
    val secondaryWaveColor = when {
        isListening -> palette.accentKeyBackground
        isDecoding -> palette.incognitoBadgeFg
        else -> palette.keySubText.copy(alpha = 0.35f)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(adaptivePanelHeight())
            .padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        // Status pill header
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(palette.actionKeyBackground.copy(alpha = 0.85f))
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            isListening -> palette.dangerAccent
                            isDecoding -> palette.accentKeyBackground
                            isError -> palette.dangerAccent
                            else -> palette.incognitoBadgeFg.copy(alpha = 0.7f)
                        },
                    ),
            )
            Text(
                text = "$engineBadge · 音频零落盘",
                color = palette.incognitoBadgeFg,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
            )
        }

        // Real-time word-by-word live streaming preview (stays visible during cloud refinement!)
        if (livePreview.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(palette.keyBackground.copy(alpha = 0.72f))
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = livePreview,
                    color = palette.keyText,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // Centerpiece: Symmetric 60fps Dynamic Voiceprint + Dual Push-to-Talk / Tap Interactive Core
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(RoundedCornerShape(16.dp))
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        if (latestIsDecoding) {
                            waitForUpOrCancellation()
                            return@awaitEachGesture
                        }
                        val wasListening = latestIsListening
                        val downAtMs = SystemClock.uptimeMillis()
                        if (!wasListening) {
                            isHoldingButton = true
                            latestOnAction(KeyboardAction.VoiceStart(pushToTalk = true))
                        }
                        waitForUpOrCancellation()
                        isHoldingButton = false
                        val heldMs = SystemClock.uptimeMillis() - downAtMs
                        if (wasListening) {
                            // Tapping while already listening immediately stops & commits!
                            latestOnAction(KeyboardAction.VoiceStopAndRecognize)
                        } else if (heldMs >= 260L) {
                            // Push-to-Talk release: 0ms VAD delay -> instant recognition/commit!
                            latestOnAction(KeyboardAction.VoiceStopAndRecognize)
                        } else {
                            // Quick tap (<260ms): switch seamlessly into hands-free Auto-VAD mode
                            latestOnAction(KeyboardAction.VoiceEnableAutoVad)
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val centerX = size.width / 2f
                val centerY = size.height / 2f
                val coreRadius = 30.dp.toPx()

                // Expanding acoustic ripple halo while listening or decoding
                if (isListening || isDecoding) {
                    val pulse1 = haloPhase
                    val pulse2 = (haloPhase + 0.5f) % 1f
                    val energyBoost = if (isListening) smoothRms * 22.dp.toPx() else 8.dp.toPx()
                    for (p in floatArrayOf(pulse1, pulse2)) {
                        val r = coreRadius + 4.dp.toPx() + p * (22.dp.toPx() + energyBoost)
                        val alpha = ((1f - p) * (if (isListening) 0.28f + smoothRms * 0.24f else 0.24f))
                            .coerceIn(0f, 0.55f)
                        drawCircle(
                            color = primaryWaveColor.copy(alpha = alpha),
                            radius = r,
                            center = Offset(centerX, centerY),
                            style = Stroke(width = 2.dp.toPx()),
                        )
                    }
                }

                // Symmetric multi-bar dynamic voiceprint radiating left & right from the mic core
                val innerGap = coreRadius + 16.dp.toPx()
                val availablePerSide = (centerX - innerGap - 8.dp.toPx()).coerceAtLeast(36.dp.toPx())
                val stepX = availablePerSide / barCountPerSide
                val barWidth = (stepX * 0.44f).coerceIn(3.dp.toPx(), 5.5.dp.toPx())
                val maxBarHeight = (size.height * 0.78f).coerceIn(26.dp.toPx(), 68.dp.toPx())
                val minBarHeight = 6.dp.toPx()
                val twoPi = (2.0 * PI).toFloat()

                for (i in 0 until barCountPerSide) {
                    val t = i.toFloat() / (barCountPerSide - 1).coerceAtLeast(1)
                    val taper = 1f - t * 0.48f
                    val harmonic = (sin(wavePhase * twoPi - i * 0.62f) * 0.5f + 0.5f)

                    val normalizedAmp = when {
                        isListening -> {
                            val historySample = waveformBars.getOrElse(i) { smoothRms * taper }
                            val boosted = (historySample * 0.78f + smoothRms * 0.22f)
                            val organicIdle = 0.14f + 0.14f * harmonic
                            ((boosted * 0.88f + organicIdle * 0.35f) * taper).coerceIn(0.12f, 1f)
                        }
                        isDecoding -> {
                            val sweep = (sin(wavePhase * twoPi - i * 0.72f) * 0.5f + 0.5f)
                            ((0.18f + sweep * 0.66f) * taper).coerceIn(0.15f, 0.86f)
                        }
                        isError -> 0.12f
                        else -> {
                            val breath = (sin(wavePhase * twoPi - i * 0.45f) * 0.5f + 0.5f)
                            ((0.14f + breath * 0.22f) * taper).coerceIn(0.12f, 0.38f)
                        }
                    }

                    val barH = (minBarHeight + (maxBarHeight - minBarHeight) * normalizedAmp)
                    val barAlpha = (0.95f - t * 0.40f).coerceIn(0.35f, 1f)
                    val brush = Brush.verticalGradient(
                        colors = listOf(
                            primaryWaveColor.copy(alpha = barAlpha),
                            secondaryWaveColor.copy(alpha = barAlpha * 0.9f),
                            primaryWaveColor.copy(alpha = barAlpha),
                        ),
                        startY = centerY - barH / 2f,
                        endY = centerY + barH / 2f,
                    )
                    val corner = CornerRadius(barWidth / 2f, barWidth / 2f)

                    val rightX = centerX + innerGap + i * stepX
                    drawRoundRect(
                        brush = brush,
                        topLeft = Offset(rightX, centerY - barH / 2f),
                        size = Size(barWidth, barH),
                        cornerRadius = corner,
                    )

                    val leftX = centerX - innerGap - i * stepX - barWidth
                    drawRoundRect(
                        brush = brush,
                        topLeft = Offset(leftX, centerY - barH / 2f),
                        size = Size(barWidth, barH),
                        cornerRadius = corner,
                    )
                }
            }

            // Soft dynamic inner glow behind mic button (expands gently while pressing/speaking)
            val glowExtra = if (isHoldingButton) 8f else 0f
            Box(
                modifier = Modifier
                    .size((64 + glowExtra + smoothRms * 14).dp)
                    .clip(CircleShape)
                    .background(primaryWaveColor.copy(alpha = if (isListening) 0.28f else 0.14f)),
            )

            // Interactive Mic / Stop core button
            Box(
                modifier = Modifier
                    .size(if (isHoldingButton) 64.dp else 60.dp)
                    .clip(CircleShape)
                    .background(
                        if (isListening) palette.dangerAccent
                        else palette.accentKeyBackground,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (isListening && !isPushToTalk) Icons.Rounded.Stop else Icons.Rounded.Mic,
                    contentDescription = "语音输入",
                    tint = palette.accentKeyText,
                    modifier = Modifier.size(28.dp),
                )
            }
        }

        val statusText = when (voiceState) {
            is VoiceUiState.Idle -> "按住说话松手即上屏（0ms停顿）· 或轻点连续说"
            is VoiceUiState.Listening -> when {
                isHoldingButton || isPushToTalk -> "正在收音…松手立即上屏（0ms 零停顿）"
                voiceState.isModelReady -> "正在收音…停顿自动上屏，轻点立即结束"
                else -> "正在收音（首次预热端侧流式模型中，可继续说话）…"
            }
            is VoiceUiState.Decoding -> voiceState.engineBadge
            is VoiceUiState.Error -> voiceState.message
        }
        Text(
            text = statusText,
            color = if (voiceState is VoiceUiState.Error) palette.dangerAccent else palette.keySubText,
            fontSize = 11.5.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun OfflineHandwritingPanel(
    candidates: List<String>,
    cloudActive: Boolean = false,
    cloudFetching: Boolean = false,
    palette: KeyboardPalette,
    onAction: (KeyboardAction) -> Unit,
) {
    val strokes = remember { mutableStateListOf<InkStroke>() }
    var activeStrokePoints by remember { mutableStateOf<List<InkPoint>>(emptyList()) }
    var strokeSessionStartMs by remember { mutableStateOf(0L) }
    var canvasWidth by remember { mutableStateOf(400f) }
    var canvasHeight by remember { mutableStateOf(200f) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(adaptivePanelHeight())
            .padding(6.dp),
    ) {
        // Candidate strip for recognized handwritten characters / phrases
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(36.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (candidates.isEmpty()) {
                    Text(
                        text = if (cloudActive) {
                            "☁ 云手写已就绪 · 支持连笔、倒插笔、多字连写"
                        } else {
                            "纯离线手写 · 隐私围栏已锁定本地（支持生僻字与倒插笔）"
                        },
                        color = if (cloudActive) palette.accentKeyBackground.copy(alpha = 0.88f) else palette.keySubText,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    candidates.forEachIndexed { idx, ch ->
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(
                                    if (idx == 0) palette.accentKeyBackground.copy(alpha = 0.16f)
                                    else palette.keyBackground,
                                )
                                .clickable {
                                    onAction(KeyboardAction.CommitDirect(ch))
                                    strokes.clear()
                                    activeStrokePoints = emptyList()
                                    strokeSessionStartMs = 0L
                                    onAction(KeyboardAction.HandwritingClear)
                                }
                                .padding(horizontal = 12.dp, vertical = 5.dp),
                        ) {
                            Text(
                                text = ch,
                                color = if (idx == 0) palette.accentKeyBackground else palette.keyText,
                                fontSize = if (ch.length >= 3) 14.5.sp else 17.sp,
                                fontWeight = if (idx == 0) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
            if (cloudFetching) {
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "☁ 识别中",
                    color = palette.accentKeyBackground,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // Smooth calligraphy Bezier drawing canvas with subtle dashed writing guides
            Box(
                modifier = Modifier
                    .weight(4f)
                    .fillMaxSize()
                    .clip(RoundedCornerShape(10.dp))
                    .background(palette.keyBackground)
                    .border(1.dp, palette.keyBorder, RoundedCornerShape(10.dp))
                    .onSizeChanged { size ->
                        if (size.width > 0 && size.height > 0) {
                            canvasWidth = size.width.toFloat()
                            canvasHeight = size.height.toFloat()
                        }
                    }
                    .pointerInput(Unit) {
                        detectDragGestures(
                            onDragStart = { start ->
                                val now = SystemClock.uptimeMillis()
                                if (strokes.isEmpty()) {
                                    strokeSessionStartMs = now
                                }
                                val relT = (now - strokeSessionStartMs).coerceAtLeast(0L)
                                activeStrokePoints = listOf(InkPoint(start.x, start.y, relT))
                            },
                            onDrag = { change, _ ->
                                if (activeStrokePoints.size < 200) {
                                    val relT = (SystemClock.uptimeMillis() - strokeSessionStartMs).coerceAtLeast(0L)
                                    activeStrokePoints = activeStrokePoints + InkPoint(change.position.x, change.position.y, relT)
                                }
                            },
                            onDragEnd = {
                                if (activeStrokePoints.isNotEmpty() && strokes.size < 40) {
                                    val finalized = if (activeStrokePoints.size == 1) {
                                        val p0 = activeStrokePoints.first()
                                        listOf(p0, InkPoint(p0.x + 1.5f, p0.y + 1.5f, p0.t + 15L))
                                    } else {
                                        activeStrokePoints
                                    }
                                    strokes.add(InkStroke(finalized))
                                    onAction(
                                        KeyboardAction.HandwritingRecognize(
                                            strokes = strokes.toList(),
                                            canvasWidth = canvasWidth,
                                            canvasHeight = canvasHeight,
                                        ),
                                    )
                                }
                                activeStrokePoints = emptyList()
                            },
                            onDragCancel = {
                                activeStrokePoints = emptyList()
                            },
                        )
                    },
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    // Subtle writing guide lines (center horizontal & vertical)
                    val guideColor = palette.keyBorder.copy(alpha = 0.42f)
                    val dashEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 10f), 0f)
                    drawLine(
                        color = guideColor,
                        start = Offset(12f, size.height / 2f),
                        end = Offset(size.width - 12f, size.height / 2f),
                        strokeWidth = 1.2f,
                        pathEffect = dashEffect,
                    )
                    drawLine(
                        color = guideColor,
                        start = Offset(size.width / 2f, 10f),
                        end = Offset(size.width / 2f, size.height - 10f),
                        strokeWidth = 1.2f,
                        pathEffect = dashEffect,
                    )

                    val all = strokes + if (activeStrokePoints.size > 1) listOf(InkStroke(activeStrokePoints)) else emptyList()
                    all.forEach { stroke ->
                        val pts = stroke.points
                        if (pts.size > 1) {
                            val path = Path().apply {
                                moveTo(pts[0].x, pts[0].y)
                                for (i in 1 until pts.size - 1) {
                                    val midX = (pts[i].x + pts[i + 1].x) * 0.5f
                                    val midY = (pts[i].y + pts[i + 1].y) * 0.5f
                                    quadraticTo(pts[i].x, pts[i].y, midX, midY)
                                }
                                lineTo(pts.last().x, pts.last().y)
                            }
                            // Soft ink halo + crisp smooth core stroke
                            drawPath(
                                path = path,
                                color = palette.accentKeyBackground.copy(alpha = 0.16f),
                                style = Stroke(width = 11.5f, cap = StrokeCap.Round, join = StrokeJoin.Round),
                            )
                            drawPath(
                                path = path,
                                color = palette.accentKeyBackground,
                                style = Stroke(width = 6.5f, cap = StrokeCap.Round, join = StrokeJoin.Round),
                            )
                        }
                    }
                }
            }

            // Right control column: 撤笔 | 清空 | 退格 | 返回
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                EditActionTile("撤笔", palette, RoundedCornerShape(8.dp), Modifier.weight(1f)) {
                    if (strokes.isNotEmpty()) {
                        strokes.removeAt(strokes.lastIndex)
                        if (strokes.isEmpty()) {
                            strokeSessionStartMs = 0L
                            onAction(KeyboardAction.HandwritingClear)
                        } else {
                            onAction(
                                KeyboardAction.HandwritingRecognize(
                                    strokes = strokes.toList(),
                                    canvasWidth = canvasWidth,
                                    canvasHeight = canvasHeight,
                                ),
                            )
                        }
                    }
                }
                EditActionTile("清空", palette, RoundedCornerShape(8.dp), Modifier.weight(1f)) {
                    strokes.clear()
                    activeStrokePoints = emptyList()
                    strokeSessionStartMs = 0L
                    onAction(KeyboardAction.HandwritingClear)
                }
                EditActionTile("退格", palette, RoundedCornerShape(8.dp), Modifier.weight(1f)) {
                    onAction(KeyboardAction.Backspace)
                }
                EditActionTile("返回", palette, RoundedCornerShape(8.dp), Modifier.weight(1f)) {
                    strokes.clear()
                    activeStrokePoints = emptyList()
                    strokeSessionStartMs = 0L
                    onAction(KeyboardAction.HandwritingClear)
                    onAction(KeyboardAction.OpenPanel(KeyboardPanel.KEYBOARD))
                }
            }
        }
    }
}

@Composable
fun SchemaAndModePickerPanel(
    currentSchema: InputSchema,
    currentMode: KeyboardDisplayMode,
    palette: KeyboardPalette,
    onAction: (KeyboardAction) -> Unit,
) {
    // 0 = 常用主力, 1 = 双拼与形码
    var groupTab by remember(currentSchema) {
        mutableIntStateOf(
            if (currentSchema in listOf(InputSchema.PINYIN_26, InputSchema.PINYIN_T9, InputSchema.ENGLISH_CODING)) 0 else 1,
        )
    }
    val shownSchemas = if (groupTab == 0) {
        listOf(InputSchema.PINYIN_26, InputSchema.PINYIN_T9, InputSchema.ENGLISH_CODING)
    } else {
        listOf(
            InputSchema.SHUANGPIN_FLYPY,
            InputSchema.SHUANGPIN_MSPY,
            InputSchema.SHUANGPIN_ZRM,
            InputSchema.STROKE,
            InputSchema.WUBI_86,
            InputSchema.CANGJIE_5,
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(adaptivePanelHeight())
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            listOf("常用主力", "双拼 / 形码").forEachIndexed { idx, label ->
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (groupTab == idx) palette.accentKeyBackground else palette.actionKeyBackground)
                        .clickable { groupTab = idx }
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = label,
                        color = if (groupTab == idx) palette.accentKeyText else palette.keyText,
                        fontSize = 11.sp,
                        fontWeight = if (groupTab == idx) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
        }

        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.weight(1f),
        ) {
            items(shownSchemas) { schema ->
                val selected = schema == currentSchema
                Box(
                    modifier = Modifier
                        .height(42.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) palette.accentKeyBackground else palette.keyBackground)
                        .clickable {
                            onAction(KeyboardAction.SwitchSchema(schema))
                            onAction(KeyboardAction.OpenPanel(KeyboardPanel.KEYBOARD))
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = schema.shortBadge,
                        color = if (selected) palette.accentKeyText else palette.keyText,
                        fontSize = 13.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
        }

        Text(text = "键盘形态（单手 / 悬浮 / 分离）", color = palette.keySubText, fontSize = 11.sp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            KeyboardDisplayMode.entries.forEach { mode ->
                val selected = mode == currentMode
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) palette.accentKeyBackground else palette.actionKeyBackground)
                        .clickable { onAction(KeyboardAction.SwitchDisplayMode(mode)) }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = mode.displayName,
                        color = if (selected) palette.accentKeyText else palette.keyText,
                        fontSize = 12.sp,
                    )
                }
            }
        }
    }
}
