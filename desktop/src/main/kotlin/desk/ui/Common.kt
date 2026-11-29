package desk.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sysadminpro.mobile.core.db.Severity
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

/** Windows 10/11 style palette (light by default, like classic Windows tools). */
object C {
    @Volatile var dark = false
    private fun p(light: Long, dark: Long) = Color(if (this.dark) dark else light)
    val bg get() = p(0xFFF0F0F0, 0xFF1F1F1F)
    val panel get() = p(0xFFFFFFFF, 0xFF2B2B2B)
    val toolbar get() = p(0xFFF7F7F7, 0xFF262626)
    val sidebar get() = p(0xFFFAFAFA, 0xFF242424)
    val border get() = p(0xFFD4D4D4, 0xFF3D3D3D)
    val borderStrong get() = p(0xFFADADAD, 0xFF5A5A5A)
    val text get() = p(0xFF1B1B1B, 0xFFEDEDED)
    val muted get() = p(0xFF5E5E5E, 0xFFA8A8A8)
    val disabled get() = p(0xFFA0A0A0, 0xFF6A6A6A)
    val primary get() = p(0xFF0067C0, 0xFF4CC2FF)
    val primaryHover get() = p(0xFF1975C5, 0xFF47B1E8)
    val onPrimary get() = p(0xFFFFFFFF, 0xFF00111E)
    val button get() = p(0xFFFDFDFD, 0xFF373737)
    val hover get() = p(0xFFE5F1FB, 0xFF33404C)
    val pressed get() = p(0xFFCCE4F7, 0xFF2A4A63)
    val selected get() = p(0xFFCCE8FF, 0xFF0F3A5E)
    val tab get() = p(0xFFE4E4E4, 0xFF2A2A2A)
    val ok = Color(0xFF16A34A)
    val warn = Color(0xFFD97706)
    val bad = Color(0xFFDC2626)
    val info = Color(0xFF2563EB)
    val card get() = panel
    val surface get() = panel
}

private fun segoe(): FontFamily {
    val dir = File(System.getenv("WINDIR") ?: "C:\\Windows", "Fonts")
    return try {
        val fonts = listOfNotNull(
            File(dir, "segoeui.ttf").takeIf { it.exists() }?.let { androidx.compose.ui.text.platform.Font(it, FontWeight.Normal) },
            File(dir, "seguisb.ttf").takeIf { it.exists() }?.let { androidx.compose.ui.text.platform.Font(it, FontWeight.SemiBold) },
            File(dir, "segoeuib.ttf").takeIf { it.exists() }?.let { androidx.compose.ui.text.platform.Font(it, FontWeight.Bold) },
        )
        if (fonts.isEmpty()) FontFamily.Default else FontFamily(fonts)
    } catch (_: Throwable) { FontFamily.Default }
}

val UiFont: FontFamily by lazy { segoe() }

@Composable
fun AppTheme(dark: Boolean, content: @Composable () -> Unit) {
    C.dark = dark
    val scheme = if (dark) darkColorScheme(
        primary = C.primary, onPrimary = C.onPrimary, background = C.bg, onBackground = C.text, surface = C.panel, onSurface = C.text,
        surfaceVariant = C.panel, onSurfaceVariant = C.muted, outline = C.border, primaryContainer = C.selected, onPrimaryContainer = C.text,
        surfaceContainer = C.panel, surfaceContainerHigh = C.panel, error = C.bad,
    ) else lightColorScheme(
        primary = C.primary, onPrimary = C.onPrimary, background = C.bg, onBackground = C.text, surface = C.panel, onSurface = C.text,
        surfaceVariant = C.panel, onSurfaceVariant = C.muted, outline = C.border, primaryContainer = C.selected, onPrimaryContainer = C.text,
        surfaceContainer = C.panel, surfaceContainerHigh = C.panel, error = C.bad,
    )
    val f = UiFont
    val base = TextStyle(fontFamily = f, fontSize = 13.sp)
    val d = Typography()
    val t = Typography(
        displayLarge = d.displayLarge.copy(fontFamily = f), displayMedium = d.displayMedium.copy(fontFamily = f), displaySmall = d.displaySmall.copy(fontFamily = f),
        headlineLarge = d.headlineLarge.copy(fontFamily = f), headlineMedium = d.headlineMedium.copy(fontFamily = f), headlineSmall = d.headlineSmall.copy(fontFamily = f, fontSize = 18.sp),
        titleLarge = d.titleLarge.copy(fontFamily = f, fontSize = 16.sp), titleMedium = d.titleMedium.copy(fontFamily = f, fontSize = 14.sp), titleSmall = d.titleSmall.copy(fontFamily = f, fontSize = 13.sp),
        bodyLarge = base, bodyMedium = base, bodySmall = base.copy(fontSize = 12.sp),
        labelLarge = base, labelMedium = base.copy(fontSize = 12.sp), labelSmall = base.copy(fontSize = 11.sp),
    )
    MaterialTheme(colorScheme = scheme, typography = t, shapes = androidx.compose.material3.Shapes(
        extraSmall = RoundedCornerShape(3.dp), small = RoundedCornerShape(4.dp), medium = RoundedCornerShape(4.dp),
        large = RoundedCornerShape(6.dp), extraLarge = RoundedCornerShape(6.dp)), content = content)
}

