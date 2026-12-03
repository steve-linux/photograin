// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import io.github.steve_linux.photograin.R
import io.github.steve_linux.photograin.data.ThemeMode

/** Neutral gray behind photos, so colors are judged against a non-tinted background. */
val PhotoBackgroundDark = Color.Black
val PhotoBackgroundLight = Color(0xFFE6E6E6)

/**
 * One look for the whole app, like a professional photo editor: neutral grays that do not tint
 * how a photo is judged, and a single blue accent for what is selected or changing. The
 * library sits on a near-black gray; the editor, below, on black around the photo.
 */
@Composable
fun PhotograinTheme(mode: ThemeMode = ThemeMode.SYSTEM, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    MaterialTheme(
        colorScheme = if (dark) LibraryDarkColors else WorkspaceLightColors,
        typography = WorkspaceTypography,
        content = content,
    )
}

/** Accent blue: what is selected, active or being changed. */
private val AccentDark = Color(0xFF3D8FEB)
private val AccentLight = Color(0xFF1468D0)

private val WorkspaceDarkColors = darkColorScheme(
    primary = AccentDark,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF1B3A5E),
    onPrimaryContainer = Color(0xFFD6E7FF),
    secondary = Color(0xFFB8C4D0),
    onSecondary = Color(0xFF1C2630),
    secondaryContainer = Color(0xFF34393F),
    onSecondaryContainer = Color(0xFFEDF2F7),
    tertiary = AccentDark,
    background = Color.Black,
    surface = Color(0xFF202020),
    surfaceContainer = Color(0xFF252525),
    surfaceVariant = Color(0xFF303030),
    onSurface = Color(0xFFF2F2F2),
    onSurfaceVariant = Color(0xFFC6C6C6),
    outline = Color(0xFF8A8A8A),
    outlineVariant = Color(0xFF3B3B3B),
    surfaceContainerLow = Color(0xFF1C1C1C),
    surfaceContainerHigh = Color(0xFF2C2C2C),
    surfaceContainerHighest = Color(0xFF353535),
    surfaceContainerLowest = Color(0xFF111111),
    inverseSurface = Color(0xFFE8E8E8),
    inverseOnSurface = Color(0xFF1E1E1E),
    surfaceTint = Color.Transparent,
)

/** The library and settings: same grays, a near-black page instead of the editor's black. */
private val LibraryDarkColors = WorkspaceDarkColors.copy(
    background = Color(0xFF141414),
    onBackground = Color(0xFFF2F2F2),
    surface = Color(0xFF1A1A1A),
)

private val WorkspaceLightColors = lightColorScheme(
    primary = AccentLight,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD6E6FB),
    onPrimaryContainer = Color(0xFF0A2E57),
    secondary = Color(0xFF4F5B66),
    tertiary = AccentLight,
    surfaceTint = Color.Transparent,
    secondaryContainer = Color(0xFFDCE5ED),
    onSecondaryContainer = Color(0xFF233442),
    background = Color(0xFFF5F5F5),
    surface = Color(0xFFFAFAFA),
    surfaceContainer = Color(0xFFECECEC),
    surfaceVariant = Color(0xFFE1E1E1),
    onSurface = Color(0xFF1C1C1C),
    onSurfaceVariant = Color(0xFF474747),
    outlineVariant = Color(0xFFD1D1D1),
)

private val WorkspaceFont = FontFamily(
    Font(R.font.source_sans_regular, FontWeight.Normal),
    Font(R.font.source_sans_semibold, FontWeight.SemiBold),
)

private val WorkspaceTypography = Typography().run {
    copy(
        headlineSmall = headlineSmall.copy(fontFamily = WorkspaceFont, fontWeight = FontWeight.SemiBold),
        titleLarge = titleLarge.copy(fontFamily = WorkspaceFont, fontWeight = FontWeight.SemiBold),
        titleMedium = titleMedium.copy(fontFamily = WorkspaceFont, fontWeight = FontWeight.SemiBold),
        titleSmall = titleSmall.copy(fontFamily = WorkspaceFont, fontWeight = FontWeight.SemiBold),
        bodyLarge = bodyLarge.copy(fontFamily = WorkspaceFont),
        bodyMedium = bodyMedium.copy(fontFamily = WorkspaceFont),
        bodySmall = bodySmall.copy(fontFamily = WorkspaceFont),
        labelLarge = labelLarge.copy(fontFamily = WorkspaceFont, fontWeight = FontWeight.Normal, letterSpacing = 0.sp),
        labelMedium = labelMedium.copy(fontFamily = WorkspaceFont, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
        labelSmall = labelSmall.copy(fontFamily = WorkspaceFont, fontWeight = FontWeight.Normal, letterSpacing = 0.sp),
    )
}

@Composable
internal fun PhotoWorkspaceTheme(content: @Composable () -> Unit) {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    MaterialTheme(
        colorScheme = if (dark) WorkspaceDarkColors else WorkspaceLightColors,
        typography = WorkspaceTypography,
        content = content,
    )
}
