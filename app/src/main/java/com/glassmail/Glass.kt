package com.glassmail

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.glass.GlassStyle
import dev.chrisbanes.haze.glass.hazeGlass

/** Live Haze glass, for controls with scrolling content behind them. */
@Composable
fun Modifier.liquidGlass(state: HazeState): Modifier {
    val style = remember { GlassStyle.regular.then { shape(RoundedCornerShape(50)) } }
    return softShadow().hazeGlass(input = HazeInput.Sources(state), style = style).clip(RoundedCornerShape(50))
}

/** Feathered shadow drawn only outside the shape. corner = null means a capsule. */
fun Modifier.softShadow(blur: Dp = 24.dp, corner: Dp? = null) = drawWithCache {
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        setShadowLayer(blur.toPx(), 0f, blur.toPx() / 5f, 0x1F000000)
    }
    val r = corner?.toPx() ?: (size.minDimension / 2f)
    val outline = Path().apply { addRoundRect(RoundRect(size.toRect(), CornerRadius(r))) }
    onDrawBehind {
        clipPath(outline, ClipOp.Difference) {
            drawIntoCanvas { it.nativeCanvas.drawRoundRect(0f, 0f, size.width, size.height, r, r, paint) }
        }
    }
}

/** Glass look for buttons inside the content, which cannot sample their own backdrop. */
fun Modifier.glassFill(color: Color, corner: Dp? = null): Modifier {
    val shape = if (corner == null) RoundedCornerShape(50) else RoundedCornerShape(corner)
    val sheen = if (color.luminance() < 0.1f) 0.12f else 0.45f
    return softShadow(12.dp, corner)
        .clip(shape)
        .background(color)
        .background(Brush.verticalGradient(listOf(Color.White.copy(alpha = sheen), Color.Transparent, Color.White.copy(alpha = sheen * 0.3f))))
        .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = sheen * 2), Color(0x12000000))), shape)
}