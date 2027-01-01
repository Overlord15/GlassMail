package com.glassmail

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.LayerBackdrop
import kotlin.math.roundToInt

private val REST = 56.dp     // where the list waits while refreshing
private val TRIGGER = 64.dp  // how far the list must stretch before release refreshes

class Pull {
    var drag by mutableFloatStateOf(0f)   // raw finger distance
    var offset by mutableFloatStateOf(0f) // how far the list is drawn down
    var top by mutableFloatStateOf(0f)    // top of the list on screen
}

/** Starts only when the finger goes down while the list is at its very top. */
@Composable
fun Modifier.pullGesture(pull: Pull, list: LazyListState, refreshing: Boolean, onRefresh: () -> Unit): Modifier {
    val density = LocalDensity.current
    val rest = with(density) { REST.toPx() }
    val trigger = with(density) { TRIGGER.toPx() }
    val busy by rememberUpdatedState(refreshing)
    val refresh by rememberUpdatedState(onRefresh)
    val armed = remember { booleanArrayOf(false) }

    val target = if (pull.drag > 0f) pull.drag / 2 else if (refreshing) rest else 0f
    val animated = animateFloatAsState(target, if (pull.drag > 0f) snap<Float>() else spring<Float>(0.75f, 400f), label = "pull")
    LaunchedEffect(pull) { snapshotFlow { animated.value }.collect { pull.offset = it.coerceAtLeast(0f) } }

    val connection = remember(pull, trigger) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput || pull.drag <= 0f || available.y >= 0f) return Offset.Zero
                val used = maxOf(available.y, -pull.drag)
                pull.drag += used
                return Offset(0f, used)
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (!armed[0] || busy || source != NestedScrollSource.UserInput || available.y <= 0f) return Offset.Zero
                pull.drag = minOf(pull.drag + available.y, trigger * 3)
                return Offset(0f, available.y)
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (pull.drag <= 0f) return Velocity.Zero
                if (pull.drag / 2 >= trigger) refresh()
                pull.drag = 0f
                return available
            }
        }
    }
    return onGloballyPositioned { pull.top = it.positionInRoot().y }
        .nestedScroll(connection)
        .pointerInput(list) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                armed[0] = !list.canScrollBackward
            }
        }
}

/** A glass bead that follows the stretch. It lives in the page overlay so it can sample the mail behind it. */
@Composable
fun BoxScope.PullIndicator(b: LayerBackdrop, pull: Pull, refreshing: Boolean) {
    val visible by remember(pull) { derivedStateOf { pull.offset > 1f } }
    if (!visible) return
    val rest = with(LocalDensity.current) { REST.toPx() }
    val spin = if (refreshing) {
        rememberInfiniteTransition(label = "spin").animateFloat(0f, 360f, infiniteRepeatable(tween(800, easing = LinearEasing)), label = "angle")
    } else null
    val ink = if (refreshing) Color(0xFF0A7AFF) else Color(0xFF8A8A8E)
    Box(
        Modifier.align(Alignment.TopCenter)
            .offset { IntOffset(0, (pull.top + pull.offset - 48.dp.toPx()).roundToInt()) }
            .graphicsLayer { alpha = (pull.offset / rest).coerceIn(0f, 1f) }
            .size(40.dp).liquidGlass(b),
        Alignment.Center,
    ) {
        Canvas(Modifier.size(18.dp)) {
            val start = spin?.value ?: (pull.offset * 2)
            val sweep = if (refreshing) 270f else 300f * (pull.offset / rest).coerceIn(0f, 1f)
            drawArc(ink, start - 90f, sweep, false, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round))
        }
    }
}
