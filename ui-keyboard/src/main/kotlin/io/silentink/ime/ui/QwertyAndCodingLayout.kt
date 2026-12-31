package io.silentink.ime.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.automirrored.rounded.KeyboardReturn
import androidx.compose.material.icons.rounded.KeyboardCapslock
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.SpaceBar
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.silentink.ime.glide.TouchPoint
import io.silentink.ime.rime.InputSchema
import io.silentink.ime.rime.LayoutFamily

private data class KeySpec(
    val primary: Char,
    val flickSymbol: String,
)

private val ROW_1 = listOf(
    KeySpec('q', "1"), KeySpec('w', "2"), KeySpec('e', "3"), KeySpec('r', "4"), KeySpec('t', "5"),
    KeySpec('y', "6"), KeySpec('u', "7"), KeySpec('i', "8"), KeySpec('o', "9"), KeySpec('p', "0"),
)

private val ROW_2 = listOf(
    KeySpec('a', "@"), KeySpec('s', "#"), KeySpec('d', "$"), KeySpec('f', "%"), KeySpec('g', "&"),
    KeySpec('h', "-"), KeySpec('j', "+"), KeySpec('k', "("), KeySpec('l', ")"),
)

private val ROW_3 = listOf(
    KeySpec('z', "*"), KeySpec('x', "\""), KeySpec('c', "'"), KeySpec('v', ":"),
    KeySpec('b', ";"), KeySpec('n', "!"), KeySpec('m', "?"),
)

private val CODING_EXTRA_ROW = listOf(
    "Tab", "{", "}", "[", "]", "(", ")", "<", ">", "=", "|", "/", "\\", "`",
)

