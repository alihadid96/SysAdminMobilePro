@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package desk.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.TooltipPlacement
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.rememberDialogState

/*
 * Windows-style controls. Functions named like their Material counterparts (Button, OutlinedButton, TextButton,
 * IconButton, FilterChip, Checkbox, Switch, OutlinedTextField, TabRow, Tab, AlertDialog, DropdownMenuItem) take
 * precedence over the `androidx.compose.material3.*` star import inside this package, so every screen uses them.
 */

private const val PRIMARY = 0
private const val NORMAL = 1
private const val FLAT = 2

@Composable
fun WinButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, style: Int = NORMAL, content: @Composable RowScope.() -> Unit) {
    val src = remember { MutableInteractionSource() }
    val hovered by src.collectIsHoveredAsState()
    val pressed by src.collectIsPressedAsState()
    val shape = RoundedCornerShape(4.dp)
    val bg = when (style) {
        PRIMARY -> if (!enabled) C.disabled.copy(alpha = 0.35f) else if (pressed) C.primary.copy(alpha = 0.85f) else if (hovered) C.primaryHover else C.primary
        NORMAL -> if (!enabled) C.bg else if (pressed) C.pressed else if (hovered) C.hover else C.button
        else -> if (enabled && (hovered || pressed)) C.hover else Color.Transparent
    }
    val fg = when {
        !enabled -> C.disabled
        style == PRIMARY -> C.onPrimary
        style == FLAT -> C.primary
        else -> C.text
    }
    var m = modifier.defaultMinSize(minHeight = 28.dp).clip(shape).background(bg)
    if (style == NORMAL) m = m.border(1.dp, if (hovered && enabled) C.primary.copy(alpha = 0.6f) else C.border, shape)
    Row(
        m.hoverable(src, enabled).clickable(src, indication = null, enabled = enabled, onClick = onClick)
            .padding(horizontal = if (style == FLAT) 8.dp else 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        CompositionLocalProvider(LocalContentColor provides fg) {
            ProvideTextStyle(TextStyle(fontSize = 13.sp, color = fg, fontFamily = UiFont)) { content() }
        }
    }
}

@Composable
fun Button(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, colors: ButtonColors? = null, content: @Composable RowScope.() -> Unit) =
    WinButton(onClick, modifier, enabled, PRIMARY, content)

@Composable
fun OutlinedButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, colors: ButtonColors? = null, content: @Composable RowScope.() -> Unit) =
    WinButton(onClick, modifier, enabled, NORMAL, content)

@Composable
fun TextButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, colors: ButtonColors? = null, content: @Composable RowScope.() -> Unit) =
    WinButton(onClick, modifier, enabled, FLAT, content)

@Composable
fun IconButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable () -> Unit) {
    val src = remember { MutableInteractionSource() }
    val hovered by src.collectIsHoveredAsState()
    Box(
        modifier.size(28.dp).clip(RoundedCornerShape(4.dp)).background(if (hovered && enabled) C.hover else Color.Transparent)
            .hoverable(src, enabled).clickable(src, indication = null, enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalContentColor provides if (enabled) C.text.copy(alpha = 0.85f) else C.disabled) {
            Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) { content() }
        }
    }
}

/** Small icon button with a tooltip (toolbars). */
@Composable
fun ToolIcon(icon: ImageVector, tip: String, enabled: Boolean = true, tint: Color? = null, onClick: () -> Unit) {
    Tip(tip) { IconButton(onClick = onClick, enabled = enabled) { Icon(icon, tip, tint = tint ?: LocalContentColor.current) } }
}

@Composable
fun Tip(text: String, content: @Composable () -> Unit) {
    TooltipArea(
        tooltip = {
            Box(Modifier.clip(RoundedCornerShape(3.dp)).background(C.panel).border(1.dp, C.border, RoundedCornerShape(3.dp)).padding(horizontal = 8.dp, vertical = 4.dp)) {
                Text(text, fontSize = 12.sp)
            }
        },
        delayMillis = 500, tooltipPlacement = TooltipPlacement.CursorPoint(offset = DpOffset(0.dp, 20.dp)),
    ) { content() }
}

/** Large toolbar button (icon above label), as in MobaXterm's toolbar. */
@Composable
fun ToolbarButton(icon: ImageVector, label: String, tint: Color = C.primary, onClick: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    val hovered by src.collectIsHoveredAsState()
    Column(
        Modifier.width(68.dp).clip(RoundedCornerShape(4.dp)).background(if (hovered) C.hover else Color.Transparent)
            .hoverable(src).clickable(src, indication = null, onClick = onClick).padding(vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, label, tint = tint, modifier = Modifier.size(26.dp))
        Spacer(Modifier.height(2.dp))
        Text(label, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = C.text)
    }
}

