@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.newoether.agora.ui.chat

import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.snapTo
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.DrawerDefaults
import androidx.compose.material3.DrawerValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.newoether.agora.ui.motion.AgoraMotionPolicy
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

internal val DRAWER_MAX_WIDTH = 360.dp
internal val CHAT_APP_WIDTH_THRESHOLD = 600.dp
internal const val DRAWER_TWEEN_DURATION_MILLIS = 300

internal enum class ClosedDrawerGesture { WAIT, PASS, OPEN }

internal fun closedDrawerGesture(dx: Float, dy: Float, slop: Float): ClosedDrawerGesture {
    if (maxOf(abs(dx), abs(dy)) <= slop) return ClosedDrawerGesture.WAIT
    return if (dx > slop && dx > abs(dy)) ClosedDrawerGesture.OPEN else ClosedDrawerGesture.PASS
}

internal fun drawerWidthFor(screenWidth: Dp): Dp = minOf(screenWidth, DRAWER_MAX_WIDTH)

internal fun usesSideBySideDrawer(screenWidth: Dp): Boolean =
    screenWidth > DRAWER_MAX_WIDTH + CHAT_APP_WIDTH_THRESHOLD

internal fun resolveDrawerSettleTarget(
    velocity: Float,
    revealedPosition: Float,
    drawerWidth: Float,
): DrawerValue = when {
    velocity > 0f -> DrawerValue.Open
    velocity < 0f -> DrawerValue.Closed
    revealedPosition >= drawerWidth / 2f -> DrawerValue.Open
    else -> DrawerValue.Closed
}

@Stable
internal class ChatDrawerState internal constructor(
    private val anchoredState: AnchoredDraggableState<DrawerValue>,
) {
    private var drawerWidthPx by mutableFloatStateOf(0f)
    private var drawerEnabled by mutableStateOf(true)

    var sideBySide by mutableStateOf(false)
        private set

    val offsetPx: Float
        get() = anchoredState.offset.takeUnless(Float::isNaN)
            ?: if (anchoredState.currentValue == DrawerValue.Open) 0f else -drawerWidthPx

    val progress: Float
        get() = if (drawerWidthPx > 0f) {
            ((offsetPx + drawerWidthPx) / drawerWidthPx).coerceIn(0f, 1f)
        } else {
            0f
        }

    val isVisible: Boolean
        get() = progress > 0f

    val shouldHandleBack: Boolean
        get() = !sideBySide && isVisible

    val isAnimationRunning: Boolean
        get() = anchoredState.isAnimationRunning

    fun updateLayout(drawerWidthPx: Float, sideBySide: Boolean, drawerEnabled: Boolean) {
        if (drawerWidthPx <= 0f) return
        this.drawerWidthPx = drawerWidthPx
        this.sideBySide = sideBySide
        this.drawerEnabled = drawerEnabled
        anchoredState.updateAnchors(
            DraggableAnchors {
                DrawerValue.Closed at -drawerWidthPx
                DrawerValue.Open at 0f
            },
            anchoredState.targetValue,
        )
    }

    fun dispatchRawDelta(delta: Float) {
        if (drawerEnabled && !sideBySide) anchoredState.dispatchRawDelta(delta)
    }

    /**
     * Claim the drawer at user-input priority so a touch during a settle animation stops it.
     *
     * The running animation writes the offset from its own coroutine, so raw drag deltas alone are
     * overwritten every frame and the drawer cannot be caught mid-flight. Claiming the drag cancels
     * that animation and leaves the offset exactly where the finger arrived; the drag then steers
     * from there and the usual release settles it.
     */
    suspend fun takeOverAnimation() {
        if (!drawerEnabled || sideBySide) return
        anchoredState.anchoredDrag(MutatePriority.UserInput) { }
    }

    suspend fun settle(velocity: Float, motionPolicy: AgoraMotionPolicy) {
        if (!drawerEnabled || sideBySide || drawerWidthPx <= 0f) return
        animateTo(
            resolveDrawerSettleTarget(
                velocity = velocity,
                revealedPosition = offsetPx + drawerWidthPx,
                drawerWidth = drawerWidthPx,
            ),
            motionPolicy,
        )
    }

    suspend fun toggle(motionPolicy: AgoraMotionPolicy) {
        if (!drawerEnabled) return
        val target = if (anchoredState.targetValue == DrawerValue.Open) {
            DrawerValue.Closed
        } else {
            DrawerValue.Open
        }
        animateTo(target, motionPolicy)
    }

    suspend fun closeFromContent(motionPolicy: AgoraMotionPolicy) {
        if (!sideBySide) animateTo(DrawerValue.Closed, motionPolicy)
    }

    suspend fun closeFromBack(motionPolicy: AgoraMotionPolicy) {
        if (shouldHandleBack) animateTo(DrawerValue.Closed, motionPolicy)
    }

    suspend fun forceClosed(motionPolicy: AgoraMotionPolicy) {
        animateTo(DrawerValue.Closed, motionPolicy)
    }
    suspend fun openImmediately() {
        if (drawerEnabled) anchoredState.snapTo(DrawerValue.Open)
    }

    private suspend fun animateTo(target: DrawerValue, motionPolicy: AgoraMotionPolicy) {
        if (target == DrawerValue.Open && !drawerEnabled) return
        if (motionPolicy.allowSpatialTransitions) {
            anchoredState.animateTo(
                target,
                tween(
                    durationMillis = DRAWER_TWEEN_DURATION_MILLIS,
                    easing = LinearOutSlowInEasing,
                ),
            )
        } else {
            anchoredState.snapTo(target)
        }
    }
}

