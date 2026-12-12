package com.happycoding.termux.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalRetained
import androidx.compose.ui.platform.configuration.isScreenNight
import com.happycoding.termux.R

@Composable
fun Theme(content: @Composable () -> Unit) {
    val isDark = LocalContext.current.resources.configuration.isScreenNight
    val colorScheme = if (isDark) {
        darkColorScheme(
            primary = Color(0xFF4CAF50),
            secondary = Color(0xFF2196F3),
            surface = Color(0xFF1E1E1E),
            background = Color(0xFF121212),
            onSurface = Color(0xFFFFFFFF),
            onBackground = Color(0xFFFFFFFF),
        )
    } else {
        lightColorScheme(
            primary = Color(0xFF4CAF50),
            secondary = Color(0xFF2196F3),
            surface = Color(0xFFFFFFFF),
            background = Color(0xFFFFFFFF),
            onSurface = Color(0xFF1E1E1E),
            onBackground = Color(0xFF121212),
        )
    }
    MaterialTheme(
        colorScheme = colorScheme,
        typography = MaterialTheme.typography,
        content = content
    )
}