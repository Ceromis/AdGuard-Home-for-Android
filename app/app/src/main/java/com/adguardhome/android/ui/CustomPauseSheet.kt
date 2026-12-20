package com.adguardhome.android.ui

import android.os.Build
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.animateTo
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sign

internal enum class PausePickMode(val label: String) {
    DURATION("按暂停时长"),
    TARGET_TIME("按恢复时刻"),
}

private const val MAX_PAUSE_MILLIS = 86_400_000L

@Composable
fun CustomPauseSheet(
    initialHours: Int,
    initialMinutes: Int,
    onDismiss: () -> Unit,
    onConfirm: (durationMillis: Long, savedHours: Int, savedMinutes: Int) -> Unit,
) {
    var mode by remember { mutableStateOf(PausePickMode.DURATION) }
    var hours by remember { mutableIntStateOf(initialHours.coerceIn(0, 23)) }
    var minutes by remember { mutableIntStateOf(initialMinutes.coerceIn(0, 59)) }
    // Incremented when a quick preset or mode switch explicitly moves the wheels.
    var wheelSyncToken by remember { mutableIntStateOf(0) }
    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var visible by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        visible = true
        while (true) {
            delay(5_000L)
            nowMillis = System.currentTimeMillis()
        }
    }

    fun dismissSmooth() {
        scope.launch {
            visible = false
            delay(180L)
            onDismiss()
        }
    }

    val computedDurationMillis = remember(mode, hours, minutes, nowMillis) {
        computePauseDurationMillis(mode, hours, minutes, nowMillis)
    }
    val canConfirm = computedDurationMillis in 1L..MAX_PAUSE_MILLIS

    val subtitleText = remember(computedDurationMillis) {
        if (computedDurationMillis <= 0L) {
            "请选择 24 小时内的暂停时间"
        } else {
            formatDurationHeadline(computedDurationMillis) + "后恢复"
        }
    }
    val recoveryLabel = remember(computedDurationMillis, nowMillis) {
        if (computedDurationMillis <= 0L) "—"
        else formatRecoveryClock(nowMillis, nowMillis + computedDurationMillis)
    }

    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < 0.5f
    val sheetBg = if (dark) Color(0xFF14161A) else Color(0xFFF6F6F6)
    val cardBg = if (dark) Color(0xFF22252B) else Color.White

    Dialog(
        onDismissRequest = ::dismissSmooth,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(Modifier.fillMaxSize()) {
            AnimatedVisibility(
                visible = visible,
                enter = fadeIn(tween(200)),
                exit = fadeOut(tween(170)),
            ) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = if (dark) 0.58f else 0.34f))
                        .pointerInput(Unit) { detectTapGestures { dismissSmooth() } }
                )
            }

            AnimatedVisibility(
                visible = visible,
                enter = slideInVertically(
                    animationSpec = spring(dampingRatio = 0.86f, stiffness = 360f),
                    initialOffsetY = { it },
                ) + fadeIn(tween(150)),
                exit = slideOutVertically(
                    animationSpec = tween(180),
                    targetOffsetY = { it },
                ) + fadeOut(tween(150)),
                modifier = Modifier.align(Alignment.BottomCenter),
            ) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 24.dp),
                    shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                    color = sheetBg,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(bottom = 18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        // HyperOS Clock-style Header: Close (left) | Title + Live Subtitle (center) | Confirm (right)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(onClick = ::dismissSmooth) {
                                Icon(
                                    Icons.Rounded.Close,
                                    contentDescription = "取消",
                                    modifier = Modifier.size(26.dp),
                                    tint = colors.onSurface,
                                )
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(
                                    "自定义暂停",
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.onSurface,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    subtitleText,
                                    fontSize = 13.sp,
                                    color = colors.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                            IconButton(
                                onClick = {
                                    if (!canConfirm) return@IconButton
                                    val saveH = if (mode == PausePickMode.DURATION) hours else (computedDurationMillis / 3_600_000L).toInt().coerceIn(0, 23)
                                    val saveM = if (mode == PausePickMode.DURATION) minutes else ((computedDurationMillis % 3_600_000L) / 60_000L).toInt().coerceIn(0, 59)
                                    scope.launch {
                                        visible = false
                                        delay(140L)
                                        onConfirm(computedDurationMillis, saveH, saveM)
                                    }
                                },
                                enabled = canConfirm,
                            ) {
                                Icon(
                                    Icons.Rounded.Check,
                                    contentDescription = "确定",
                                    modifier = Modifier.size(26.dp),
                                    tint = if (canConfirm) colors.onSurface else colors.onSurface.copy(alpha = 0.28f),
                                )
                            }
                        }

                        Spacer(Modifier.height(8.dp))

                        // 24-Hour Circular Bionic Wheel Picker (exact HyperOS Clock 2-column 5-row layout)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 28.dp),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            BionicCircularWheel(
                                label = "时",
                                count = 24,
                                value = hours,
                                syncToken = wheelSyncToken,
                                onValueChange = { hours = it },
                                modifier = Modifier.weight(1f),
                            )
                            BionicCircularWheel(
                                label = "分",
                                count = 60,
                                value = minutes,
                                syncToken = wheelSyncToken,
                                onValueChange = { minutes = it },
                                modifier = Modifier.weight(1f),
                            )
                        }

                        Spacer(Modifier.height(24.dp))

                        // HyperOS-style Grouped Settings Card (mode switch + recovery time preview)
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp),
                            shape = RoundedCornerShape(20.dp),
                            color = cardBg,
                        ) {
                            Column(Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 18.dp, vertical = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        "设置方式",
                                        modifier = Modifier.weight(1f),
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = colors.onSurface,
                                    )
                                    Row(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(if (dark) Color(0xFF2E323A) else Color(0xFFF0F1F4))
                                            .padding(3.dp),
                                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        PausePickMode.entries.forEach { targetMode ->
                                            val active = mode == targetMode
                                            Box(
                                                modifier = Modifier
                                                    .clip(CircleShape)
                                                    .background(if (active) cardBg else Color.Transparent)
                                                    .clickable(
                                                        interactionSource = remember { MutableInteractionSource() },
                                                        indication = null,
                                                    ) {
                                                        if (mode == targetMode) return@clickable
                                                        val now = System.currentTimeMillis()
                                                        nowMillis = now
                                                        if (targetMode == PausePickMode.TARGET_TIME) {
                                                            val dur = computePauseDurationMillis(PausePickMode.DURATION, hours, minutes, now)
                                                                .takeIf { it > 0L } ?: 1_800_000L
                                                            val cal = Calendar.getInstance().apply { timeInMillis = now + dur }
                                                            hours = cal.get(Calendar.HOUR_OF_DAY)
                                                            minutes = cal.get(Calendar.MINUTE)
                                                        } else {
                                                            val dur = computePauseDurationMillis(PausePickMode.TARGET_TIME, hours, minutes, now)
                                                                .coerceIn(60_000L, MAX_PAUSE_MILLIS - 60_000L)
                                                            hours = (dur / 3_600_000L).toInt().coerceIn(0, 23)
                                                            minutes = ((dur % 3_600_000L) / 60_000L).toInt().coerceIn(0, 59)
                                                        }
                                                        mode = targetMode
                                                        wheelSyncToken++
                                                    }
                                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                            ) {
                                                Text(
                                                    targetMode.label,
                                                    fontSize = 12.sp,
                                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                                    color = if (active) colors.onSurface else colors.onSurfaceVariant,
                                                )
                                            }
                                        }
                                    }
                                }
                                HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = 18.dp),
                                    color = colors.outlineVariant.copy(alpha = 0.35f),
                                )
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 18.dp, vertical = 15.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        "预计恢复保护",
                                        modifier = Modifier.weight(1f),
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = colors.onSurface,
                                    )
                                    Text(
                                        recoveryLabel,
                                        fontSize = 14.sp,
                                        color = colors.onSurfaceVariant,
                                    )
                                }
                            }
                        }

                        Spacer(Modifier.height(12.dp))

                        // Quick Duration Presets Card (smoothly spins wheels to preset within 24h)
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp),
                            shape = RoundedCornerShape(20.dp),
                            color = cardBg,
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    "快捷时长（最长 24 小时）",
                                    fontSize = 13.sp,
                                    color = colors.onSurfaceVariant,
                                )
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    val presets = listOf(
                                        "15 分钟" to (0 to 15),
                                        "45 分钟" to (0 to 45),
                                        "2 小时" to (2 to 0),
                                        "6 小时" to (6 to 0),
                                        "8 小时" to (8 to 0),
                                        "18 小时" to (18 to 0),
                                    )
                                    presets.forEach { (title, hm) ->
                                        val isCurrent = mode == PausePickMode.DURATION && hours == hm.first && minutes == hm.second
                                        Box(
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(
                                                    if (isCurrent) colors.primary.copy(alpha = 0.14f)
                                                    else if (dark) Color(0xFF2E323A) else Color(0xFFF2F3F6)
                                                )
                                                .clickable {
                                                    val now = System.currentTimeMillis()
                                                    nowMillis = now
                                                    if (mode == PausePickMode.DURATION) {
                                                        hours = hm.first
                                                        minutes = hm.second
                                                    } else {
                                                        val dur = (hm.first * 60L + hm.second) * 60_000L
                                                        val cal = Calendar.getInstance().apply { timeInMillis = now + dur }
                                                        hours = cal.get(Calendar.HOUR_OF_DAY)
                                                        minutes = cal.get(Calendar.MINUTE)
                                                    }
                                                    wheelSyncToken++
                                                }
                                                .padding(horizontal = 14.dp, vertical = 7.dp),
                                        ) {
                                            Text(
                                                title,
                                                fontSize = 13.sp,
                                                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                                color = if (isCurrent) colors.primary else colors.onSurface,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Infinite circular carousel wheel with 3D cylindrical foreshortening, bionic velocity-curved
 * fling acceleration, C1-continuous magnetic spring settle, tap-to-scroll, and rate-limited
 * clock-tick haptic feedback (modeled after HyperOS / iOS Clock wheels).
 */
@Composable
private fun BionicCircularWheel(
    label: String,
    count: Int,
    value: Int,
    syncToken: Int,
    onValueChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val itemHeight = 52.dp
    val wheelHeight = itemHeight * 5
    val density = LocalDensity.current
    val itemHeightPx = with(density) { itemHeight.toPx() }
    val cameraDistancePx = with(density) { 10.dp.toPx() }
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val latestOnChange by rememberUpdatedState(onValueChange)

    var wheelOffset by remember(count) { mutableFloatStateOf(value.toFloat()) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var lastHapticSlot by remember(count) { mutableIntStateOf(value) }
    var lastHapticTimeMs by remember { mutableLongStateOf(0L) }

    fun emitSlotIfChanged(rawOffset: Float, withHaptic: Boolean) {
        val slot = Math.floorMod(rawOffset.roundToInt(), count)
        if (slot != lastHapticSlot) {
            lastHapticSlot = slot
            latestOnChange(slot)
            if (withHaptic) {
                val now = SystemClock.uptimeMillis()
                if (now - lastHapticTimeMs >= 28L) {
                    lastHapticTimeMs = now
                    view.performHapticFeedback(
                        if (Build.VERSION.SDK_INT >= 27) HapticFeedbackConstants.CLOCK_TICK
                        else HapticFeedbackConstants.VIRTUAL_KEY
                    )
                }
            }
        }
    }

    // Smoothly spin along the shortest circular arc when parent programmatically updates value (presets / mode switch).
    LaunchedEffect(syncToken) {
        if (syncToken == 0) return@LaunchedEffect
        activeJob?.cancel()
        val curSlot = Math.floorMod(wheelOffset.roundToInt(), count)
        var delta = value - curSlot
        if (delta > count / 2) delta -= count
        if (delta < -count / 2) delta += count
        if (delta != 0) {
            val target = wheelOffset.roundToInt().toFloat() + delta
            lastHapticSlot = value
            AnimationState(initialValue = wheelOffset).animateTo(
                targetValue = target,
                animationSpec = spring(dampingRatio = 0.84f, stiffness = 260f),
            ) {
                wheelOffset = this.value
            }
        }
    }

    val colors = MaterialTheme.colorScheme

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = label,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            color = colors.onSurface.copy(alpha = 0.86f),
            modifier = Modifier.padding(bottom = 12.dp),
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(wheelHeight)
                .pointerInput(count, itemHeightPx) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Main)
                        activeJob?.cancel()
                        val tracker = VelocityTracker()
                        tracker.addPosition(down.uptimeMillis, down.position)
                        var dragged = false
                        var totalDy = 0f

                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Main)
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                break
                            }
                            val delta = change.positionChange()
                            if (delta.y != 0f) {
                                totalDy += delta.y
                                if (!dragged && abs(totalDy) > viewConfiguration.touchSlop * 0.4f) {
                                    dragged = true
                                }
                                if (dragged) {
                                    change.consume()
                                    tracker.addPosition(change.uptimeMillis, change.position)
                                    wheelOffset -= delta.y / itemHeightPx
                                    emitSlotIfChanged(wheelOffset, withHaptic = true)
                                }
                            }
                        }

                        if (!dragged) {
                            // Tap on an upper/lower row smoothly rotates it to center.
                            val centerY = size.height / 2f
                            val rowDelta = ((down.position.y - centerY) / itemHeightPx).roundToInt().coerceIn(-2, 2)
                            if (rowDelta != 0) {
                                val target = wheelOffset.roundToInt().toFloat() + rowDelta
                                activeJob = scope.launch {
                                    AnimationState(initialValue = wheelOffset).animateTo(
                                        targetValue = target,
                                        animationSpec = spring(dampingRatio = 0.84f, stiffness = 280f),
                                    ) {
                                        wheelOffset = this.value
                                        emitSlotIfChanged(this.value, withHaptic = true)
                                    }
                                }
                            }
                        } else {
                            // Bionic velocity-curved fling + C1-continuous magnetic spring snap.
                            val rawVelItemsPerSec = -tracker.calculateVelocity().y / itemHeightPx
                            val absV = abs(rawVelItemsPerSec)
                            val dir = sign(rawVelItemsPerSec)
                            val startAt = wheelOffset
                            activeJob = scope.launch {
                                if (absV < 2.2f) {
                                    val snap = startAt.roundToInt().toFloat()
                                    AnimationState(
                                        initialValue = startAt,
                                        initialVelocity = rawVelItemsPerSec,
                                    ).animateTo(
                                        targetValue = snap,
                                        animationSpec = spring(dampingRatio = 0.82f, stiffness = 320f),
                                    ) {
                                        wheelOffset = this.value
                                        emitSlotIfChanged(this.value, withHaptic = true)
                                    }
                                } else {
                                    // Bionic non-linear acceleration:
                                    // - Gentle flick (<4.5 items/s): 1:1 precision
                                    // - Medium/fast flick: super-linear momentum gain + lower friction
                                    val bionicSpeed = when {
                                        absV < 4.5f -> absV
                                        else -> (4.5f + (absV - 4.5f).pow(1.18f) * 1.25f).coerceAtMost(58f)
                                    }
                                    val initialV = dir * bionicSpeed
                                    val fastRatio = ((absV - 4.5f) / 22f).coerceIn(0f, 1f)
                                    val friction = 2.05f - 0.90f * fastRatio
                                    val decay = exponentialDecay<Float>(frictionMultiplier = friction)

                                    var handoffVelocity = 0f
                                    var needsHandoff = false
                                    AnimationState(
                                        initialValue = startAt,
                                        initialVelocity = initialV,
                                    ).animateDecay(decay) {
                                        wheelOffset = this.value
                                        emitSlotIfChanged(this.value, withHaptic = true)
                                        if (abs(velocity) < 5.0f) {
                                            handoffVelocity = velocity
                                            needsHandoff = true
                                            cancelAnimation()
                                        }
                                    }
                                    val snapTarget = if (needsHandoff) {
                                        (wheelOffset + sign(handoffVelocity) * 0.35f).roundToInt().toFloat()
                                    } else {
                                        wheelOffset.roundToInt().toFloat()
                                    }
                                    AnimationState(
                                        initialValue = wheelOffset,
                                        initialVelocity = if (needsHandoff) handoffVelocity else 0f,
                                    ).animateTo(
                                        targetValue = snapTarget,
                                        animationSpec = spring(dampingRatio = 0.84f, stiffness = 230f),
                                    ) {
                                        wheelOffset = this.value
                                        emitSlotIfChanged(this.value, withHaptic = true)
                                    }
                                }
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            val current = wheelOffset
            val centerIndex = current.roundToInt()
            for (slotOffset in -3..3) {
                val virtualIdx = centerIndex + slotOffset
                val diff = virtualIdx - current // 0 = dead center, -1/-2 above, +1/+2 below
                val absDiff = abs(diff)
                if (absDiff > 2.6f) continue
                val displayNum = Math.floorMod(virtualIdx, count)
                // Cylindrical perspective projection matching HyperOS Clock wheel typography.
                val scale = (1f - 0.19f * absDiff).coerceIn(0.56f, 1f)
                val alpha = when {
                    absDiff <= 0.12f -> 1f
                    absDiff <= 1f -> 1f - 0.64f * ((absDiff - 0.12f) / 0.88f)
                    absDiff <= 2f -> 0.36f - 0.19f * (absDiff - 1f)
                    else -> (0.17f * (1f - (absDiff - 2f) / 0.6f)).coerceAtLeast(0f)
                }
                // Slight cylindrical compression on outer rows so spacing feels wrapped on a drum.
                val curvedY = (diff * itemHeightPx) * (1f - 0.045f * absDiff)
                val tiltDeg = (-diff * 21f).coerceIn(-52f, 52f)
                val isCenter = absDiff < 0.45f

                Text(
                    text = displayNum.toString().padStart(2, '0'),
                    fontSize = 36.sp,
                    fontWeight = if (isCenter) FontWeight.SemiBold else FontWeight.Medium,
                    color = colors.onSurface,
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.displaySmall.copy(fontFeatureSettings = "tnum"),
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer {
                            translationY = curvedY
                            scaleX = scale
                            scaleY = scale
                            this.alpha = alpha
                            rotationX = tiltDeg
                            cameraDistance = cameraDistancePx
                        },
                )
            }
        }
    }
}

