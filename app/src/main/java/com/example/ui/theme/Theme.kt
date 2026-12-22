package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val ToneCamDarkColorScheme =
  darkColorScheme(
    primary = CameraAmber,
    onPrimary = CameraBlack,
    secondary = CameraCoolCyan,
    onSecondary = CameraBlack,
    background = CameraBlack,
    onBackground = CameraTextPrimary,
    surface = CameraSurface,
    onSurface = CameraTextPrimary,
    surfaceVariant = CameraSurfaceElevated,
    onSurfaceVariant = CameraTextSecondary,
    outline = CameraGlassBorder,
    error = CameraDanger,
  )

@Composable
fun ToneCamTheme(content: @Composable () -> Unit) {
  MaterialTheme(
    colorScheme = ToneCamDarkColorScheme,
    typography = ToneCamTypography,
    content = content,
  )
}
