package com.signalscout.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

@Composable
fun ScoutTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = lightColorScheme(
            primary = Color(0xFF214FB2), secondary = Color(0xFF00796E),
            background = Color(0xFFF5F8FC), surface = Color(0xFFFFFFFF),
            onBackground = Color(0xFF172943), onSurface = Color(0xFF172943),
            primaryContainer = Color(0xFFDFEAFF), secondaryContainer = Color(0xFFD5F3EE),
        ),
        content = content,
    )
}
