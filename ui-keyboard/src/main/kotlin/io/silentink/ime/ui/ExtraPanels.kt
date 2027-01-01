package io.silentink.ime.ui

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.Dialpad
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.OpenWith
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tag
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.silentink.ime.privacy.EditorAction
import io.silentink.ime.rime.CandidateItem
import kotlinx.coroutines.delay

/**
 * Clean 2x4 tool drawer keeping the main keyboard toolbar ultra-minimal and airy.
 */
@Composable
fun MoreToolsPanel(
    incognitoActive: Boolean,
    schemaBadge: String,
    modeLabel: String,
    palette: KeyboardPalette,
    onAction: (KeyboardAction) -> Unit,
) {
    var shredArmed by remember { mutableStateOf(false) }

    LaunchedEffect(shredArmed) {
        if (shredArmed) {
            delay(2_500L)
            shredArmed = false
        }
    }

    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(if (isLandscape) 160.dp else 216.dp)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ToolGridTile(
                icon = Icons.Rounded.Dialpad,
                label = "数字键盘",
                palette = palette,
                modifier = Modifier.weight(1f),
            ) { onAction(KeyboardAction.OpenPanel(KeyboardPanel.NUMBER_PAD)) }

            ToolGridTile(
                icon = Icons.Rounded.Draw,
                label = "手写输入",
                palette = palette,
                modifier = Modifier.weight(1f),
            ) { onAction(KeyboardAction.OpenPanel(KeyboardPanel.HANDWRITING)) }

            ToolGridTile(
                icon = Icons.Rounded.Keyboard,
                label = "方案 · $schemaBadge",
                palette = palette,
                modifier = Modifier.weight(1f),
            ) { onAction(KeyboardAction.OpenPanel(KeyboardPanel.SCHEMA_PICKER)) }

            ToolGridTile(
                icon = Icons.Rounded.OpenWith,
                label = "文本编辑",
                palette = palette,
                modifier = Modifier.weight(1f),
            ) { onAction(KeyboardAction.OpenPanel(KeyboardPanel.TEXT_EDIT)) }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ToolGridTile(
                icon = Icons.Rounded.Tag,
                label = "符号大全",
                palette = palette,
                modifier = Modifier.weight(1f),
            ) { onAction(KeyboardAction.OpenPanel(KeyboardPanel.SYMBOLS)) }

            ToolGridTile(
                icon = Icons.Rounded.Security,
                label = if (incognitoActive) "无痕：开" else "无痕：关",
                accentTint = if (incognitoActive) palette.incognitoBadgeFg else null,
                palette = palette,
                modifier = Modifier.weight(1f),
            ) { onAction(KeyboardAction.ToggleIncognito) }

            ToolGridTile(
                icon = Icons.Rounded.DeleteForever,
                label = if (shredArmed) "再点粉碎" else "粉碎缓存",
                accentTint = palette.dangerAccent,
                highlighted = shredArmed,
                palette = palette,
                modifier = Modifier.weight(1f),
            ) {
                if (shredArmed) {
                    shredArmed = false
                    onAction(KeyboardAction.PanicShred)
                    onAction(KeyboardAction.OpenPanel(KeyboardPanel.KEYBOARD))
                } else {
                    shredArmed = true
                }
            }

            ToolGridTile(
                icon = Icons.Rounded.Settings,
                label = "完整设置",
                palette = palette,
                modifier = Modifier.weight(1f),
            ) { onAction(KeyboardAction.OpenSettingsApp) }
        }
    }
}

