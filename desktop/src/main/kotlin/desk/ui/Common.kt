package desk.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sysadminpro.mobile.core.db.Severity
import kotlinx.coroutines.flow.MutableStateFlow

object C {
    val bg = Color(0xFF0B1220)
    val surface = Color(0xFF0F172A)
    val card = Color(0xFF16213A)
    val border = Color(0xFF263552)
    val primary = Color(0xFF22D3EE)
    val text = Color(0xFFE2E8F0)
    val muted = Color(0xFF94A3B8)
    val ok = Color(0xFF22C55E)
    val warn = Color(0xFFF59E0B)
    val bad = Color(0xFFEF4444)
    val info = Color(0xFF60A5FA)
}

private val Dark = darkColorScheme(
    primary = C.primary, onPrimary = Color(0xFF00232B), secondary = Color(0xFF818CF8), onSecondary = Color.White,
    background = C.bg, onBackground = C.text, surface = C.surface, onSurface = C.text,
    surfaceVariant = C.card, onSurfaceVariant = C.muted, outline = C.border, error = C.bad,
    primaryContainer = Color(0xFF0E3A47), onPrimaryContainer = Color(0xFFCFFAFE),
    secondaryContainer = Color(0xFF1E2A4A), onSecondaryContainer = C.text,
)
private val Light = lightColorScheme(
    primary = Color(0xFF0891B2), onPrimary = Color.White, background = Color(0xFFF1F5F9), surface = Color.White,
    surfaceVariant = Color(0xFFF8FAFC), onSurfaceVariant = Color(0xFF475569), outline = Color(0xFFCBD5E1),
    primaryContainer = Color(0xFFCFFAFE), onPrimaryContainer = Color(0xFF164E63),
)

@Composable
fun AppTheme(dark: Boolean, content: @Composable () -> Unit) = MaterialTheme(colorScheme = if (dark) Dark else Light, content = content)

/** Short messages shown at the bottom of the window. */
object Toasts {
    val message = MutableStateFlow<String?>(null)
    fun show(s: String) { message.value = s }
}

@Composable
fun Page(title: String, subtitle: String? = null, actions: @Composable RowScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().padding(horizontal = 22.dp, vertical = 18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                if (subtitle != null) Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = actions)
        }
        Spacer(Modifier.height(14.dp))
        content()
    }
}

@Composable
fun Panel(modifier: Modifier = Modifier, title: String? = null, trailing: @Composable RowScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier, shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)) {
        Column(Modifier.padding(14.dp)) {
            if (title != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    trailing()
                }
                Spacer(Modifier.height(10.dp))
            }
            content()
        }
    }
}

@Composable
fun Field(
    value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier.fillMaxWidth(),
    password: Boolean = false, singleLine: Boolean = true, minLines: Int = 1, placeholder: String? = null, enabled: Boolean = true,
) {
    OutlinedTextField(
        value = value, onValueChange = onChange, label = { Text(label) }, modifier = modifier, singleLine = singleLine,
        minLines = if (singleLine) 1 else minLines, enabled = enabled,
        placeholder = placeholder?.let { { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) } },
        visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
    )
}

@Composable
fun IntField(value: Int, onChange: (Int) -> Unit, label: String, modifier: Modifier = Modifier.fillMaxWidth()) {
    var text by remember(value) { mutableStateOf(value.toString()) }
    OutlinedTextField(text, { t -> text = t.filter { it.isDigit() }.take(6); text.toIntOrNull()?.let(onChange) },
        label = { Text(label) }, modifier = modifier, singleLine = true)
}

@Composable
fun KV(rows: List<Pair<String, String>>, keyWidth: Int = 200, mono: Boolean = false) {
    SelectionContainer {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            rows.forEach { (k, v) ->
                Row {
                    Text(k, Modifier.width(keyWidth.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                    Text(v, fontSize = 13.sp, fontFamily = if (mono) FontFamily.Monospace else null)
                }
            }
        }
    }
}

@Composable
fun ErrorText(msg: String?) {
    if (msg != null) Text(msg, color = MaterialTheme.colorScheme.error, fontSize = 13.sp, modifier = Modifier.padding(vertical = 4.dp))
}

@Composable
fun Dot(color: Color, size: Int = 9) = Box(Modifier.size(size.dp).clip(CircleShape).background(color))

@Composable
fun Choice(options: List<String>, selected: String, onSelect: (String) -> Unit, labels: (String) -> String = { it }) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { o -> FilterChip(selected = o == selected, onClick = { onSelect(o) }, label = { Text(labels(o), maxLines = 1, softWrap = false) }) }
    }
}

@Composable
fun Toggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit, hint: String? = null) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Column(Modifier.weight(1f)) {
            Text(label)
            if (hint != null) Text(hint, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked, onChange)
    }
}

@Composable
fun Badge(text: String, color: Color) {
    Box(Modifier.clip(RoundedCornerShape(6.dp)).background(color.copy(alpha = 0.18f)).padding(horizontal = 7.dp, vertical = 2.dp)) {
        Text(text, color = color, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun Empty(text: String) {
    Box(Modifier.fillMaxWidth().padding(30.dp), contentAlignment = Alignment.Center) {
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Single-choice dropdown. */
@Composable
fun <T> Picker(label: String, items: List<T>, selected: T?, text: (T) -> String, onPick: (T) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
            Text(if (selected == null) label.ifEmpty { "Choose…" } else if (label.isEmpty()) text(selected) else "$label: ${text(selected)}",
                maxLines = 1, softWrap = false, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text("▾")
        }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            if (items.isEmpty()) DropdownMenuItem(text = { Text("Nothing to choose") }, onClick = { open = false })
            items.forEach { i -> DropdownMenuItem(text = { Text(text(i)) }, onClick = { open = false; onPick(i) }) }
        }
    }
}

fun sevColor(s: String): Color = when (s) {
    Severity.CRITICAL -> Color(0xFFB91C1C); Severity.HIGH -> C.bad; Severity.MEDIUM -> C.warn; Severity.LOW -> C.info; else -> C.muted
}

fun statusColor(s: String): Color = when (s) { "ONLINE", "SUCCESS" -> C.ok; "OFFLINE", "FAILURE" -> C.bad; else -> C.muted }

/** Copies text to the Windows clipboard. */
fun copyText(s: String) {
    try { java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(java.awt.datatransfer.StringSelection(s), null) } catch (_: Exception) {}
}

fun clipboardText(): String? = try {
    java.awt.Toolkit.getDefaultToolkit().systemClipboard.getData(java.awt.datatransfer.DataFlavor.stringFlavor) as? String
} catch (_: Exception) { null }

/** Native file chooser. */
fun chooseFile(title: String, save: Boolean = false, defaultName: String = "", multiple: Boolean = false): List<java.io.File> {
    val d = java.awt.FileDialog(null as java.awt.Frame?, title, if (save) java.awt.FileDialog.SAVE else java.awt.FileDialog.LOAD)
    if (defaultName.isNotEmpty()) d.file = defaultName
    d.isMultipleMode = multiple && !save
    d.isVisible = true
    return if (save) listOfNotNull(d.file?.let { java.io.File(d.directory, it) }) else d.files.toList()
}

fun chooseFolder(title: String): java.io.File? {
    val ch = javax.swing.JFileChooser().apply { dialogTitle = title; fileSelectionMode = javax.swing.JFileChooser.DIRECTORIES_ONLY }
    return if (ch.showOpenDialog(null) == javax.swing.JFileChooser.APPROVE_OPTION) ch.selectedFile else null
}