internal fun computePauseDurationMillis(
    mode: PausePickMode,
    hours: Int,
    minutes: Int,
    nowMillis: Long,
): Long {
    val h = hours.coerceIn(0, 23)
    val m = minutes.coerceIn(0, 59)
    return when (mode) {
        PausePickMode.DURATION -> ((h * 60L + m) * 60_000L).coerceIn(0L, MAX_PAUSE_MILLIS)
        PausePickMode.TARGET_TIME -> {
            val target = Calendar.getInstance().apply {
                timeInMillis = nowMillis
                set(Calendar.HOUR_OF_DAY, h)
                set(Calendar.MINUTE, m)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            if (target.timeInMillis <= nowMillis) {
                target.add(Calendar.DAY_OF_YEAR, 1)
            }
            (target.timeInMillis - nowMillis).coerceIn(60_000L, MAX_PAUSE_MILLIS)
        }
    }
}

private fun formatDurationHeadline(durationMillis: Long): String {
    val totalMinutes = ((durationMillis + 59_999L) / 60_000L).coerceIn(1L, 24L * 60L)
    val h = totalMinutes / 60L
    val m = totalMinutes % 60L
    return when {
        h > 0L && m > 0L -> "${h}小时${m}分钟"
        h > 0L -> "${h}小时"
        else -> "${m}分钟"
    }
}

private fun formatRecoveryClock(nowMillis: Long, targetMillis: Long): String {
    val nowCal = Calendar.getInstance().apply { timeInMillis = nowMillis }
    val targetCal = Calendar.getInstance().apply { timeInMillis = targetMillis }
    val sameDay = nowCal.get(Calendar.YEAR) == targetCal.get(Calendar.YEAR) &&
        nowCal.get(Calendar.DAY_OF_YEAR) == targetCal.get(Calendar.DAY_OF_YEAR)
    val prefix = if (sameDay) "今天" else "明天"
    val hhmm = SimpleDateFormat("HH:mm", Locale.US).format(Date(targetMillis))
    return "$prefix $hhmm"
}
