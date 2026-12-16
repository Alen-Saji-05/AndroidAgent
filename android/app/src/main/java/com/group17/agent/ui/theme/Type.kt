package com.group17.agent.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.font.FontWeight

// M3 type scale on the system font (no bundled fonts: keeps the APK small and
// respects the user's font and size settings). Only emphasis is adjusted.
private val Base = Typography()

val AgentTypography = Typography(
    displaySmall = Base.displaySmall.copy(fontWeight = FontWeight.Medium),
    headlineMedium = Base.headlineMedium.copy(fontWeight = FontWeight.Medium),
    headlineSmall = Base.headlineSmall.copy(fontWeight = FontWeight.Medium),
    titleLarge = Base.titleLarge.copy(fontWeight = FontWeight.Medium),
    titleMedium = Base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
    titleSmall = Base.titleSmall,
    bodyLarge = Base.bodyLarge,
    bodyMedium = Base.bodyMedium,
    bodySmall = Base.bodySmall,
    labelLarge = Base.labelLarge.copy(fontWeight = FontWeight.SemiBold),
    labelMedium = Base.labelMedium,
    labelSmall = Base.labelSmall,
)