@Composable
private fun ToolGridTile(
    icon: ImageVector,
    label: String,
    palette: KeyboardPalette,
    modifier: Modifier = Modifier,
    accentTint: Color? = null,
    highlighted: Boolean = false,
    onClick: () -> Unit,
) {
    val bg = when {
        highlighted -> palette.dangerAccent
        else -> palette.keyBackground
    }
    val fg = when {
        highlighted -> palette.accentKeyText
        accentTint != null -> accentTint
        else -> palette.keyText
    }
    Column(
        modifier = modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(imageVector = icon, contentDescription = label, tint = fg, modifier = Modifier.size(22.dp))
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = label,
            color = fg,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
fun ExpandedCandidatesPanel(
    candidates: List<CandidateItem>,
    palette: KeyboardPalette,
    onAction: (KeyboardAction) -> Unit,
) {
    // 0 = 全部, 1 = 词组, 2 = 单字 (Sogou-style candidate filter)
    var filterTab by remember { mutableIntStateOf(0) }
    val indexedFiltered = remember(candidates, filterTab) {
        candidates.mapIndexed { idx, item -> idx to item }.filter { (_, item) ->
            when (filterTab) {
                1 -> item.text.length >= 2
                2 -> item.text.length == 1
                else -> true
            }
        }
    }
    val columns = when (filterTab) {
        2 -> 5
        1 -> 2
        else -> 3
    }

    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(if (isLandscape) 168.dp else 228.dp)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            listOf("全部", "词组", "单字").forEachIndexed { idx, label ->
                val selected = filterTab == idx
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) palette.accentKeyBackground else palette.actionKeyBackground)
                        .clickable { filterTab = idx }
                        .padding(horizontal = 12.dp, vertical = 5.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        color = if (selected) palette.accentKeyText else palette.keyText,
                        fontSize = 12.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
            Spacer(modifier = Modifier.weight(1f))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(palette.actionKeyBackground)
                    .clickable { onAction(KeyboardAction.OpenPanel(KeyboardPanel.KEYBOARD)) }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
            ) {
                Text(text = "返回键盘", color = palette.keySubText, fontSize = 11.sp)
            }
        }

        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.weight(1f),
        ) {
            itemsIndexed(indexedFiltered) { _, (origIdx, item) ->
                Box(
                    modifier = Modifier
                        .height(42.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(palette.keyBackground)
                        .clickable {
                            onAction(KeyboardAction.SelectCandidate(origIdx))
                            onAction(KeyboardAction.OpenPanel(KeyboardPanel.KEYBOARD))
                        }
                        .padding(horizontal = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = item.text,
                        color = if (origIdx == 0) palette.accentKeyBackground else palette.keyText,
                        fontSize = if (item.text.length >= 6) 13.sp else 16.sp,
                        fontWeight = if (origIdx == 0) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * Sogou/WeChat-grade standalone big 0-9 Number Pad with left quick-operator rail,
 * sculpted tactile 3x4 digit keys, 1-tap Symbols jump, and Back-to-Keyboard key.
 */
@Composable
fun StandardNumberPad(
    editorAction: EditorAction,
    palette: KeyboardPalette,
    onAction: (KeyboardAction) -> Unit,
    onSwitchToStandardKeyboard: () -> Unit,
) {
    val radius = RoundedCornerShape(8.dp)
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val totalHeight = if (isLandscape) 168.dp else 218.dp
    val sideOperators = remember { listOf("+", "-", "*", "/", "=", "(", ")", "%", ":", "@", "#", "￥") }
    val digitRows = remember {
        listOf(
            listOf("1", "2", "3"),
            listOf("4", "5", "6"),
            listOf("7", "8", "9"),
        )
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(totalHeight)
            .padding(horizontal = 5.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        // Left quick-operator & math rail
        LazyColumn(
            modifier = Modifier
                .weight(0.78f)
                .fillMaxHeight()
                .clip(radius)
                .background(palette.actionKeyBackground)
                .padding(vertical = 3.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            items(sideOperators) { op ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onAction(KeyboardAction.CommitDirect(op)) }
                        .padding(vertical = 7.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = op,
                        color = palette.keyText,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }

        // Center 3x4 big sculpted tactile number keys
        Column(
            modifier = Modifier
                .weight(3.2f)
                .fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            digitRows.forEach { row ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    row.forEach { digit ->
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxSize()
                                .clip(radius)
                                .background(palette.keyBottomShadow)
                                .padding(bottom = 1.6.dp)
                                .clip(radius)
                                .background(palette.keyBackground)
                                .border(0.5.dp, palette.keyTopHighlight, radius)
                                .clickable { onAction(KeyboardAction.CommitDirect(digit)) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = digit,
                                color = palette.keyText,
                                fontSize = 21.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }

            // Bottom row: 符号 | 0 | .
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize()
                        .clip(radius)
                        .background(palette.actionKeyBackground)
                        .clickable { onAction(KeyboardAction.OpenPanel(KeyboardPanel.SYMBOLS)) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(text = "符号", color = palette.keyText, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize()
                        .clip(radius)
                        .background(palette.keyBottomShadow)
                        .padding(bottom = 1.6.dp)
                        .clip(radius)
                        .background(palette.keyBackground)
                        .border(0.5.dp, palette.keyTopHighlight, radius)
                        .clickable { onAction(KeyboardAction.CommitDirect("0")) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(text = "0", color = palette.keyText, fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize()
                        .clip(radius)
                        .background(palette.keyBottomShadow)
                        .padding(bottom = 1.6.dp)
                        .clip(radius)
                        .background(palette.keyBackground)
                        .border(0.5.dp, palette.keyTopHighlight, radius)
                        .clickable { onAction(KeyboardAction.CommitDirect(".")) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(text = ".", color = palette.keyText, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        // Right action column: 退格 | 空格 | 返回 | 确认
        Column(
            modifier = Modifier
                .weight(0.96f)
                .fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(radius)
                    .background(palette.actionKeyBackground)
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
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(radius)
                    .background(palette.actionKeyBackground)
                    .clickable { onAction(KeyboardAction.CommitDirect(" ")) },
                contentAlignment = Alignment.Center,
            ) {
                Text(text = "空格", color = palette.keyText, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(radius)
                    .background(palette.actionKeyBackground)
                    .clickable(onClick = onSwitchToStandardKeyboard),
                contentAlignment = Alignment.Center,
            ) {
                Text(text = "返回", color = palette.keyText, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(radius)
                    .background(palette.accentKeyBackground)
                    .clickable { onAction(KeyboardAction.Enter) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (editorAction == EditorAction.ENTER) "确认" else editorAction.label,
                    color = palette.accentKeyText,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

/**
 * Anti-shoulder-surfing randomized numeric keypad for PIN / numeric password fields.
 */
@Composable
fun RandomizedPasswordNumpad(
    sessionKey: Any,
    editorAction: EditorAction,
    palette: KeyboardPalette,
    onAction: (KeyboardAction) -> Unit,
    onSwitchToStandardKeyboard: () -> Unit,
) {
    var shuffleSeed by remember(sessionKey) { mutableIntStateOf(0) }
    val digits = remember(sessionKey, shuffleSeed) { ('0'..'9').toList().shuffled() }
    val radius = RoundedCornerShape(8.dp)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "防肩窥随机数字键盘 · 屏幕保护已锁",
                color = palette.incognitoBadgeFg,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "重新洗牌",
                    color = palette.accentKeyBackground,
                    fontSize = 12.sp,
                    modifier = Modifier.clickable { shuffleSeed++ },
                )
                Text(
                    text = "切全键盘",
                    color = palette.keySubText,
                    fontSize = 12.sp,
                    modifier = Modifier.clickable(onClick = onSwitchToStandardKeyboard),
                )
            }
        }

        for (row in 0 until 3) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (col in 0 until 3) {
                    val d = digits[row * 3 + col]
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize()
                            .clip(radius)
                            .background(palette.keyBackground)
                            .border(0.6.dp, palette.keyBorder, radius)
                            .clickable { onAction(KeyboardAction.CommitDirect(d.toString())) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(text = d.toString(), color = palette.keyText, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxSize()
                    .clip(radius)
                    .background(palette.actionKeyBackground)
                    .clickable { onAction(KeyboardAction.Backspace) },
                contentAlignment = Alignment.Center,
            ) {
                Text(text = "退格", color = palette.keyText, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxSize()
                    .clip(radius)
                    .background(palette.keyBackground)
                    .border(0.6.dp, palette.keyBorder, radius)
                    .clickable { onAction(KeyboardAction.CommitDirect(digits[9].toString())) },
                contentAlignment = Alignment.Center,
            ) {
                Text(text = digits[9].toString(), color = palette.keyText, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxSize()
                    .clip(radius)
                    .background(palette.accentKeyBackground)
                    .clickable { onAction(KeyboardAction.Enter) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (editorAction == EditorAction.ENTER) "确认" else editorAction.label,
                    color = palette.accentKeyText,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}