@Composable
fun FilterChip(selected: Boolean, onClick: () -> Unit, label: @Composable () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val src = remember { MutableInteractionSource() }
    val hovered by src.collectIsHoveredAsState()
    val shape = RoundedCornerShape(3.dp)
    Box(
        modifier.heightIn(min = 26.dp).clip(shape).background(if (selected) C.selected else if (hovered) C.hover else C.button)
            .border(1.dp, if (selected) C.primary else C.border, shape)
            .hoverable(src, enabled).clickable(src, indication = null, enabled = enabled, onClick = onClick).padding(horizontal = 10.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        ProvideTextStyle(TextStyle(fontSize = 12.sp, fontFamily = UiFont, color = if (selected) C.text else C.text.copy(alpha = 0.85f),
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)) { label() }
    }
}

@Composable
fun AssistChip(onClick: () -> Unit, label: @Composable () -> Unit, modifier: Modifier = Modifier) = FilterChip(false, onClick, label, modifier)

@Composable
fun WinCheck(checked: Boolean, onChange: ((Boolean) -> Unit)?, enabled: Boolean = true) {
    val shape = RoundedCornerShape(3.dp)
    Box(
        Modifier.size(16.dp).clip(shape).background(if (checked) C.primary else C.panel)
            .border(1.dp, if (checked) C.primary else C.borderStrong, shape)
            .clickable(enabled = enabled && onChange != null) { onChange?.invoke(!checked) },
        contentAlignment = Alignment.Center,
    ) { if (checked) Icon(Icons.Default.Check, null, tint = C.onPrimary, modifier = Modifier.size(13.dp)) }
}

@Composable
fun Checkbox(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) =
    Box(modifier.padding(6.dp)) { WinCheck(checked, onCheckedChange, enabled) }

/** Windows 11 toggle switch. */
@Composable
fun Switch(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier.size(40.dp, 20.dp).clip(shape).background(if (checked) C.primary else C.panel)
            .border(1.dp, if (checked) C.primary else C.muted, shape)
            .clickable(enabled = enabled && onCheckedChange != null) { onCheckedChange?.invoke(!checked) }.padding(4.dp),
        contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
    ) { Box(Modifier.size(12.dp).clip(RoundedCornerShape(6.dp)).background(if (checked) C.onPrimary else C.muted)) }
}

@Composable
fun OutlinedTextField(
    value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, textStyle: TextStyle? = null,
    label: (@Composable () -> Unit)? = null, placeholder: (@Composable () -> Unit)? = null, leadingIcon: (@Composable () -> Unit)? = null,
    singleLine: Boolean = false, minLines: Int = 1,
) {
    Column(modifier) {
        if (label != null) ProvideTextStyle(TextStyle(fontSize = 12.sp, color = C.muted, fontFamily = UiFont)) { label() }
        Box {
            WinTextField(value, onValueChange, Modifier.fillMaxWidth(), singleLine = singleLine, minLines = minLines, enabled = enabled,
                leading = leadingIcon?.let { l -> { Box(Modifier.size(16.dp)) { CompositionLocalProvider(LocalContentColor provides C.muted) { l() } } } })
            if (value.isEmpty() && placeholder != null) Box(Modifier.padding(start = if (leadingIcon != null) 30.dp else 8.dp, top = 6.dp)) {
                ProvideTextStyle(TextStyle(fontSize = 13.sp, color = C.disabled, fontFamily = UiFont)) { placeholder() }
            }
        }
    }
}

@Composable
fun TabRow(selectedTabIndex: Int, modifier: Modifier = Modifier, containerColor: Color = Color.Transparent, tabs: @Composable () -> Unit) {
    Column(modifier) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(2.dp)) { tabs() }
        Box(Modifier.fillMaxWidth().height(1.dp).background(C.border))
    }
}

@Composable
fun ScrollableTabRow(selectedTabIndex: Int, modifier: Modifier = Modifier, containerColor: Color = Color.Transparent, edgePadding: Dp = 0.dp, tabs: @Composable () -> Unit) =
    TabRow(selectedTabIndex, modifier, containerColor, tabs)

