package io.silentink.ime.ui

import android.content.res.Configuration
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.automirrored.rounded.KeyboardReturn
import androidx.compose.material.icons.rounded.KeyboardCapslock
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import io.silentink.ime.glide.TouchPoint
import io.silentink.ime.privacy.EditorAction
import io.silentink.ime.rime.InputSchema
import io.silentink.ime.rime.LayoutFamily
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

private data class KeySpec(
    val primary: Char,
    val flickSymbol: String,
    val longPressAlts: List<String>,
)

/**
 * In-window key preview state (zero WindowManager.addView / zero Popup BadTokenException risk!).
 */
private data class ActiveKeyOverlay(
    val label: String,
    val alts: List<String>,
    val showAlts: Boolean,
    val selectedAltIdx: Int,
    val anchorCenterX: Float,
    val anchorTopY: Float,
)

private val ROW_1 = listOf(
    KeySpec('q', "1", listOf("1", "~", "`")),
    KeySpec('w', "2", listOf("2", "\\", "|")),
    KeySpec('e', "3", listOf("3", "€", "£")),
    KeySpec('r', "4", listOf("4", "®", "™")),
    KeySpec('t', "5", listOf("5", "°", "‰")),
    KeySpec('y', "6", listOf("6", "^", "¥")),
    KeySpec('u', "7", listOf("7", "_", "ü")),
    KeySpec('i', "8", listOf("8", "[", "]")),
    KeySpec('o', "9", listOf("9", "{", "}")),
    KeySpec('p', "0", listOf("0", "<", ">")),
)

private val ROW_2 = listOf(
    KeySpec('a', "@", listOf("@", "à", "á")),
    KeySpec('s', "#", listOf("#", "§", "$")),
    KeySpec('d', "$", listOf("$", "￥", "€")),
    KeySpec('f', "%", listOf("%", "/", "\\")),
    KeySpec('g', "&", listOf("&", "|", "^")),
    KeySpec('h', "-", listOf("-", "—", "_")),
    KeySpec('j', "+", listOf("+", "=", "±")),
    KeySpec('k', "(", listOf("(", "（", "【")),
    KeySpec('l', ")", listOf(")", "）", "】")),
)

private val ROW_3 = listOf(
    KeySpec('z', "*", listOf("*", "×", "•")),
    KeySpec('x', "\"", listOf("\"", "“", "”")),
    KeySpec('c', "'", listOf("'", "‘", "’")),
    KeySpec('v', ":", listOf(":", "：", ";")),
    KeySpec('b', ";", listOf(";", "；", "、")),
    KeySpec('n', "!", listOf("!", "！", "¡")),
    KeySpec('m', "?", listOf("?", "？", "¿")),
)

private data class SpatialNeighbors(val left: Char?, val right: Char?, val up: Char?, val down: Char?)

/** Physical QWERTY key border adjacency map for spatial probability error correction. */
private val QWERTY_SPATIAL_MAP: Map<Char, SpatialNeighbors> = mapOf(
    'q' to SpatialNeighbors(null, 'w', null, 'a'),
    'w' to SpatialNeighbors('q', 'e', null, 's'),
    'e' to SpatialNeighbors('w', 'r', null, 'd'),
    'r' to SpatialNeighbors('e', 't', null, 'f'),
    't' to SpatialNeighbors('r', 'y', null, 'g'),
    'y' to SpatialNeighbors('t', 'u', null, 'h'),
    'u' to SpatialNeighbors('y', 'i', null, 'j'),
    'i' to SpatialNeighbors('u', 'o', null, 'k'),
    'o' to SpatialNeighbors('i', 'p', null, 'l'),
    'p' to SpatialNeighbors('o', null, null, 'l'),
    'a' to SpatialNeighbors(null, 's', 'q', 'z'),
    's' to SpatialNeighbors('a', 'd', 'w', 'x'),
    'd' to SpatialNeighbors('s', 'f', 'e', 'c'),
    'f' to SpatialNeighbors('d', 'g', 'r', 'v'),
    'g' to SpatialNeighbors('f', 'h', 't', 'b'),
    'h' to SpatialNeighbors('g', 'j', 'y', 'n'),
    'j' to SpatialNeighbors('h', 'k', 'u', 'm'),
    'k' to SpatialNeighbors('j', 'l', 'i', 'm'),
    'l' to SpatialNeighbors('k', null, 'o', null),
    'z' to SpatialNeighbors(null, 'x', 'a', null),
    'x' to SpatialNeighbors('z', 'c', 's', null),
    'c' to SpatialNeighbors('x', 'v', 'd', null),
    'v' to SpatialNeighbors('c', 'b', 'f', null),
    'b' to SpatialNeighbors('v', 'n', 'g', null),
    'n' to SpatialNeighbors('b', 'm', 'h', null),
    'm' to SpatialNeighbors('n', null, 'j', null),
)