/** Short messages shown at the bottom of the window. */
object Toasts {
    val message = MutableStateFlow<String?>(null)
    fun show(s: String) { message.value = s }
}

/** Tool tab layout: compact header like a Windows tool window. */
@Composable
fun Page(title: String, subtitle: String? = null, actions: @Composable RowScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().background(C.bg).padding(horizontal = 14.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                if (subtitle != null) Text(subtitle, color = C.muted, fontSize = 12.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically, content = actions)
        }
        Spacer(Modifier.height(10.dp))
        content()
    }
}

/** Group box: white panel with a thin border and a caption. */
@Composable
fun Panel(modifier: Modifier = Modifier, title: String? = null, trailing: @Composable RowScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.clip(RoundedCornerShape(4.dp)).background(C.panel).border(1.dp, C.border, RoundedCornerShape(4.dp)).padding(10.dp)) {
        if (title != null) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 26.dp)) {
                Text(title, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, modifier = Modifier.weight(1f))
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically, content = trailing)
            }
            Spacer(Modifier.height(6.dp))
        }
        content()
    }
}

@Composable
fun Field(
    value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier.fillMaxWidth(),
    password: Boolean = false, singleLine: Boolean = true, minLines: Int = 1, placeholder: String? = null, enabled: Boolean = true,
) {
    Column(modifier) {
        if (label.isNotEmpty()) Text(label, fontSize = 12.sp, color = C.muted, maxLines = 1, modifier = Modifier.padding(bottom = 2.dp))
        WinTextField(value, onChange, Modifier.fillMaxWidth(), placeholder = placeholder, password = password, singleLine = singleLine,
            minLines = minLines, enabled = enabled)
    }
}

@Composable
fun IntField(value: Int, onChange: (Int) -> Unit, label: String, modifier: Modifier = Modifier.fillMaxWidth()) {
    var text by remember(value) { mutableStateOf(value.toString()) }
    Field(text, { t -> text = t.filter { it.isDigit() }.take(6); text.toIntOrNull()?.let(onChange) }, label, modifier)
}

@Composable
fun KV(rows: List<Pair<String, String>>, keyWidth: Int = 200, mono: Boolean = false) {
    SelectionContainer {
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            rows.forEach { (k, v) ->
                Row {
                    Text(k, Modifier.width(keyWidth.dp), color = C.muted, fontSize = 12.sp)
                    Text(v, fontSize = 12.sp, fontFamily = if (mono) FontFamily.Monospace else null)
                }
            }
        }
    }
}

@Composable
fun ErrorText(msg: String?) {
    if (msg != null) Text(msg, color = C.bad, fontSize = 12.sp, modifier = Modifier.padding(vertical = 3.dp))
}

@Composable
fun Dot(color: Color, size: Int = 8) = Box(Modifier.size(size.dp).clip(CircleShape).background(color))

/** Segmented toggle buttons (single choice). */
@Composable
fun Choice(options: List<String>, selected: String, onSelect: (String) -> Unit, labels: (String) -> String = { it }) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        options.forEach { o -> FilterChip(selected = o == selected, onClick = { onSelect(o) }, label = { Text(labels(o), maxLines = 1, softWrap = false) }) }
    }
}

