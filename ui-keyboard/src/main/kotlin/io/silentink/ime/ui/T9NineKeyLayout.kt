package io.silentink.ime.ui

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.silentink.ime.rime.EngineSnapshot
import io.silentink.ime.rime.InputSchema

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

private val DEFAULT_T9_PUNCT = listOf("，", "。", "？", "！", "、", "：", "；", "“”")

@Composable
fun T9NineKeyLayout(
    snapshot: EngineSnapshot,
    uiConfig: KeyboardUiConfig,
    palette: KeyboardPalette,
    onAction: (KeyboardAction) -> Unit,
) {
    val isStroke = snapshot.schema == InputSchema.STROKE
    val rows = if (isStroke) STROKE_ROWS else T9_PINYIN_ROWS
    val radius = RoundedCornerShape(uiConfig.keyCornerRadiusDp.dp)
    val gapH = uiConfig.keyHorizontalGapDp.dp
    val gapV = uiConfig.keyVerticalGapDp.dp

    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(if (isLandscape) 164.dp else 214.dp)
            .padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(gapH),
    ) {
        // Left sidebar: T9 syllable selector when composing, quick punctuation otherwise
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

        // Center 3x3 T9 grid + bottom bar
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
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxSize()
                                .clip(radius)
                                .background(if (uiConfig.keyElevationShadowEnabled) palette.keyBottomShadow else palette.keyBackground)
                                .padding(bottom = if (uiConfig.keyElevationShadowEnabled) 1.6.dp else 0.dp)
                                .clip(radius)
                                .background(palette.keyBackground)
                                .then(
                                    if (uiConfig.showKeyBorders) Modifier.border(0.6.dp, palette.keyBorder, radius)
                                    else if (uiConfig.keyElevationShadowEnabled) Modifier.border(0.5.dp, palette.keyTopHighlight, radius)
                                    else Modifier,
                                )
                                .clickable {
                                    if (!isStroke && cell.digit == '1') {
                                        onAction(KeyboardAction.CommitDirect("，"))
                                    } else if (isStroke && cell.digit in listOf('1', '2', '3')) {
                                        onAction(KeyboardAction.CommitDirect(cell.primary))
                                    } else {
                                        onAction(KeyboardAction.KeyChar(cell.digit))
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    text = cell.primary,
                                    color = palette.keyText,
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
                }
            }

            // Bottom row: ?123 | 空格 | 26键切换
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
                Box(
                    modifier = Modifier
                        .weight(1.6f)
                        .fillMaxSize()
                        .clip(radius)
                        .background(palette.keyBackground)
                        .clickable { onAction(KeyboardAction.Space) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(text = "空格", color = palette.keySubText, fontSize = 13.sp)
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

        // Right action column: Backspace | 重输/符号 | 回车
        Column(
            modifier = Modifier
                .weight(0.95f)
                .fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(gapV),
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
                    .clickable { onAction(KeyboardAction.SwitchSchema(InputSchema.ENGLISH_CODING)) },
                contentAlignment = Alignment.Center,
            ) {
                Text(text = "EN", color = palette.keyText, fontSize = 14.sp, fontWeight = FontWeight.Medium)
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
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardReturn,
                    contentDescription = "回车",
                    tint = palette.accentKeyText,
                    modifier = Modifier.size(21.dp),
                )
            }
        }
    }
}
