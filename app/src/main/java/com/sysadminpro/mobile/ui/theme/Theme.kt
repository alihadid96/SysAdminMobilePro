package com.sysadminpro.mobile.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val Cyan = Color(0xFF22D3EE)
val Lime = Color(0xFFA3E635)
val Critical = Color(0xFFE11D48)
val High = Color(0xFFF97316)
val Medium = Color(0xFFEAB308)
val Low = Color(0xFF3B82F6)
val InfoGray = Color(0xFF64748B)
val Online = Color(0xFF22C55E)
val Offline = Color(0xFFEF4444)

private val Dark = darkColorScheme(
    primary = Cyan, onPrimary = Color(0xFF00222A), primaryContainer = Color(0xFF0E3A47), onPrimaryContainer = Color(0xFFB8F3FF),
    secondary = Lime, onSecondary = Color(0xFF1A2600), secondaryContainer = Color(0xFF2B3A10), onSecondaryContainer = Color(0xFFDDF7A8),
    tertiary = Color(0xFFA78BFA), background = Color(0xFF0B1220), onBackground = Color(0xFFE2E8F0),
    surface = Color(0xFF0F172A), onSurface = Color(0xFFE2E8F0), surfaceVariant = Color(0xFF1E293B), onSurfaceVariant = Color(0xFF94A3B8),
    surfaceContainer = Color(0xFF131C2F), surfaceContainerHigh = Color(0xFF18233A), surfaceContainerLow = Color(0xFF0F182A),
    surfaceContainerHighest = Color(0xFF1E2A44), surfaceContainerLowest = Color(0xFF080D18),
    outline = Color(0xFF334155), outlineVariant = Color(0xFF1E293B), error = Color(0xFFF87171),
)

private val Light = lightColorScheme(
    primary = Color(0xFF0E7490), onPrimary = Color.White, primaryContainer = Color(0xFFCFFAFE), onPrimaryContainer = Color(0xFF083344),
    secondary = Color(0xFF4D7C0F), secondaryContainer = Color(0xFFECFCCB), tertiary = Color(0xFF7C3AED),
    background = Color(0xFFF8FAFC), surface = Color.White, surfaceVariant = Color(0xFFF1F5F9), onSurfaceVariant = Color(0xFF475569),
    outline = Color(0xFFCBD5E1),
)

private val AppTypography = Typography().let { t ->
    t.copy(
        headlineSmall = t.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
        titleLarge = t.titleLarge.copy(fontWeight = FontWeight.SemiBold),
        titleMedium = t.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        labelLarge = t.labelLarge.copy(fontWeight = FontWeight.Medium),
    )
}

val Mono = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp)

@Composable
fun SysAdminTheme(theme: String, content: @Composable () -> Unit) {
    val dark = when (theme) { "light" -> false; "system" -> isSystemInDarkTheme(); else -> true }
    MaterialTheme(
        colorScheme = if (dark) Dark else Light,
        typography = AppTypography,
        shapes = Shapes(small = RoundedCornerShape(10.dp), medium = RoundedCornerShape(16.dp), large = RoundedCornerShape(22.dp)),
        content = content,
    )
}

fun severityColor(s: String): Color = when (s.uppercase()) {
    "CRITICAL" -> Critical; "HIGH" -> High; "MEDIUM" -> Medium; "LOW" -> Low; else -> InfoGray
}