@Composable
fun Tab(selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, text: (@Composable () -> Unit)? = null) {
    val src = remember { MutableInteractionSource() }
    val hovered by src.collectIsHoveredAsState()
    Column(modifier.clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp)).background(if (hovered && !selected) C.hover else Color.Transparent)
        .hoverable(src).clickable(src, indication = null, onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            ProvideTextStyle(TextStyle(fontSize = 13.sp, fontFamily = UiFont, color = if (selected) C.text else C.muted,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)) { text?.invoke() }
        }
        Box(Modifier.width(24.dp).height(3.dp).clip(RoundedCornerShape(2.dp)).background(if (selected) C.primary else Color.Transparent))
    }
}

@Composable
fun DropdownMenuItem(text: @Composable () -> Unit, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, leadingIcon: (@Composable () -> Unit)? = null) {
    val src = remember { MutableInteractionSource() }
    val hovered by src.collectIsHoveredAsState()
    Row(modifier.widthIn(min = 160.dp).padding(horizontal = 4.dp).clip(RoundedCornerShape(3.dp)).background(if (hovered) C.hover else Color.Transparent)
        .hoverable(src).clickable(src, indication = null, enabled = enabled, onClick = onClick).padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (leadingIcon != null) { Box(Modifier.size(16.dp)) { leadingIcon() }; Spacer(Modifier.width(8.dp)) }
        ProvideTextStyle(TextStyle(fontSize = 13.sp, fontFamily = UiFont, color = if (enabled) C.text else C.disabled)) { text() }
    }
}

/** Combo box with drop-down list. */
@Composable
fun <T> WinCombo(shown: String, items: List<T>, text: (T) -> String, onPick: (T) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(3.dp)
    Box(modifier) {
        Row(Modifier.fillMaxWidth().heightIn(min = 28.dp).clip(shape).background(C.button).border(1.dp, C.borderStrong.copy(alpha = 0.7f), shape)
            .clickable { open = true }.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(shown, fontSize = 13.sp, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text("⌄", fontSize = 13.sp, color = C.muted)
        }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            if (items.isEmpty()) DropdownMenuItem(text = { Text("(none)") }, onClick = { open = false })
            items.forEach { i -> DropdownMenuItem(text = { Text(text(i)) }, onClick = { open = false; onPick(i) }) }
        }
    }
}

/**
 * Native Windows dialog window. Same parameters as Material's AlertDialog, so all dialogs in the app
 * open as real modal windows with a title bar.
 */
@Composable
fun AlertDialog(
    onDismissRequest: () -> Unit, confirmButton: @Composable () -> Unit, modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null, title: (@Composable () -> Unit)? = null, text: (@Composable () -> Unit)? = null,
    windowTitle: String = "SysAdmin Pro", width: Int = 440, height: Int = 320,
) {
    // Explicit size; Compose Desktop's DialogWindow can crash on Windows when opened with Dp.Unspecified.
    val icon = remember { runCatching { androidx.compose.ui.res.loadImageBitmap(Thread.currentThread().contextClassLoader.getResourceAsStream("icon.png")!!) }.getOrNull() }
    DialogWindow(
        onCloseRequest = onDismissRequest, title = windowTitle, resizable = true,
        state = rememberDialogState(size = DpSize(width.dp, height.dp)),
        icon = icon?.let { androidx.compose.ui.graphics.painter.BitmapPainter(it) },
        onPreviewKeyEvent = { e -> if (e.type == KeyEventType.KeyDown && e.key == Key.Escape) { onDismissRequest(); true } else false },
    ) {
        Column(Modifier.fillMaxSize().background(C.bg)) {
            Column(Modifier.weight(1f).fillMaxWidth().background(C.panel).padding(horizontal = 20.dp, vertical = 16.dp)) {
                if (title != null) {
                    ProvideTextStyle(TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, fontFamily = UiFont, color = C.text)) { title() }
                    Spacer(Modifier.height(10.dp))
                }
                if (text != null) ProvideTextStyle(TextStyle(fontSize = 13.sp, fontFamily = UiFont, color = C.text)) { text() }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(C.border))
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                dismissButton?.invoke()
                confirmButton()
            }
        }
    }
}

/** Tree/list row with hover and selection highlight. */
@Composable
fun ListRow(selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit = {}, onDoubleClick: (() -> Unit)? = null, content: @Composable RowScope.() -> Unit) {
    val src = remember { MutableInteractionSource() }
    val hovered by src.collectIsHoveredAsState()
    Row(
        modifier.fillMaxWidth().background(if (selected) C.selected else if (hovered) C.hover else Color.Transparent)
            .hoverable(src).combinedClickable(interactionSource = src, indication = null, onClick = onClick, onDoubleClick = onDoubleClick)
            .padding(horizontal = 6.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically, content = content,
    )
}
