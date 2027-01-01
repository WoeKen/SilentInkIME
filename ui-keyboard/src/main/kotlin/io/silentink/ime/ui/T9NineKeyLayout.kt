package io.silentink.ime.ui

import android.content.res.Configuration
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.automirrored.rounded.KeyboardReturn
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.silentink.ime.privacy.EditorAction
import io.silentink.ime.rime.EngineSnapshot
import io.silentink.ime.rime.InputSchema
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private data class T9Cell(val digit: Char, val primary: String, val sub: String)

private val T9_PINYIN_ROWS = listOf(
    listOf(T9Cell('1', "，。？", "1"), T9Cell('2', "ABC", "2"), T9Cell('3', "DEF", "3")),
    listOf(T9Cell('4', "GHI", "4"), T9Cell('5', "JKL", "5"), T9Cell('6', "MNO", "6")),
    listOf(T9Cell('7', "PQRS", "7"), T9Cell('8', "TUV", "8"), T9Cell('9', "WXYZ", "9")),
)

private val STROKE_ROWS = listOf(
    listOf(T9Cell('h', "横 一", "h"), T9Cell('s', "竖 丨", "s"), T9Cell('p', "撇 丿", "p")),
    listOf(T9Cell('n', "捺 丶", "n"), T9Cell('z', "折 乙", "z"), T9Cell('*', "通配", "*")),
    listOf(T9Cell('1', "，", "符"), T9Cell('2', "。", "符"), T9Cell('3', "？", "符")),
)

private val DEFAULT_T9_PUNCT = listOf("，", "。", "？", "！", "、", "“”", "（）", "《》", "：", "；")

