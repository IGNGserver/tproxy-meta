package io.github.igngserver.tproxymeta.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SectionTitle(title: String, modifier: Modifier = Modifier) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge.copy(
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.2.sp
        ),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(start = 8.dp, bottom = 8.dp, top = 16.dp)
    )
}

@Composable
fun AppCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp
    ) {
        Column(modifier = Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
fun CardDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 18.dp),
        thickness = 0.6.dp,
        color = MaterialTheme.colorScheme.outlineVariant
    )
}

@Composable
fun SwitchSettingRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface
            )
            if (subtitle.isNotEmpty()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled
        )
    }
}

@Composable
fun ActionSettingRow(
    title: String,
    subtitle: String,
    trailingText: String = "",
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface
            )
            if (subtitle.isNotEmpty()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (trailingText.isNotEmpty()) {
            Text(
                text = trailingText,
                modifier = Modifier.widthIn(max = 110.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun SegmentedChoiceBar(
    options: List<Pair<String, String>>, // key to label
    selectedKey: String,
    enabled: Boolean = true,
    onSelect: (String) -> Unit
) {
    val largeText = LocalDensity.current.fontScale > 1.4f
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (largeText) Modifier.horizontalScroll(rememberScrollState()) else Modifier)
            .selectableGroup()
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        options.forEach { (key, label) ->
            val selected = key == selectedKey
            val color by animateColorAsState(
                if (selected) MaterialTheme.colorScheme.surface else Color.Transparent,
                tween(Motion.fast), label = "segment"
            )
            Box(
                modifier = Modifier
                    .then(if (largeText) Modifier else Modifier.weight(1f))
                    .clip(RoundedCornerShape(10.dp))
                    .background(color)
                    .selectable(selected, enabled = enabled, role = Role.Tab) { if (!selected) onSelect(key) }
                    .heightIn(min = 48.dp)
                    .padding(horizontal = if (largeText) 16.dp else 0.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                    ),
                    color = if (selected) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var idx = 0
    while (value >= 1024.0 && idx < units.lastIndex) {
        value /= 1024.0
        idx++
    }
    return if (idx <= 1) String.format(Locale.US, "%.0f %s", value, units[idx])
    else String.format(Locale.US, "%.2f %s", value, units[idx])
}

fun formatSpeed(bytesPerSec: Long): String = "${formatBytes(bytesPerSec)}/s"

fun formatTime(epochMs: Long): String {
    if (epochMs <= 0L) return "未记录"
    return SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(epochMs))
}

fun formatDate(epochMs: Long): String {
    if (epochMs <= 0L) return "长期有效"
    return SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date(epochMs))
}

@Composable
fun delayColor(delay: Int?): Color = when {
    delay == null -> MaterialTheme.colorScheme.onSurfaceVariant
    delay < 0 -> AppColors.ErrorRed
    delay < 200 -> AppColors.ActiveGreen
    delay < 500 -> AppColors.SleepAmber
    else -> AppColors.ErrorRed
}

@Composable
fun Caption(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
fun ChipStatus(text: String, color: Color = MaterialTheme.colorScheme.primary) {
    val tint by animateColorAsState(color, tween(Motion.normal), label = "status")
    Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surface, contentColor = tint) {
        Row(
            Modifier.animateContentSize().padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Box(Modifier.size(8.dp).background(tint, RoundedCornerShape(50)))
            Text(text, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
fun SearchField(query: String, hint: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = query, onValueChange = onChange, singleLine = true,
        modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium,
        label = { Text(hint, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { Icon(Icons.Rounded.Search, null) },
        trailingIcon = if (query.isBlank()) null else ({
            IconButton(onClick = { onChange("") }) { Icon(Icons.Rounded.Close, "清除搜索") }
        })
    )
}

@Composable
fun Toolbar(content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically, content = content
    )
}

@Composable
fun EmptyPanel(title: String, hint: String, action: String? = null, onClick: () -> Unit = {}) {
    AppCard {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (hint.isNotEmpty()) Caption(hint)
            if (action != null) FilledTonalButton(onClick = onClick) { Text(action) }
        }
    }
}

@Composable
fun Modifier.pressFeedback(source: MutableInteractionSource): Modifier {
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) .975f else 1f, spring(.82f, 700f), label = "press")
    return graphicsLayer { scaleX = scale; scaleY = scale }
}

@Composable
fun <T> ChoiceMenu(
    label: String,
    choices: List<T>,
    describe: (T) -> String,
    choose: (T) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilledTonalButton(onClick = { open = true }) {
            Text(label)
            Icon(Icons.Rounded.ArrowDropDown, null)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            choices.forEach { option ->
                DropdownMenuItem(text = { Text(describe(option)) }, onClick = {
                    open = false
                    choose(option)
                })
            }
        }
    }
}

val LocalWide = staticCompositionLocalOf { false }
val LocalReselect = compositionLocalOf { 0 }

@Composable
fun ScrollToTop(scroll: suspend () -> Unit) {
    val signal = LocalReselect.current
    val initial = remember { signal }
    LaunchedEffect(signal) { if (initial != signal) scroll() }
}

@Composable
fun GroupItem(index: Int, count: Int, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val top = if (index == 0) 22.dp else 2.dp
    val bottom = if (index == count - 1) 22.dp else 2.dp
    Surface(
        modifier.fillMaxWidth().padding(bottom = 1.dp),
        shape = RoundedCornerShape(top, top, bottom, bottom), content = content
    )
}