private fun resolveSpatialBorderNeighbor(
    primary: Char,
    localX: Float,
    localY: Float,
    width: Float,
    height: Float,
): Char? {
    val nb = QWERTY_SPATIAL_MAP[primary] ?: return null
    val normX = (localX / width).coerceIn(0f, 1f)
    val normY = (localY / height).coerceIn(0f, 1f)
    return when {
        normX <= 0.24f && nb.left != null -> nb.left
        normX >= 0.76f && nb.right != null -> nb.right
        normY <= 0.20f && nb.up != null -> nb.up
        normY >= 0.80f && nb.down != null -> nb.down
        else -> null
    }
}

private val CODING_EXTRA_ROW = listOf(
    "Tab", "{", "}", "[", "]", "(", ")", "<", ">", "=", "|", "/", "\\", "`",
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun QwertyAndCodingLayout(
    schema: InputSchema,
    shiftState: ShiftState,
    editorAction: EditorAction,
    isUriField: Boolean,
    isEmailField: Boolean,
    isComposing: Boolean = false,
    uiConfig: KeyboardUiConfig,
    palette: KeyboardPalette,
    onAction: (KeyboardAction) -> Unit,
) {
    val density = LocalDensity.current
    val glideThresholdPx = with(density) { 54.dp.toPx() }
    val glideMinTravelPx = with(density) { 60.dp.toPx() }
    val glideSampleStepPx = with(density) { 6.dp.toPx() }
    val cursorSlideStepPx = with(density) { 12.dp.toPx() }
    val bubbleWidthPx = with(density) { 46.dp.toPx() }
    val bubbleHeightPx = with(density) { 50.dp.toPx() }
    val altsWidthPx = with(density) { 124.dp.toPx() }
    val liftOffsetPx = with(density) { 8.dp.toPx() }

    val isCoding = schema.layoutType == LayoutFamily.CODING_EN
    val isSplit = uiConfig.displayMode == KeyboardDisplayMode.SPLIT
    val isUpper = shiftState != ShiftState.LOWER
    val gapH = uiConfig.keyHorizontalGapDp.dp
    val gapV = uiConfig.keyVerticalGapDp.dp
    val radius = RoundedCornerShape(uiConfig.keyCornerRadiusDp.dp)

    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val keyRowHeight = if (isLandscape) {
        (((uiConfig.keyboardHeightDp - 64) / 4) * 0.78f).toInt().coerceIn(34, 44).dp
    } else {
        ((uiConfig.keyboardHeightDp - 64) / 4).coerceIn(38, 62).dp
    }
    val bottomRowHeight = if (isLandscape) {
        (keyRowHeight.value * 0.92f).coerceIn(34f, 42f).dp
    } else {
        (keyRowHeight.value * 0.94f).coerceIn(38f, 56f).dp
    }

    val glidePoints = remember { mutableStateListOf<Offset>() }
    var isGlidingActive by remember { mutableStateOf(false) }
    var letterGridSize by remember { mutableStateOf(IntSize.Zero) }
    var rootCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var activeOverlay by remember { mutableStateOf<ActiveKeyOverlay?>(null) }

    LaunchedEffect(isLandscape) {
        activeOverlay = null
        glidePoints.clear()
        isGlidingActive = false
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .onGloballyPositioned { rootCoords = it },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(gapV),
        ) {
            if (isCoding && uiConfig.showCodingExtraRow) {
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

            // DPI-aware non-conflicting touch router for 26-key glide vs tap/flick/long-press
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .onSizeChanged { letterGridSize = it }
                    .then(
                        if (uiConfig.glideTypingEnabled && !isCoding) {
                            Modifier.pointerInput(schema, glideThresholdPx) {
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                    val start = down.position
                                    glidePoints.clear()
                                    glidePoints.add(start)
                                    isGlidingActive = false
                                    var multiTouchDetected = false

                                    while (true) {
                                        val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                                        if (event.changes.count { it.pressed } > 1) {
                                            multiTouchDetected = true
                                            isGlidingActive = false
                                            glidePoints.clear()
                                        }
                                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                        if (!change.pressed) break
                                        if (multiTouchDetected) continue
                                        val pos = change.position
                                        val dx = abs(pos.x - start.x)
                                        val dy = abs(pos.y - start.y)
                                        val dist = hypot(dx, dy)

                                        if (!isGlidingActive && dx > glideThresholdPx && dist > glideMinTravelPx && dx > dy * 1.45f) {
                                            isGlidingActive = true
                                            activeOverlay = null
                                        }
                                        if (isGlidingActive) {
                                            val last = glidePoints.lastOrNull()
                                            if (glidePoints.size < 120 && (last == null || hypot(pos.x - last.x, pos.y - last.y) > glideSampleStepPx)) {
                                                glidePoints.add(pos)
                                            }
                                            change.consume()
                                        }
                                    }

                                    if (isGlidingActive && glidePoints.size >= 4 && letterGridSize.width > 0 && letterGridSize.height > 0) {
                                        val norm = glidePoints.map { pt ->
                                            TouchPoint(
                                                x = (pt.x / letterGridSize.width).coerceIn(0f, 1f),
                                                y = (pt.y / letterGridSize.height).coerceIn(0f, 1f),
                                            )
                                        }
                                        onAction(KeyboardAction.GlidePath(norm))
                                    }
                                    glidePoints.clear()
                                    isGlidingActive = false
                                }
                            }
                        } else {
                            Modifier
                        },
                    ),
            ) {
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(keyRowHeight + gapV),
                    ) {
                        ROW_1.forEachIndexed { idx, spec ->
                            if (isSplit && idx == 5) Spacer(modifier = Modifier.width(28.dp))
                            LetterKeyCell(
                                spec = spec,
                                isUpper = isUpper,
                                isGliding = isGlidingActive,
                                rootCoordsProvider = { rootCoords },
                                uiConfig = uiConfig,
                                palette = palette,
                                radius = radius,
                                gapH = gapH,
                                gapV = gapV,
                                modifier = Modifier.weight(1f),
                                onOverlayChange = { activeOverlay = it },
                                onAction = onAction,
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(keyRowHeight + gapV)
                            .padding(horizontal = if (isSplit) 0.dp else 14.dp),
                    ) {
                        ROW_2.forEachIndexed { idx, spec ->
                            if (isSplit && idx == 5) Spacer(modifier = Modifier.width(28.dp))
                            LetterKeyCell(
                                spec = spec,
                                isUpper = isUpper,
                                isGliding = isGlidingActive,
                                rootCoordsProvider = { rootCoords },
                                uiConfig = uiConfig,
                                palette = palette,
                                radius = radius,
                                gapH = gapH,
                                gapV = gapV,
                                modifier = Modifier.weight(1f),
                                onOverlayChange = { activeOverlay = it },
                                onAction = onAction,
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(keyRowHeight + gapV),
                    ) {
                        val showSeparatorKey = isComposing && (
                            schema == InputSchema.PINYIN_26 ||
                                schema == InputSchema.SHUANGPIN_FLYPY ||
                                schema == InputSchema.SHUANGPIN_MSPY ||
                                schema == InputSchema.SHUANGPIN_ZRM
                            )
                        Box(
                            modifier = Modifier
                                .weight(1.45f)
                                .fillMaxSize()
                                .padding(horizontal = gapH / 2, vertical = gapV / 2)
                                .clip(radius)
                                .background(
                                    if (!showSeparatorKey && shiftState == ShiftState.CAPS_LOCK) palette.accentKeyBackground
                                    else palette.actionKeyBackground,
                                )
                                .clickable {
                                    if (showSeparatorKey) {
                                        onAction(KeyboardAction.InsertSyllableSeparator)
                                    } else {
                                        onAction(KeyboardAction.ToggleShift)
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (showSeparatorKey) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(
                                        text = "分词",
                                        color = palette.accentKeyBackground,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = "'",
                                        color = palette.keySubText,
                                        fontSize = 10.sp,
                                    )
                                }
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.KeyboardCapslock,
                                    contentDescription = "大小写切换",
                                    tint = if (shiftState == ShiftState.CAPS_LOCK) palette.accentKeyText
                                    else if (shiftState == ShiftState.UPPER_ONCE) palette.accentKeyBackground
                                    else palette.keyText,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }

                        ROW_3.forEachIndexed { idx, spec ->
                            if (isSplit && idx == 4) Spacer(modifier = Modifier.width(24.dp))
                            LetterKeyCell(
                                spec = spec,
                                isUpper = isUpper,
                                isGliding = isGlidingActive,
                                rootCoordsProvider = { rootCoords },
                                uiConfig = uiConfig,
                                palette = palette,
                                radius = radius,
                                gapH = gapH,
                                gapV = gapV,
                                modifier = Modifier.weight(1f),
                                onOverlayChange = { activeOverlay = it },
                                onAction = onAction,
                            )
                        }

                        AcceleratedBackspaceKey(
                            palette = palette,
                            radius = radius,
                            modifier = Modifier
                                .weight(1.45f)
                                .padding(horizontal = gapH / 2, vertical = gapV / 2),
                            onAction = onAction,
                        )
                    }
                }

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
                            color = palette.glideTrail.copy(alpha = 0.78f),
                            style = Stroke(width = 7f, cap = StrokeCap.Round, join = StrokeJoin.Round),
                        )
                    }
                }
            }

            // Row 4
            val leftPunct = when {
                isUriField -> "/"
                isEmailField -> "@"
                isCoding -> ","
                else -> "，"
            }
            val rightPunct = when {
                isUriField || isEmailField -> ".com"
                isCoding -> "."
                else -> "。"
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(bottomRowHeight),
                horizontalArrangement = Arrangement.spacedBy(gapH),
            ) {
                ActionTextKey(
                    label = "123",
                    palette = palette,
                    radius = radius,
                    modifier = Modifier.weight(1.25f),
                ) { onAction(KeyboardAction.OpenPanel(KeyboardPanel.NUMBER_PAD)) }

                ActionTextKey(
                    label = leftPunct,
                    palette = palette,
                    radius = radius,
                    modifier = Modifier.weight(0.95f),
                ) { onAction(KeyboardAction.CommitDirect(leftPunct)) }

                val inEnglish = schema == InputSchema.ENGLISH_CODING
                Box(
                    modifier = Modifier
                        .weight(1.05f)
                        .fillMaxSize()
                        .clip(radius)
                        .background(palette.actionKeyBackground)
                        .combinedClickable(
                            onClick = { onAction(KeyboardAction.ToggleChineseEnglish) },
                            onLongClick = { onAction(KeyboardAction.OpenPanel(KeyboardPanel.SCHEMA_PICKER)) },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = if (inEnglish) "英" else "中",
                            color = palette.keyText,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = if (inEnglish) "/中" else "/英",
                            color = palette.keySubText.copy(alpha = 0.72f),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Normal,
                        )
                    }
                }

                var cursorAccum by remember { mutableFloatStateOf(0f) }
                var isSlidingCursor by remember { mutableStateOf(false) }
                Box(
                    modifier = Modifier
                        .weight(3.55f)
                        .fillMaxSize()
                        .clip(radius)
                        .background(
                            if (uiConfig.keyElevationShadowEnabled && !isSlidingCursor) palette.keyBottomShadow
                            else palette.keyBackground,
                        )
                        .padding(bottom = if (uiConfig.keyElevationShadowEnabled && !isSlidingCursor) 1.6.dp else 0.dp)
                        .clip(radius)
                        .background(if (isSlidingCursor) palette.accentKeyBackground.copy(alpha = 0.22f) else palette.keyBackground)
                        .then(
                            if (uiConfig.showKeyBorders) Modifier.border(0.6.dp, palette.keyBorder, radius)
                            else if (uiConfig.keyElevationShadowEnabled) Modifier.border(0.5.dp, palette.keyTopHighlight, radius)
                            else Modifier,
                        )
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
                        text = if (isSlidingCursor) "← 移动光标 →" else schema.shortBadge,
                        color = if (isSlidingCursor) palette.accentKeyBackground else palette.keySubText.copy(alpha = 0.82f),
                        fontSize = 12.sp,
                        fontWeight = if (isSlidingCursor) FontWeight.SemiBold else FontWeight.Medium,
                    )
                }

                ActionTextKey(
                    label = rightPunct,
                    palette = palette,
                    radius = radius,
                    modifier = Modifier.weight(if (rightPunct.length > 1) 1.15f else 0.95f),
                ) { onAction(KeyboardAction.CommitDirect(rightPunct)) }

                Box(
                    modifier = Modifier
                        .weight(1.65f)
                        .fillMaxSize()
                        .clip(radius)
                        .background(palette.accentKeyBackground)
                        .clickable { onAction(KeyboardAction.Enter) },
                    contentAlignment = Alignment.Center,
                ) {
                    if (editorAction == EditorAction.ENTER) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardReturn,
                            contentDescription = "换行",
                            tint = palette.accentKeyText,
                            modifier = Modifier.size(20.dp),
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

        // Pure in-tree floating key preview & long-press overlay (ZERO WindowManager IPC, 120 FPS, crash-proof!)
        val overlay = activeOverlay
        if (overlay != null && !isGlidingActive) {
            val containerWidth = rootCoords?.size?.width?.toFloat() ?: 0f
            val w = if (overlay.showAlts) altsWidthPx else bubbleWidthPx
            val rawX = overlay.anchorCenterX - w / 2f
            val maxX = (containerWidth - w - 4f).coerceAtLeast(4f)
            val clampedX = if (containerWidth > w + 8f) rawX.coerceIn(4f, maxX) else 4f
            val yPos = (overlay.anchorTopY - bubbleHeightPx - liftOffsetPx).coerceAtLeast(0f)

            Box(
                modifier = Modifier
                    .zIndex(10f)
                    .offset { IntOffset(clampedX.roundToInt(), yPos.roundToInt()) },
            ) {
                if (overlay.showAlts) {
                    Row(
                        modifier = Modifier
                            .shadow(6.dp, RoundedCornerShape(10.dp))
                            .clip(RoundedCornerShape(10.dp))
                            .background(palette.toolbarBackground)
                            .border(1.dp, palette.accentKeyBackground, RoundedCornerShape(10.dp))
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        overlay.alts.forEachIndexed { idx, sym ->
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(RoundedCornerShape(7.dp))
                                    .background(
                                        if (idx == overlay.selectedAltIdx) palette.accentKeyBackground
                                        else palette.keyBackground,
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = sym,
                                    color = if (idx == overlay.selectedAltIdx) palette.accentKeyText else palette.keyText,
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .size(width = 46.dp, height = 50.dp)
                            .shadow(6.dp, RoundedCornerShape(10.dp))
                            .clip(RoundedCornerShape(10.dp))
                            .background(palette.accentKeyBackground),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = overlay.label,
                            color = palette.accentKeyText,
                            fontSize = 24.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LetterKeyCell(
    spec: KeySpec,
    isUpper: Boolean,
    isGliding: Boolean,
    rootCoordsProvider: () -> LayoutCoordinates?,
    uiConfig: KeyboardUiConfig,
    palette: KeyboardPalette,
    radius: RoundedCornerShape,
    gapH: androidx.compose.ui.unit.Dp,
    gapV: androidx.compose.ui.unit.Dp,
    modifier: Modifier = Modifier,
    onOverlayChange: (ActiveKeyOverlay?) -> Unit,
    onAction: (KeyboardAction) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val flickThresholdPx = with(density) { 30.dp.toPx() }
    val cancelHoldDxPx = with(density) { 26.dp.toPx() }
    val altStepPx = with(density) { 36.dp.toPx() }

    val displayChar = if (isUpper) spec.primary.uppercaseChar() else spec.primary
    var isPressed by remember { mutableStateOf(false) }
    var keyCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    fun publishOverlay(label: String, showAlts: Boolean, altIdx: Int) {
        val root = rootCoordsProvider()
        val self = keyCoords
        if (root == null || self == null || !root.isAttached || !self.isAttached) return
        val topLeft = root.localPositionOf(self, Offset.Zero)
        onOverlayChange(
            ActiveKeyOverlay(
                label = label,
                alts = spec.longPressAlts,
                showAlts = showAlts,
                selectedAltIdx = altIdx,
                anchorCenterX = topLeft.x + self.size.width / 2f,
                anchorTopY = topLeft.y,
            ),
        )
    }

    // Zero dead-zone outer touch container: edge-to-edge hitbox, visual key cap padded inside
    Box(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned { keyCoords = it }
            .pointerInput(spec, isUpper, uiConfig.flickUpSymbolsEnabled, flickThresholdPx) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val startPos = down.position
                    isPressed = true
                    var isFlick = false
                    var menuOpen = false
                    var altIdx = 0
                    var canceledByGlide = false

                    if (uiConfig.keyPopupEnabled) {
                        publishOverlay(displayChar.toString(), showAlts = false, altIdx = 0)
                    }

                    val longPressJob = scope.launch {
                        delay(380L)
                        if (isPressed && !isFlick && !isGliding) {
                            menuOpen = true
                            publishOverlay(displayChar.toString(), showAlts = true, altIdx = 0)
                        }
                    }

                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (change.isConsumed || isGliding) {
                            canceledByGlide = true
                            break
                        }
                        if (!change.pressed) break
                        val dx = change.position.x - startPos.x
                        val dy = change.position.y - startPos.y

                        if (menuOpen) {
                            val nextIdx = ((dx / altStepPx).toInt()).coerceIn(0, spec.longPressAlts.lastIndex)
                            if (nextIdx != altIdx) {
                                altIdx = nextIdx
                                publishOverlay(displayChar.toString(), showAlts = true, altIdx = altIdx)
                            }
                        } else if (uiConfig.flickUpSymbolsEnabled && dy < -flickThresholdPx && abs(dy) > abs(dx)) {
                            if (!isFlick) {
                                isFlick = true
                                longPressJob.cancel()
                                if (uiConfig.keyPopupEnabled) {
                                    publishOverlay(spec.flickSymbol, showAlts = false, altIdx = 0)
                                }
                            }
                        } else if (abs(dx) > cancelHoldDxPx) {
                            longPressJob.cancel()
                        }
                    }

                    longPressJob.cancel()
                    isPressed = false
                    onOverlayChange(null)

                    if (!canceledByGlide && !isGliding) {
                        when {
                            menuOpen -> onAction(KeyboardAction.CommitDirect(spec.longPressAlts[altIdx]))
                            isFlick -> onAction(KeyboardAction.CommitDirect(spec.flickSymbol))
                            else -> {
                                val w = keyCoords?.size?.width?.toFloat() ?: 0f
                                val h = keyCoords?.size?.height?.toFloat() ?: 0f
                                val spatialAlt = if (!isUpper && w > 0f && h > 0f) {
                                    resolveSpatialBorderNeighbor(spec.primary, startPos.x, startPos.y, w, h)
                                } else {
                                    null
                                }
                                onAction(KeyboardAction.KeyChar(displayChar, altChar = spatialAlt))
                            }
                        }
                    }
                }
            }
            .padding(horizontal = gapH / 2, vertical = gapV / 2),
    ) {
        val activePress = isPressed && !isGliding
        val pressScale by animateFloatAsState(
            targetValue = if (activePress) 0.93f else 1f,
            animationSpec = spring(dampingRatio = 0.65f, stiffness = 1800f),
            label = "keyScale",
        )
        val showBevel = uiConfig.keyElevationShadowEnabled && !activePress

        // Sculpted tactile keycap: 1.6dp lower bevel shadow + crisp top rim highlight + 120Hz GPU spring recoil
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = pressScale
                    scaleY = pressScale
                }
                .clip(radius)
                .background(if (showBevel) palette.keyBottomShadow else palette.keyPressedBackground)
                .padding(bottom = if (showBevel) 1.6.dp else 0.dp)
                .clip(radius)
                .background(if (activePress) palette.keyPressedBackground else palette.keyBackground)
                .then(
                    if (uiConfig.showKeyBorders) Modifier.border(0.6.dp, palette.keyBorder, radius)
                    else if (uiConfig.keyElevationShadowEnabled) Modifier.border(0.5.dp, palette.keyTopHighlight, radius)
                    else Modifier,
                ),
        ) {
            if (uiConfig.flickUpSymbolsEnabled) {
                Text(
                    text = spec.flickSymbol,
                    color = palette.keySubText.copy(alpha = 0.48f),
                    fontSize = 9.sp,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 1.5.dp, end = 3.5.dp),
                )
            }
            Text(
                text = displayChar.toString(),
                color = palette.keyText,
                fontSize = 20.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(top = if (uiConfig.flickUpSymbolsEnabled) 3.dp else 0.dp),
            )
        }
    }
}

@Composable
private fun AcceleratedBackspaceKey(
    palette: KeyboardPalette,
    radius: RoundedCornerShape,
    modifier: Modifier = Modifier,
    onAction: (KeyboardAction) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val swipeWordPx = with(density) { 30.dp.toPx() }
    var pressed by remember { mutableStateOf(false) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .clip(radius)
            .background(if (pressed) palette.dangerAccent.copy(alpha = 0.25f) else palette.actionKeyBackground)
            .pointerInput(swipeWordPx) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val startX = down.position.x
                    pressed = true
                    var swipedWordDelete = false
                    var repeated = false

                    val repeatJob = scope.launch {
                        delay(330L)
                        var ticks = 0
                        while (pressed && !swipedWordDelete) {
                            repeated = true
                            onAction(KeyboardAction.Backspace)
                            ticks++
                            delay(if (ticks > 8) 38L else 68L)
                        }
                    }

                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        if (!swipedWordDelete && (change.position.x - startX) < -swipeWordPx) {
                            swipedWordDelete = true
                            repeatJob.cancel()
                            onAction(KeyboardAction.DeleteWholeWord)
                        }
                    }

                    repeatJob.cancel()
                    pressed = false
                    if (!swipedWordDelete && !repeated) {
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
            fontSize = if (label.length > 2) 11.sp else 13.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}