@Composable
fun T9NineKeyLayout(
    snapshot: EngineSnapshot,
    editorAction: EditorAction = EditorAction.ENTER,
    uiConfig: KeyboardUiConfig,
    palette: KeyboardPalette,
    onAction: (KeyboardAction) -> Unit,
) {
    val density = LocalDensity.current
    val cursorSlideStepPx = with(density) { 12.dp.toPx() }
    val deleteSwipePx = with(density) { 36.dp.toPx() }
    val scope = rememberCoroutineScope()

    val isStroke = snapshot.schema == InputSchema.STROKE
    val rows = if (isStroke) STROKE_ROWS else T9_PINYIN_ROWS
    val radius = RoundedCornerShape(uiConfig.keyCornerRadiusDp.dp)
    val gapH = uiConfig.keyHorizontalGapDp.dp
    val gapV = uiConfig.keyVerticalGapDp.dp

    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(if (isLandscape) 164.dp else 216.dp)
            .padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(gapH),
    ) {
        // Left sidebar: T9 syllable selector when composing, quick punctuation (including paired symbols) otherwise
        LazyColumn(
            modifier = Modifier
                .weight(0.95f)
                .fillMaxHeight()
                .clip(radius)
                .background(palette.actionKeyBackground)
                .padding(vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (snapshot.t9Syllables.isNotEmpty()) {
                items(snapshot.t9Syllables) { syl ->
                    val selected = syl == snapshot.selectedT9Syllable
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (selected) palette.accentKeyBackground else palette.keyBackground)
                            .clickable { onAction(KeyboardAction.SelectT9Syllable(syl)) }
                            .padding(vertical = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = syl,
                            color = if (selected) palette.accentKeyText else palette.keyText,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            } else {
                items(DEFAULT_T9_PUNCT) { sym ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onAction(KeyboardAction.CommitDirect(sym)) }
                            .padding(vertical = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(text = sym, color = palette.keyText, fontSize = 15.sp)
                    }
                }
            }
        }

        // Center 3x3 tactile T9 grid + bottom bar
        Column(
            modifier = Modifier
                .weight(3.15f)
                .fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(gapV),
        ) {
            rows.forEach { row ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(gapH),
                ) {
                    row.forEach { cell ->
                        val isComposingT9Sep = !isStroke && cell.digit == '1' && snapshot.preedit.isNotEmpty()
                        val displayCell = if (isComposingT9Sep) T9Cell('1', "分词", "'") else cell
                        T9TactileKey(
                            cell = displayCell,
                            uiConfig = uiConfig,
                            palette = palette,
                            radius = radius,
                            accentPrimary = isComposingT9Sep,
                            modifier = Modifier.weight(1f),
                            onTap = {
                                if (isComposingT9Sep) {
                                    onAction(KeyboardAction.InsertSyllableSeparator)
                                } else if (!isStroke && cell.digit == '1') {
                                    onAction(KeyboardAction.CommitDirect("，"))
                                } else if (isStroke && cell.digit in listOf('1', '2', '3')) {
                                    onAction(KeyboardAction.CommitDirect(cell.primary))
                                } else {
                                    onAction(KeyboardAction.KeyChar(cell.digit))
                                }
                            },
                        )
                    }
                }
            }

            // Bottom row: 123 | Spacebar (with cursor slide) | 26键
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(42.dp),
                horizontalArrangement = Arrangement.spacedBy(gapH),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize()
                        .clip(radius)
                        .background(palette.actionKeyBackground)
                        .clickable { onAction(KeyboardAction.OpenPanel(KeyboardPanel.NUMBER_PAD)) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(text = "123", color = palette.keyText, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                }

                var cursorAccum by remember { mutableFloatStateOf(0f) }
                var isSlidingCursor by remember { mutableStateOf(false) }
                Box(
                    modifier = Modifier
                        .weight(1.6f)
                        .fillMaxSize()
                        .clip(radius)
                        .background(if (uiConfig.keyElevationShadowEnabled && !isSlidingCursor) palette.keyBottomShadow else palette.keyBackground)
                        .padding(bottom = if (uiConfig.keyElevationShadowEnabled && !isSlidingCursor) 1.6.dp else 0.dp)
                        .clip(radius)
                        .background(if (isSlidingCursor) palette.accentKeyBackground.copy(alpha = 0.22f) else palette.keyBackground)
                        .pointerInput(cursorSlideStepPx) {
                            detectHorizontalDragGestures(
                                onDragStart = {
                                    cursorAccum = 0f
                                    isSlidingCursor = true
                                },
                                onHorizontalDrag = { _, dragAmount ->
                                    cursorAccum += dragAmount
                                    if (cursorAccum >= cursorSlideStepPx) {
                                        onAction(KeyboardAction.MoveCursor(1))
                                        cursorAccum -= cursorSlideStepPx
                                    } else if (cursorAccum <= -cursorSlideStepPx) {
                                        onAction(KeyboardAction.MoveCursor(-1))
                                        cursorAccum += cursorSlideStepPx
                                    }
                                },
                                onDragEnd = {
                                    cursorAccum = 0f
                                    isSlidingCursor = false
                                },
                                onDragCancel = {
                                    cursorAccum = 0f
                                    isSlidingCursor = false
                                },
                            )
                        }
                        .clickable { onAction(KeyboardAction.Space) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (isSlidingCursor) "← 光标 →" else "空格",
                        color = if (isSlidingCursor) palette.accentKeyBackground else palette.keySubText,
                        fontSize = 13.sp,
                        fontWeight = if (isSlidingCursor) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize()
                        .clip(radius)
                        .background(palette.actionKeyBackground)
                        .clickable { onAction(KeyboardAction.SwitchSchema(InputSchema.PINYIN_26)) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(text = "26键", color = palette.keyText, fontSize = 13.sp)
                }
            }
        }

        // Right action column: Backspace (long-press repeat + left-swipe whole-word delete) | 英 | Dynamic Enter
        Column(
            modifier = Modifier
                .weight(0.95f)
                .fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(gapV),
        ) {
            var bsPressed by remember { mutableStateOf(false) }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(radius)
                    .background(if (bsPressed) palette.keyPressedBackground else palette.actionKeyBackground)
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            bsPressed = true
                            val startX = down.position.x
                            var didSwipeDelete = false
                            var didRepeat = false
                            val repeatJob = scope.launch {
                                delay(360L)
                                didRepeat = true
                                while (true) {
                                    onAction(KeyboardAction.Backspace)
                                    delay(55L)
                                }
                            }
                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!change.pressed) break
                                    if (!didSwipeDelete && startX - change.position.x > deleteSwipePx) {
                                        didSwipeDelete = true
                                        repeatJob.cancel()
                                        onAction(KeyboardAction.DeleteWholeWord)
                                    }
                                }
                            } finally {
                                repeatJob.cancel()
                                bsPressed = false
                            }
                            if (!didSwipeDelete && !didRepeat) {
                                onAction(KeyboardAction.Backspace)
                            }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.Backspace,
                    contentDescription = "退格",
                    tint = palette.keyText,
                    modifier = Modifier.size(20.dp),
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(radius)
                    .background(palette.actionKeyBackground)
                    .clickable { onAction(KeyboardAction.ToggleChineseEnglish) },
                contentAlignment = Alignment.Center,
            ) {
                Text(text = "中/英", color = palette.keyText, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1.4f)
                    .clip(radius)
                    .background(palette.accentKeyBackground)
                    .clickable { onAction(KeyboardAction.Enter) },
                contentAlignment = Alignment.Center,
            ) {
                if (editorAction == EditorAction.ENTER) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardReturn,
                        contentDescription = "回车",
                        tint = palette.accentKeyText,
                        modifier = Modifier.size(21.dp),
                    )
                } else {
                    Text(
                        text = editorAction.label,
                        color = palette.accentKeyText,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun T9TactileKey(
    cell: T9Cell,
    uiConfig: KeyboardUiConfig,
    palette: KeyboardPalette,
    radius: RoundedCornerShape,
    accentPrimary: Boolean = false,
    modifier: Modifier = Modifier,
    onTap: () -> Unit,
) {
    var pressed by remember { mutableStateOf(false) }
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.95f else 1f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 1200f),
        label = "t9KeyPressScale",
    )
    val elev = uiConfig.keyElevationShadowEnabled && !pressed
    Box(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .clip(radius)
            .background(if (elev) palette.keyBottomShadow else palette.keyBackground)
            .padding(bottom = if (elev) 1.6.dp else 0.dp)
            .clip(radius)
            .background(if (pressed) palette.keyPressedBackground else palette.keyBackground)
            .then(
                if (uiConfig.showKeyBorders) Modifier.border(0.6.dp, palette.keyBorder, radius)
                else if (elev) Modifier.border(0.5.dp, palette.keyTopHighlight, radius)
                else Modifier,
            )
            .pointerInput(cell.digit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    pressed = true
                    var upInside = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                upInside = true
                                break
                            }
                        }
                    } finally {
                        pressed = false
                    }
                    if (upInside) onTap()
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = cell.primary,
                color = if (accentPrimary) palette.accentKeyBackground else palette.keyText,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = cell.sub,
                color = palette.keySubText,
                fontSize = 10.sp,
            )
        }
    }
}