@Composable
internal fun rememberChatDrawerState(): ChatDrawerState = remember {
    ChatDrawerState(AnchoredDraggableState(DrawerValue.Closed))
}

@Composable
internal fun ChatDrawerHost(
    state: ChatDrawerState,
    drawerEnabled: Boolean,
    motionPolicy: AgoraMotionPolicy,
    onDrawerProgress: (Float) -> Unit,
    drawerContent: @Composable (drawerWidth: Dp, closeFromContent: suspend () -> Unit) -> Unit,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val scrimInteractionSource = remember { MutableInteractionSource() }
    val screenWidth = with(density) { LocalWindowInfo.current.containerSize.width.toDp() }
    val drawerWidth = drawerWidthFor(screenWidth)
    val drawerWidthPx = with(density) { drawerWidth.toPx() }
    val sideBySide = usesSideBySideDrawer(screenWidth)

    SideEffect {
        state.updateLayout(
            drawerWidthPx = drawerWidthPx,
            sideBySide = sideBySide,
            drawerEnabled = drawerEnabled,
        )
    }
    LaunchedEffect(drawerEnabled, motionPolicy.allowSpatialTransitions) {
        if (!drawerEnabled) state.forceClosed(motionPolicy)
    }

    val progress = state.progress
    LaunchedEffect(progress) { onDrawerProgress(progress) }
    val dragState = rememberDraggableState(state::dispatchRawDelta)
    fun drawerDrag(enabled: Boolean) = Modifier.draggable(
            state = dragState,
            orientation = Orientation.Horizontal,
            enabled = enabled,
            startDragImmediately = state.isAnimationRunning,
            onDragStarted = { state.takeOverAnimation() },
            onDragStopped = { velocity -> state.settle(velocity, motionPolicy) },
        )
    // The closed drawer claims only a rightward horizontal gesture, before the pager's
    // normal Main-pass recognition. Leftward and vertical gestures remain unconsumed.
    val closedDrawerSwipe = if (drawerEnabled && !sideBySide) {
        Modifier.pointerInput(state, motionPolicy) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                if (state.isVisible || state.isAnimationRunning) return@awaitEachGesture
                val tracker = VelocityTracker()
                tracker.addPosition(down.uptimeMillis, down.position)
                var last = down.position
                var claimed = false
                var velocity = 0f
                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (event.changes.count { it.pressed } > 1 || change.isConsumed) break
                        if (!change.pressed) {
                            if (claimed) {
                                tracker.addPosition(change.uptimeMillis, change.position)
                                change.consume()
                                val speed = tracker.calculateVelocity().x
                                velocity = if (abs(speed) >= 400.dp.toPx()) speed else 0f
                            }
                            break
                        }
                        val position = change.position
                        tracker.addPosition(change.uptimeMillis, position)
                        if (!claimed) {
                            val displacement = position - down.position
                            when (closedDrawerGesture(displacement.x, displacement.y, viewConfiguration.touchSlop)) {
                                ClosedDrawerGesture.WAIT -> continue
                                ClosedDrawerGesture.PASS -> break
                                ClosedDrawerGesture.OPEN -> {
                                    claimed = true
                                    change.consume()
                                    state.dispatchRawDelta(displacement.x - viewConfiguration.touchSlop)
                                }
                            }
                        } else {
                            change.consume()
                            state.dispatchRawDelta(position.x - last.x)
                        }
                        last = position
                    }
                } finally {
                    if (claimed) scope.launch { state.settle(velocity, motionPolicy) }
                }
            }
        }
    } else Modifier
    val dragModifier = if (drawerEnabled && !sideBySide) {
        drawerDrag(state.isVisible || state.isAnimationRunning)
    } else Modifier

    Box(modifier = Modifier.fillMaxSize().then(dragModifier).then(closedDrawerSwipe)) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(
                    if (sideBySide) {
                        Modifier.padding(start = drawerWidth * progress)
                    } else {
                        Modifier
                    }
                ),
        ) {
            content()
        }

        if (!sideBySide && progress > 0f) {
            val scrimColor = DrawerDefaults.scrimColor
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .zIndex(1f)
                    .background(scrimColor.copy(alpha = scrimColor.alpha * progress))
                    .clickable(
                        interactionSource = scrimInteractionSource,
                        indication = null,
                        onClick = {
                            scope.launch { state.closeFromContent(motionPolicy) }
                        },
                    ),
            )
        }

        Box(
            modifier = Modifier
                .fillMaxHeight()
                .width(drawerWidth)
                .offset { IntOffset(state.offsetPx.roundToInt(), 0) }
                .zIndex(2f),
        ) {
            drawerContent(drawerWidth) { state.closeFromContent(motionPolicy) }
        }
    }
}