/** Checkbox with label (Windows dialogs use checkboxes rather than switches). */
@Composable
fun Toggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit, hint: String? = null) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        WinCheck(checked, onChange)
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 13.sp)
            if (hint != null) Text(hint, fontSize = 11.sp, color = C.muted)
        }
    }
}

@Composable
fun Badge(text: String, color: Color) {
    Box(Modifier.clip(RoundedCornerShape(3.dp)).background(color.copy(alpha = 0.14f)).padding(horizontal = 6.dp, vertical = 1.dp)) {
        Text(text, color = color, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
    }
}

@Composable
fun Empty(text: String) {
    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { Text(text, color = C.muted) }
}

/** Combo box. */
@Composable
fun <T> Picker(label: String, items: List<T>, selected: T?, text: (T) -> String, onPick: (T) -> Unit, modifier: Modifier = Modifier) {
    WinCombo(if (selected == null) label.ifEmpty { "Choose…" } else if (label.isEmpty()) text(selected) else "$label: ${text(selected)}", items, text, onPick, modifier)
}

fun sevColor(s: String): Color = when (s) {
    Severity.CRITICAL -> Color(0xFFB91C1C); Severity.HIGH -> C.bad; Severity.MEDIUM -> C.warn; Severity.LOW -> C.info; else -> C.muted
}

fun statusColor(s: String): Color = when (s) { "ONLINE", "SUCCESS" -> C.ok; "OFFLINE", "FAILURE" -> C.bad; else -> Color(0xFF9CA3AF) }

fun copyText(s: String) {
    try { java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(java.awt.datatransfer.StringSelection(s), null) } catch (_: Exception) {}
}

fun clipboardText(): String? = try {
    java.awt.Toolkit.getDefaultToolkit().systemClipboard.getData(java.awt.datatransfer.DataFlavor.stringFlavor) as? String
} catch (_: Exception) { null }

/** Native file chooser. */
fun chooseFile(title: String, save: Boolean = false, defaultName: String = "", multiple: Boolean = false): List<File> {
    val d = java.awt.FileDialog(null as java.awt.Frame?, title, if (save) java.awt.FileDialog.SAVE else java.awt.FileDialog.LOAD)
    if (defaultName.isNotEmpty()) d.file = defaultName
    d.isMultipleMode = multiple && !save
    d.isVisible = true
    return if (save) listOfNotNull(d.file?.let { File(d.directory, it) }) else d.files.toList()
}

fun chooseFolder(title: String, start: File? = null): File? {
    val ch = javax.swing.JFileChooser(start).apply { dialogTitle = title; fileSelectionMode = javax.swing.JFileChooser.DIRECTORIES_ONLY }
    return if (ch.showOpenDialog(null) == javax.swing.JFileChooser.APPROVE_OPTION) ch.selectedFile else null
}

/** Text field with a single-pixel border (Windows edit control). */
@Composable
fun WinTextField(
    value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, placeholder: String? = null, password: Boolean = false,
    singleLine: Boolean = true, minLines: Int = 1, enabled: Boolean = true, leading: (@Composable () -> Unit)? = null, mono: Boolean = false,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(3.dp)
    androidx.compose.foundation.text.BasicTextField(
        value = value, onValueChange = onChange, enabled = enabled, singleLine = singleLine, minLines = if (singleLine) 1 else minLines,
        visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
        textStyle = TextStyle(fontFamily = if (mono) FontFamily.Monospace else UiFont, fontSize = 13.sp, color = if (enabled) C.text else C.disabled),
        cursorBrush = androidx.compose.ui.graphics.SolidColor(C.text),
        modifier = modifier.onFocusChanged { focused = it.isFocused },
        decorationBox = { inner ->
            Row(Modifier.clip(shape).background(if (enabled) C.panel else C.bg)
                .border(1.dp, if (focused) C.primary else C.borderStrong.copy(alpha = 0.7f), shape)
                .heightIn(min = 28.dp).padding(horizontal = 7.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                if (leading != null) { leading(); Spacer(Modifier.width(6.dp)) }
                Box(Modifier.weight(1f)) {
                    if (value.isEmpty() && placeholder != null) Text(placeholder, color = C.disabled, fontSize = 13.sp, maxLines = 1)
                    inner()
                }
            }
        },
    )
}