@Composable
fun QwertyAndCodingLayout(
    schema: InputSchema,
    shiftState: ShiftState,
    uiConfig: KeyboardUiConfig,
    palette: KeyboardPalette,
    onAction: (KeyboardAction) -> Unit,
) {
    val isCoding = schema.layoutType == LayoutFamily.CODING_EN
    val isSplit = uiConfig.displayMode == KeyboardDisplayMode.SPLIT
    val isUpper = shiftState != ShiftState.LOWER
    val gapH = uiConfig.keyHorizontalGapDp.dp
    val gapV = uiConfig.keyVerticalGapDp.dp
    val radius = RoundedCornerShape(uiConfig.keyCornerRadiusDp.dp)

    val glidePoints = remember { mutableStateListOf<Offset>() }
    var letterGridSize by remember { mutableStateOf(IntSize.Zero) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(gapV),
    ) {
        // Optional number row or Coding symbol row
        if (isCoding) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(34.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                CODING_EXTRA_ROW.forEach { sym ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize()
                            .clip(radius)
                            .background(palette.actionKeyBackground)
                            .clickable {
                                val text = if (sym == "Tab") "\t" else sym
                                onAction(KeyboardAction.CommitDirect(text))
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = sym,
                            color = palette.keyText,
                            fontSize = if (sym == "Tab") 10.sp else 13.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        } else if (uiConfig.showNumberRow) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(34.dp),
                horizontalArrangement = Arrangement.spacedBy(gapH),
            ) {
                "1234567890".forEach { digit ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize()
                            .clip(radius)
                            .background(palette.actionKeyBackground)
                            .clickable { onAction(KeyboardAction.CommitDirect(digit.toString())) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(text = digit.toString(), color = palette.keyText, fontSize = 14.sp)
                    }
                }
            }
        }

        // 3 letter rows wrapped in optional Glide/Swipe trail canvas
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .onSizeChanged { letterGridSize = it }
                .then(
                    if (uiConfig.glideTypingEnabled && !isCoding) {
                        Modifier.pointerInput(schema) {
                            detectDragGestures(
                                onDragStart = { start ->
                                    glidePoints.clear()
                                    glidePoints.add(start)
                                },
                                onDrag = { change, _ ->
                                    glidePoints.add(change.position)
                                },
                                onDragEnd = {
                                    if (glidePoints.size >= 5 && letterGridSize.width > 0 && letterGridSize.height > 0) {
                                        val norm = glidePoints.map { pt ->
                                            TouchPoint(
                                                x = (pt.x / letterGridSize.width).coerceIn(0f, 1f),
                                                y = (pt.y / letterGridSize.height).coerceIn(0f, 1f),
                                            )
                                        }
                                        onAction(KeyboardAction.GlidePath(norm))
                                    }
                                    glidePoints.clear()
                                },
                                onDragCancel = { glidePoints.clear() },
                            )
                        }
                    } else {
                        Modifier
                    },
                ),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(gapV)) {
                // Row 1 (QWERTYUIOP)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp),
                    horizontalArrangement = Arrangement.spacedBy(gapH),
                ) {
                    ROW_1.forEachIndexed { idx, spec ->
                        if (isSplit && idx == 5) Spacer(modifier = Modifier.width(28.dp))
                        LetterKeyCell(
                            spec = spec,
                            isUpper = isUpper,
                            uiConfig = uiConfig,
                            palette = palette,
                            radius = radius,
                            modifier = Modifier.weight(1f),
                            onAction = onAction,
                        )
                    }
                }

                // Row 2 (ASDFGHJKL)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp)
                        .padding(horizontal = if (isSplit) 0.dp else 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(gapH),
                ) {
                    ROW_2.forEachIndexed { idx, spec ->
                        if (isSplit && idx == 5) Spacer(modifier = Modifier.width(28.dp))
                        LetterKeyCell(
                            spec = spec,
                            isUpper = isUpper,
                            uiConfig = uiConfig,
                            palette = palette,
                            radius = radius,
                            modifier = Modifier.weight(1f),
                            onAction = onAction,
                        )
                    }
                }

                // Row 3 (Shift + ZXCVBNM + Backspace with left-swipe whole-word delete)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp),
                    horizontalArrangement = Arrangement.spacedBy(gapH),
                ) {
                    // Shift key
                    Box(
                        modifier = Modifier
                            .weight(1.45f)
                            .fillMaxSize()
                            .clip(radius)
                            .background(
                                if (shiftState == ShiftState.CAPS_LOCK) palette.accentKeyBackground
                                else palette.actionKeyBackground,
                            )
                            .clickable { onAction(KeyboardAction.ToggleShift) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardCapslock,
                            contentDescription = "大小写切换",
                            tint = if (shiftState == ShiftState.CAPS_LOCK) palette.accentKeyText
                            else if (shiftState == ShiftState.UPPER_ONCE) palette.accentKeyBackground
                            else palette.keyText,
                            modifier = Modifier.size(20.dp),
                        )
                    }

                    ROW_3.forEachIndexed { idx, spec ->
                        if (isSplit && idx == 4) Spacer(modifier = Modifier.width(24.dp))
                        LetterKeyCell(
                            spec = spec,
                            isUpper = isUpper,
                            uiConfig = uiConfig,
                            palette = palette,
                            radius = radius,
                            modifier = Modifier.weight(1f),
                            onAction = onAction,
                        )
                    }

                    // Backspace key (tap = delete char, swipe left = delete whole word)
                    var bsDragAccum by remember { mutableFloatStateOf(0f) }
                    Box(
                        modifier = Modifier
                            .weight(1.45f)
                            .fillMaxSize()
                            .clip(radius)
                            .background(palette.actionKeyBackground)
                            .pointerInput(Unit) {
                                detectHorizontalDragGestures(
                                    onDragStart = { bsDragAccum = 0f },
                                    onHorizontalDrag = { _, dragAmount -> bsDragAccum += dragAmount },
                                    onDragEnd = {
                                        if (bsDragAccum < -42f) {
                                            onAction(KeyboardAction.DeleteWholeWord)
                                        }
                                        bsDragAccum = 0f
                                    },
                                )
                            }
                            .clickable { onAction(KeyboardAction.Backspace) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Backspace,
                            contentDescription = "退格",
                            tint = palette.keyText,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }

            // Glide trail overlay
            if (glidePoints.size > 1) {
                Canvas(modifier = Modifier.matchParentSize()) {
                    val path = Path().apply {
                        moveTo(glidePoints.first().x, glidePoints.first().y)
                        for (i in 1 until glidePoints.size) {
                            lineTo(glidePoints[i].x, glidePoints[i].y)
                        }
                    }
                    drawPath(
                        path = path,
                        color = palette.glideTrail.copy(alpha = 0.72f),
                        style = Stroke(width = 7f, cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                }
            }
        }

        // Row 4 (123 / Lang / Comma / Space with cursor slide / Period / Enter)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp),
            horizontalArrangement = Arrangement.spacedBy(gapH),
        ) {
            ActionTextKey(
                label = "?123",
                palette = palette,
                radius = radius,
                modifier = Modifier.weight(1.3f),
            ) { onAction(KeyboardAction.OpenPanel(KeyboardPanel.SYMBOLS)) }

            ActionTextKey(
                label = if (isCoding) "," else "，",
                palette = palette,
                radius = radius,
                modifier = Modifier.weight(0.9f),
            ) { onAction(KeyboardAction.CommitDirect(if (isCoding) "," else "，")) }

            // Language toggle key (CN <-> EN/Code)
            Box(
                modifier = Modifier
                    .weight(1.0f)
                    .fillMaxSize()
                    .clip(radius)
                    .background(palette.actionKeyBackground)
                    .clickable {
                        val next = if (schema == InputSchema.ENGLISH_CODING) {
                            InputSchema.PINYIN_26
                        } else {
                            InputSchema.ENGLISH_CODING
                        }
                        onAction(KeyboardAction.SwitchSchema(next))
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Language,
                    contentDescription = "中英切换",
                    tint = palette.keyText,
                    modifier = Modifier.size(19.dp),
                )
            }

            // Spacebar with horizontal cursor sliding
            var cursorAccum by remember { mutableFloatStateOf(0f) }
            Box(
                modifier = Modifier
                    .weight(3.8f)
                    .fillMaxSize()
                    .clip(radius)
                    .background(palette.keyBackground)
                    .then(
                        if (uiConfig.showKeyBorders) Modifier.border(0.6.dp, palette.keyBorder, radius)
                        else Modifier,
                    )
                    .pointerInput(Unit) {
                        detectHorizontalDragGestures(
                            onDragStart = { cursorAccum = 0f },
                            onHorizontalDrag = { _, dragAmount ->
                                cursorAccum += dragAmount
                                val stepPx = 22f
                                if (cursorAccum >= stepPx) {
                                    onAction(KeyboardAction.MoveCursor(1))
                                    cursorAccum -= stepPx
                                } else if (cursorAccum <= -stepPx) {
                                    onAction(KeyboardAction.MoveCursor(-1))
                                    cursorAccum += stepPx
                                }
                            },
                            onDragEnd = { cursorAccum = 0f },
                        )
                    }
                    .clickable { onAction(KeyboardAction.Space) },
                contentAlignment = Alignment.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.SpaceBar,
                        contentDescription = null,
                        tint = palette.keySubText,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "静墨 · ${schema.shortBadge}",
                        color = palette.keySubText,
                        fontSize = 11.sp,
                    )
                }
            }

            ActionTextKey(
                label = if (isCoding) "." else "。",
                palette = palette,
                radius = radius,
                modifier = Modifier.weight(0.9f),
            ) { onAction(KeyboardAction.CommitDirect(if (isCoding) "." else "。")) }

            // Enter key
            Box(
                modifier = Modifier
                    .weight(1.6f)
                    .fillMaxSize()
                    .clip(radius)
                    .background(palette.accentKeyBackground)
                    .clickable { onAction(KeyboardAction.Enter) },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardReturn,
                    contentDescription = "回车",
                    tint = palette.accentKeyText,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun LetterKeyCell(
    spec: KeySpec,
    isUpper: Boolean,
    uiConfig: KeyboardUiConfig,
    palette: KeyboardPalette,
    radius: RoundedCornerShape,
    modifier: Modifier = Modifier,
    onAction: (KeyboardAction) -> Unit,
) {
    val displayChar = if (isUpper) spec.primary.uppercaseChar() else spec.primary
    var verticalDrag by remember { mutableFloatStateOf(0f) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .clip(radius)
            .background(palette.keyBackground)
            .then(
                if (uiConfig.showKeyBorders) Modifier.border(0.6.dp, palette.keyBorder, radius)
                else Modifier,
            )
            .then(
                if (uiConfig.flickUpSymbolsEnabled) {
                    Modifier.pointerInput(spec) {
                        detectVerticalDragGestures(
                            onDragStart = { verticalDrag = 0f },
                            onVerticalDrag = { _, dragAmount -> verticalDrag += dragAmount },
                            onDragEnd = {
                                if (verticalDrag < -34f) {
                                    onAction(KeyboardAction.CommitDirect(spec.flickSymbol))
                                }
                                verticalDrag = 0f
                            },
                        )
                    }
                } else {
                    Modifier
                },
            )
            .clickable { onAction(KeyboardAction.KeyChar(displayChar)) },
    ) {
        if (uiConfig.flickUpSymbolsEnabled) {
            Text(
                text = spec.flickSymbol,
                color = palette.keySubText,
                fontSize = 9.sp,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 2.dp, end = 3.dp),
            )
        }
        Text(
            text = displayChar.toString(),
            color = palette.keyText,
            fontSize = 18.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.align(Alignment.Center),
        )
    }
}

@Composable
private fun ActionTextKey(
    label: String,
    palette: KeyboardPalette,
    radius: RoundedCornerShape,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .clip(radius)
            .background(palette.actionKeyBackground)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = palette.keyText,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}
