package cn.raincheck.android.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cn.raincheck.android.ui.components.LiquidCanvas
import cn.raincheck.android.ui.theme.LiquidMetrics
import cn.raincheck.android.ui.theme.LiquidTheme

@Composable
internal fun DisclaimerGate(lines: List<String>, onAccept: () -> Unit) {
    var showing by rememberSaveable { mutableStateOf(true) }
    val colors = LiquidTheme.colors
    LiquidCanvas {
        if (!showing || lines.isEmpty()) {
            Column(
                modifier = Modifier.align(Alignment.Center).safeDrawingPadding().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Icon(Icons.Rounded.Lock, contentDescription = null, tint = colors.accent)
                Text(
                    if (lines.isEmpty()) "无法读取免责声明，请重新安装完整版本。"
                    else "同意免责声明后才能使用 RainCheck",
                    color = colors.primaryText,
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.titleMedium,
                )
                if (lines.isNotEmpty()) {
                    Button(onClick = { showing = true }) {
                        Text("重新查看免责声明")
                    }
                }
            }
        }
    }

    if (!showing || lines.isEmpty()) return
    Dialog(
        onDismissRequest = { showing = false },
        properties = DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.padding(16.dp).widthIn(max = 520.dp).fillMaxWidth().heightIn(max = 700.dp),
            shape = RoundedCornerShape(LiquidMetrics.cornerRadiusCard),
            color = colors.elevatedSurface,
        ) {
            Column {
                Row(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Description, contentDescription = null, tint = colors.accent)
                    Text(
                        lines.first().removePrefix("# "),
                        modifier = Modifier.semantics { heading() },
                        style = MaterialTheme.typography.headlineSmall,
                    )
                }
                HorizontalDivider(color = colors.hairline)
                Column(
                    modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    lines.drop(1).forEach { DisclaimerParagraph(it) }
                }
                HorizontalDivider(color = colors.hairline)
                Row(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val padding = PaddingValues(horizontal = 8.dp, vertical = 13.dp)
                    TextButton(onClick = { showing = false }, modifier = Modifier.weight(1f), contentPadding = padding) {
                        Text("暂不同意", color = colors.secondaryText)
                    }
                    Button(onClick = onAccept, modifier = Modifier.weight(1.4f), contentPadding = padding) {
                        Text("同意并继续")
                    }
                }
            }
        }
    }
}

@Composable
private fun DisclaimerParagraph(line: String) {
    val colors = LiquidTheme.colors
    if (line.startsWith("## ")) {
        Text(
            line.removePrefix("## "),
            modifier = Modifier.padding(top = 6.dp).semantics { heading() },
            style = MaterialTheme.typography.titleMedium,
            color = colors.primaryText,
        )
        return
    }
    val highlighted = line.startsWith("> ")
    Text(
        text = buildAnnotatedString {
            line.removePrefix("> ").split("**").forEachIndexed { index, part ->
                if (index % 2 == 0) append(part)
                else withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(part) }
            }
        },
        modifier = if (highlighted) Modifier.background(colors.accentFill, RoundedCornerShape(12.dp))
            .padding(12.dp) else Modifier,
        style = MaterialTheme.typography.bodyMedium,
        lineHeight = 24.sp,
        color = if (highlighted) colors.accent else colors.primaryText,
    )
}
