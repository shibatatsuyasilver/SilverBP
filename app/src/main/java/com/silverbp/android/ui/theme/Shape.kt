package com.silverbp.android.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

val HeroShape = RoundedCornerShape(AppSpacing.heroCorner)
val PillShape = RoundedCornerShape(percent = 50)
val FabShape = RoundedCornerShape(17.dp)

val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(12.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(AppSpacing.cardCorner),
    large = RoundedCornerShape(AppSpacing.cardCorner),
    extraLarge = HeroShape,
)
