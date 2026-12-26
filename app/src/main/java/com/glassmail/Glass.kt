package com.glassmail

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.shadow.Shadow as BackdropShadow

/** Shared so the shape is not rebuilt on every recomposition. */
private val Capsule = RoundedCornerShape(50)

/** Live glass (Kyant Backdrop), for controls with scrolling content behind them. */
@Composable
fun Modifier.liquidGlass(backdrop: Backdrop, corner: Dp? = null, frost: Float? = null, color: Color? = null): Modifier {
    val tint = color?.copy(alpha = 0.18f) ?: if (isSystemInDarkTheme()) Color.Black.copy(alpha = frost ?: 0.22f) else Color.White.copy(alpha = frost ?: 0.28f)
    val outline = if (corner == null) Capsule else RoundedCornerShape(corner)
    return drawBackdrop(
        backdrop = backdrop,
        shape = { outline },
        effects = {
            vibrancy()
            blur((if (corner == null) 8.dp else 20.dp).toPx()) // menus are frostier so text stays readable
            lens(12.dp.toPx(), 24.dp.toPx())   // curved edge refraction (Android 13+)
        },
        highlight = null,                      // no bright border
        shadow = { BackdropShadow(radius = 24.dp, color = Color.Black.copy(alpha = 0.14f)) },
        onDrawSurface = { drawRect(tint) },
    ).clip(outline).glassRim(corner)
}

/** Soft shadow with no white fill, so no pale fringe around the edge. */
fun Modifier.softShadow(shape: Shape, blur: Dp = 24.dp) = dropShadow(
    shape, Shadow(radius = blur, color = Color.Black.copy(alpha = 0.14f), offset = DpOffset(0.dp, blur / 5)),
)

/** Curved-glass edge: faint overlapping strokes that fade inward, so there is no visible border line. */
fun Modifier.glassRim(corner: Dp? = null) = drawWithCache {
    val r = corner?.toPx() ?: (size.minDimension / 2f)
    val shade = Brush.verticalGradient(
        listOf(Color.White.copy(alpha = 0.035f), Color.White.copy(alpha = 0.01f), Color.White.copy(alpha = 0.02f)),
    )
    val widths = floatArrayOf(10.dp.toPx(), 7.dp.toPx(), 4.dp.toPx(), 2.dp.toPx())
    onDrawWithContent {
        drawContent()
        // Drawn centred on the edge; the caller's clip keeps only the inner half.
        widths.forEach {
            drawRoundRect(shade, cornerRadius = CornerRadius(r), style = Stroke(it))
        }
    }
}

/** Glass look for buttons inside the content, which cannot sample their own backdrop. */
fun Modifier.glassFill(color: Color, corner: Dp? = null): Modifier {
    val shape = if (corner == null) Capsule else RoundedCornerShape(corner)
    return softShadow(shape, 12.dp)
        .clip(shape)
        .background(color)
        .glassRim(corner)
}