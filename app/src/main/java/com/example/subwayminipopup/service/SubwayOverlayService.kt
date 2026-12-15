package com.example.subwayminipopup.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.example.subwayminipopup.data.BusLeg
import com.example.subwayminipopup.data.MultimodalTrip
import com.example.subwayminipopup.data.PopupSettings
import com.example.subwayminipopup.data.SubwayLeg
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.roundToInt

class SubwayOverlayService : Service(), LifecycleOwner, SavedStateRegistryOwner {

    companion object {
        const val CHANNEL_ID = "subway_mini_popup_pro"
        val activeTripFlow = MutableStateFlow<MultimodalTrip?>(null)
        val settingsFlow = MutableStateFlow(PopupSettings())
    }

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateRegistryController = SavedStateRegistryController.create(this)

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateRegistryController.savedStateRegistry

    private var windowManager: WindowManager? = null
    private var overlayView: ComposeView? = null

    override fun onCreate() {
        super.onCreate()
        savedStateRegistryController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)

        createNotificationChannel()
        val notif = buildNotification("버스·지하철 통합 안내 실행 중")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(101, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(101, notif)
        }
        showOverlayIfPermitted()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (overlayView == null) {
            showOverlayIfPermitted()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        overlayView?.let { runCatching { windowManager?.removeView(it) } }
        overlayView = null
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun advanceStop(delta: Int): Boolean {
        val trip = activeTripFlow.value ?: return false
        val leg = trip.currentLeg ?: return false
        val maxStop = (leg.stopNames.size - 1).coerceAtLeast(0)
        val nextStop = trip.activeStopIndex + delta
        return when {
            nextStop in 0..maxStop -> {
                activeTripFlow.value = trip.copy(activeStopIndex = nextStop)
                true
            }
            nextStop > maxStop && trip.activeLegIndex < trip.legs.lastIndex -> {
                activeTripFlow.value = trip.copy(activeLegIndex = trip.activeLegIndex + 1, activeStopIndex = 0)
                true
            }
            nextStop < 0 && trip.activeLegIndex > 0 -> {
                val prevLegIdx = trip.activeLegIndex - 1
                val prevMax = (trip.legs[prevLegIdx].stopNames.size - 1).coerceAtLeast(0)
                activeTripFlow.value = trip.copy(activeLegIndex = prevLegIdx, activeStopIndex = prevMax)
                true
            }
            else -> false
        }
    }

    private fun showOverlayIfPermitted() {
        if (!android.provider.Settings.canDrawOverlays(this)) return
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = 120
        }

        overlayView = ComposeView(this).apply {
            setViewTreeLifecycleOwner(this@SubwayOverlayService)
            setViewTreeSavedStateRegistryOwner(this@SubwayOverlayService)
            setContent {
                val trip by activeTripFlow.collectAsState()
                val settings by settingsFlow.collectAsState()
                var expanded by remember { mutableStateOf(true) }
                var isAutoRunning by remember { mutableStateOf(true) }
                var fastPreview by remember { mutableStateOf(false) }
                var segmentProgress by remember { mutableStateOf(0.18f) }

                val leg = trip?.currentLeg
                val stops = leg?.stopNames.orEmpty()
                val curIdx = (trip?.activeStopIndex ?: 0).coerceIn(0, (stops.size - 1).coerceAtLeast(0))
                val curName = stops.getOrNull(curIdx) ?: "대기 중"
                val hasNextInLeg = curIdx < stops.lastIndex
                val nextName = if (hasNextInLeg) stops[curIdx + 1] else "하차·환승 지점"
                val remainInLeg = (stops.size - 1 - curIdx).coerceAtLeast(0)

                // Estimated seconds for this single stop segment (real ~120s, fast preview ~6s)
                val segmentTotalSec = if (fastPreview) 6 else if (leg is SubwayLeg && leg.isExpress) 150 else 115

                // Smooth 1-stop progress bar ticker
                LaunchedEffect(trip?.id, trip?.activeLegIndex, trip?.activeStopIndex, isAutoRunning, fastPreview) {
                    if (!isAutoRunning || !hasNextInLeg) return@LaunchedEffect
                    val stepMs = 250L
                    val stepDelta = stepMs.toFloat() / (segmentTotalSec * 1000f)
                    while (isAutoRunning && segmentProgress < 1f) {
                        delay(stepMs)
                        segmentProgress = (segmentProgress + stepDelta).coerceAtMost(1f)
                    }
                    if (isAutoRunning && segmentProgress >= 1f) {
                        val moved = advanceStop(1)
                        segmentProgress = if (moved) 0.05f else 1f
                        if (!moved) isAutoRunning = false
                    }
                }

                // Compute overall trip progress across all legs
                val totalSegments = trip?.legs?.sumOf { (it.stopNames.size - 1).coerceAtLeast(1) }?.coerceAtLeast(1) ?: 1
                val completedBeforeLeg = trip?.legs?.take(trip?.activeLegIndex ?: 0)
                    ?.sumOf { (it.stopNames.size - 1).coerceAtLeast(1) } ?: 0
                val overallFloat = ((completedBeforeLeg + curIdx + (if (hasNextInLeg) segmentProgress else 0f)) / totalSegments.toFloat())
                    .coerceIn(0.03f, 1f)
                val remainSec = ((1f - segmentProgress) * segmentTotalSec).roundToInt().coerceAtLeast(0)
                val remainTimeLabel = if (!hasNextInLeg) "곧 도착"
                else if (remainSec >= 60) "약 ${remainSec / 60}분 ${remainSec % 60}초"
                else "약 ${remainSec}초"

                val legColor = parseHexColor(leg?.colorHex ?: "#2563EB")

                Column(
                    modifier = Modifier
                        .width(332.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color(0xFF0F172A).copy(alpha = settings.opacity))
                        .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(18.dp))
                        .padding(13.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Header row: active leg badge + remaining stops + controls
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(legColor)
                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                            ) {
                                Text(leg?.label ?: "통합 안내", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                            Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(if (isAutoRunning) Color(0xFF34D399) else Color(0xFFA855F7)))
                            Text(
                                text = if (remainInLeg == 0) "이번 정거장 하차" else "${remainInLeg}정거장 남음",
                                color = Color(0xFF93C5FD),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = if (expanded) "접기" else "펼치기",
                                color = Color(0xFF93C5FD),
                                fontSize = 11.sp,
                                modifier = Modifier.clickable { expanded = !expanded }
                            )
                            Text(
                                text = "닫기",
                                color = Color(0xFF94A3B8),
                                fontSize = 11.sp,
                                modifier = Modifier.clickable { stopSelf() }
                            )
                        }
                    }

                    // Always-visible 1-stop header: 명학 > 안양 + live 1-stop progress bar!
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "◀",
                            color = Color(0xFF94A3B8),
                            fontSize = 15.sp,
                            modifier = Modifier.clickable { segmentProgress = 0.08f; advanceStop(-1) }.padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                        Row(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = curName,
                                color = Color.White,
                                fontSize = (16 * settings.fontScale).sp,
                                fontWeight = FontWeight.ExtraBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "  ▸  ",
                                color = Color(0xFF60A5FA),
                                fontSize = (15 * settings.fontScale).sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                            Text(
                                text = nextName,
                                color = Color(0xFF93C5FD),
                                fontSize = (15 * settings.fontScale).sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Text(
                            text = "▶",
                            color = Color(0xFF94A3B8),
                            fontSize = 15.sp,
                            modifier = Modifier.clickable { segmentProgress = 0.08f; advanceStop(1) }.padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }

                    // 1-Stop Real-Time Progress Track (with moving position dot & remaining time)
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Canvas(modifier = Modifier.fillMaxWidth().height(14.dp)) {
                            val y = size.height / 2f
                            val startX = 8f
                            val endX = size.width - 8f
                            val span = (endX - startX).coerceAtLeast(1f)
                            val curX = startX + span * (if (hasNextInLeg) segmentProgress else 1f)

                            // Track background
                            drawLine(
                                color = Color.White.copy(alpha = 0.18f),
                                start = Offset(startX, y),
                                end = Offset(endX, y),
                                strokeWidth = 10f,
                                cap = StrokeCap.Round
                            )
                            // Active elapsed track
                            drawLine(
                                color = legColor,
                                start = Offset(startX, y),
                                end = Offset(curX, y),
                                strokeWidth = 10f,
                                cap = StrokeCap.Round
                            )
                            // Start & End station pins
                            drawCircle(color = Color.White, radius = 5f, center = Offset(startX, y))
                            drawCircle(color = Color(0xFF93C5FD), radius = 5f, center = Offset(endX, y))
                            // Moving live train/bus dot
                            drawCircle(color = Color(0xFF34D399).copy(alpha = 0.35f), radius = 12f, center = Offset(curX, y))
                            drawCircle(color = Color(0xFF34D399), radius = 7f, center = Offset(curX, y))
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(curName, color = Color(0xFF94A3B8), fontSize = 10.sp)
                            Text(
                                text = "$remainTimeLabel (${(segmentProgress * 100).roundToInt()}%)",
                                color = Color(0xFF34D399),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(nextName, color = Color(0xFF94A3B8), fontSize = 10.sp)
                        }
                    }

                    if (expanded) {
                        // Overall Multi-Leg Route Timeline Bar
                        trip?.let { t ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color.White.copy(alpha = 0.06f))
                                    .padding(8.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "전체 경로 (${t.originLabel} → ${t.destLabel})",
                                        color = Color(0xFFCBD5E1),
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text(
                                        text = "${(overallFloat * 100).roundToInt()}%",
                                        color = Color(0xFF60A5FA),
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.ExtraBold
                                    )
                                }
                                // Proportional multi-leg bar
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    t.legs.forEachIndexed { idx, lg ->
                                        val isDone = idx < t.activeLegIndex
                                        val isCur = idx == t.activeLegIndex
                                        val pillColor = parseHexColor(lg.colorHex)
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(
                                                    when {
                                                        isCur -> pillColor
                                                        isDone -> pillColor.copy(alpha = 0.45f)
                                                        else -> Color.White.copy(alpha = 0.12f)
                                                    }
                                                )
                                                .padding(horizontal = 4.dp, vertical = 3.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = lg.label,
                                                color = if (isCur || isDone) Color.White else Color(0xFF94A3B8),
                                                fontSize = 9.sp,
                                                fontWeight = if (isCur) FontWeight.ExtraBold else FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                                LinearProgressIndicator(
                                    progress = { overallFloat },
                                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(4.dp)),
                                    color = Color(0xFF60A5FA),
                                    trackColor = Color.White.copy(alpha = 0.12f)
                                )
                            }
                        }

                        // Quick exit & next transfer sync + playback speed toggle
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                if (leg is SubwayLeg) {
                                    Text(
                                        text = "빠른환승 ${leg.transferDoor ?: "3-4"} · 빠른하차 ${leg.quickExitDoor ?: "5-1"}",
                                        color = Color(0xFF34D399),
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                trip?.nextLeg?.let { next ->
                                    val nextDesc = when (next) {
                                        is BusLeg -> "다음 환승: ${next.routeNo}번 버스 (${next.nextArrivalMinutes}분 후)"
                                        is SubwayLeg -> "다음 환승: ${next.label} (${next.fromStation}역)"
                                    }
                                    Text(text = nextDesc, color = Color(0xFF60A5FA), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = if (isAutoRunning) "⏸" else "▶",
                                    color = Color.White,
                                    fontSize = 11.sp,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(Color.White.copy(alpha = 0.14f))
                                        .clickable { isAutoRunning = !isAutoRunning }
                                        .padding(horizontal = 7.dp, vertical = 3.dp)
                                )
                                Text(
                                    text = if (fastPreview) "모의(빠름)" else "실시간",
                                    color = if (fastPreview) Color(0xFFFBBF24) else Color(0xFFCBD5E1),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(Color.White.copy(alpha = 0.14f))
                                        .clickable { fastPreview = !fastPreview }
                                        .padding(horizontal = 7.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
        runCatching { windowManager?.addView(overlayView, params) }
    }

    private fun parseHexColor(hex: String): Color = runCatching {
        Color(android.graphics.Color.parseColor(hex))
    }.getOrDefault(Color(0xFF2563EB))

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "통합 환승 미니팝업", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("SubwayMiniPopup Pro")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_directions)
            .setOngoing(true)
            .build()
    }
}
