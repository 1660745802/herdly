@file:Suppress("NOTHING_TO_INLINE")

package dev.herdwatch.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalViewConfiguration
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Gestures a phone terminal is expected to have, on a grid that has no room for the keys.
 *
 * Two of them, both taken from clients that have shipped them for years:
 *
 * - **Double tap = Tab.** Completion is the key a shell needs most and a phone keyboard never has
 *   it. Termius and Secure ShellFish both put Tab on a double tap; ours had no path to it at all.
 * - **Long press, then drag = arrow keys.** One arrow per [stepPx] travelled along the axis the
 *   drag locked onto. The axis locks once, deliberately: the page reflows under the finger (a
 *   pinned composer, a soft keyboard, a snapshot that grew), so positions drift on the other axis
 *   and an unlocked rule would send up/down arrows during a sideways drag.
 *
 * Long press is not consumed when [onLongPress] is null, so the platform's own text selection keeps
 * working there; when it is supplied, releasing without moving calls it, which is how the reader
 * still reaches the selection sheet.
 */
@Composable
fun Modifier.gridGestures(
    stepPx: Float,
    onDoubleTap: (() -> Unit)? = null,
    onArrow: ((String) -> Unit)? = null,
    onLongPress: (() -> Unit)? = null,
    /** A tap that is not the second of a pair: focus the IME bridge, the way the SSH grid does. */
    onTap: (() -> Unit)? = null,
): Modifier {
    val longPressTimeout = LocalViewConfiguration.current.longPressTimeoutMillis
    // Double taps need the previous one to compare with; keep it outside the gesture handler so it
    // survives between pointer sessions.
    val lastTap = remember { LastTap() }
    return composed {
        this.pointerInput(stepPx, longPressTimeout, onDoubleTap, onArrow, onLongPress, onTap) {
            awaitEachGesture {
                // Initial pass, not Main: the selection container inside the grid handles long
                // press in the Main pass and would start a text selection before we ever see the
                // finger move. Observing first is what lets a drag become arrows instead.
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val released = withTimeoutOrNull(longPressTimeout) {
                    var change = down
                    while (change.pressed) {
                        change = awaitPointerEvent(PointerEventPass.Initial)
                            .changes.firstOrNull { it.id == down.id }
                            ?: return@withTimeoutOrNull down
                    }
                    change
                }
                if (released == null && onLongPress != null && onArrow != null) {
                    // Finger is still down after the long-press timeout: this is the drag-to-arrow
                    // gesture. Its whole point is to move the cursor without a key row, so the
                    // events are consumed — otherwise the list would also scroll and the reader
                    // would jump somewhere unnoticed.
                    var axis: Char? = null
                    var sent = 0
                    var moved = false
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            if (!moved) onLongPress()
                            break
                        }
                        val drag = change.position - down.position
                        if (axis == null) axis = lockedAxis(drag.x, drag.y, stepPx)
                        val chosen = axis
                        if (chosen != null) {
                            val travelled = if (chosen == 'x') drag.x else drag.y
                            val wanted = arrowsFor(chosen, travelled, stepPx)
                            while (sent < wanted) {
                                onArrow(arrowFor(chosen, travelled))
                                sent++
                                moved = true
                            }
                        }
                        change.consume()
                    }
                } else if (released != null && (onDoubleTap != null || onTap != null)) {
                    val now = System.currentTimeMillis()
                    val delta = down.position - lastTap.position
                    if (onDoubleTap != null && isSecondTap(now, lastTap.at, delta.x, delta.y, stepPx)) {
                        lastTap.at = 0L
                        onDoubleTap()
                    } else {
                        lastTap.at = now
                        lastTap.position = down.position
                        onTap?.invoke()
                    }
                }
            }
        }
    }
}

/**
 * True when a tap completes a double tap: quick enough after the previous one, and close enough
 * that a finger aiming at a different cell is not mistaken for the pair. Pure so the timing rule
 * can be tested without a device.
 */
internal fun isSecondTap(nowMillis: Long, lastAtMillis: Long, dx: Float, dy: Float, stepPx: Float): Boolean =
    nowMillis - lastAtMillis <= DOUBLE_TAP_MS && sqrt(dx * dx + dy * dy) <= stepPx

/** Where the last tap landed, so the next one can be recognised as its pair. */
internal class LastTap {
    var at: Long = 0L
    var position: Offset = Offset.Zero
}

/**
 * The axis this drag owns, or null while it is still too short to tell.
 *
 * Locking early and never re-deciding is what keeps a sideways drag from emitting vertical arrows
 * when the page reflows and the finger's local position drifts.
 */
internal fun lockedAxis(dx: Float, dy: Float, step: Float): Char? {
    if (step <= 0f) return null
    val x = abs(dx)
    val y = abs(dy)
    if (maxOf(x, y) < step) return null
    return if (x >= y) 'x' else 'y'
}

/** How many arrows a travel of this size along [axis] deserves in total. */
internal fun arrowsFor(axis: Char, travelled: Float, step: Float): Int {
    if (step <= 0f) return 0
    return (abs(travelled) / step).toInt()
}

/** The key name for one step along [axis] in this direction. */
internal fun arrowFor(axis: Char, travelled: Float): String = when {
    axis == 'x' && travelled > 0 -> "right"
    axis == 'x' -> "left"
    travelled > 0 -> "down"
    else -> "up"
}

private const val DOUBLE_TAP_MS = 320L
