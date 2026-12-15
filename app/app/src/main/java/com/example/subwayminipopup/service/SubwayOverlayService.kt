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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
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
import kotlinx.coroutines.flow.MutableStateFlow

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

    private fun advanceStop(delta: Int) {
        val trip = activeTripFlow.value ?: return
        val leg = trip.currentLeg ?: return
        val maxStop = (leg.stopNames.size - 1).coerceAtLeast(0)
        val nextStop = trip.activeStopIndex + delta
        when {
            nextStop in 0..maxStop -> {
                activeTripFlow.value = trip.copy(activeStopIndex = nextStop)
            }
            nextStop > maxStop && trip.activeLegIndex < trip.legs.lastIndex -> {
                activeTripFlow.value = trip.copy(activeLegIndex = trip.activeLegIndex + 1, activeStopIndex = 0)
            }
            nextStop < 0 && trip.activeLegIndex > 0 -> {
                val prevLegIdx = trip.activeLegIndex - 1
                val prevMax = (trip.legs[prevLegIdx].stopNames.size - 1).coerceAtLeast(0)
                activeTripFlow.value = trip.copy(activeLegIndex = prevLegIdx, activeStopIndex = prevMax)
            }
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
                val leg = trip?.currentLeg
                val stops = leg?.stopNames.orEmpty()
                val curIdx = (trip?.activeStopIndex ?: 0).coerceIn(0, (stops.size - 1).coerceAtLeast(0))
                val curName = stops.getOrNull(curIdx) ?: "대기 중"
                val nextName = stops.getOrNull(curIdx + 1) ?: "하차 지점"
                val remain = (stops.size - 1 - curIdx).coerceAtLeast(0)
                val progress = if (stops.size > 1) curIdx.toFloat() / (stops.size - 1).toFloat() else 1f

                Column(
                    modifier = Modifier
                        .width(320.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color(0xFF0F172A).copy(alpha = settings.opacity))
                        .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(18.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(parseHexColor(leg?.colorHex ?: "#2563EB"))
                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                            ) {
                                Text(leg?.label ?: "통합 안내", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                            Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(Color(0xFFA855F7)))
                            Text(
                                text = if (remain == 0) "이번 정거장 하차" else "${remain}정거장 남음",
                                color = Color(0xFF93C5FD),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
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

                    if (expanded) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "◀",
                            color = Color(0xFF94A3B8),
                            fontSize = 16.sp,
                            modifier = Modifier.clickable { advanceStop(-1) }.padding(6.dp)
                        )
                        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
                            Text(
                                text = curName,
                                color = Color.White,
                                fontSize = (18 * settings.fontScale).sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                            Text(
                                text = "다음: $nextName",
                                color = Color(0xFFCBD5E1),
                                fontSize = (12 * settings.fontScale).sp
                            )
                        }
                        Text(
                            text = "▶",
                            color = Color(0xFF94A3B8),
                            fontSize = 16.sp,
                            modifier = Modifier.clickable { advanceStop(1) }.padding(6.dp)
                        )
                    }

                    LinearProgressIndicator(
                        progress = { progress.coerceIn(0.08f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(4.dp)),
                        color = Color(0xFF34D399),
                        trackColor = Color.White.copy(alpha = 0.12f)
                    )

                    if (leg is SubwayLeg) {
                        Text(
                            text = "빠른환승 ${leg.transferDoor ?: "3-4"} · 빠른하차 ${leg.quickExitDoor ?: "5-1"}",
                            color = Color(0xFF34D399),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    trip?.nextLeg?.let { next ->
                        val nextDesc = when (next) {
                            is BusLeg -> "연계: ${next.routeNo}번 버스 (${next.nextArrivalMinutes}분 후 · 여유)"
                            is SubwayLeg -> "연계: ${next.line} (${next.fromStation}역 환승)"
                        }
                        Text(text = nextDesc, color = Color(0xFF60A5FA), fontSize = 11.sp, fontWeight = FontWeight.Bold)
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
