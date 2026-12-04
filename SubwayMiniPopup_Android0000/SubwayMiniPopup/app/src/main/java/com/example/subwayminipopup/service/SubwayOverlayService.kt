package com.example.subwayminipopup.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.example.subwayminipopup.MainActivity
import com.example.subwayminipopup.R
import com.example.subwayminipopup.data.StationRepository
import com.example.subwayminipopup.data.SubwayRouteState
import com.example.subwayminipopup.location.SubwayRouteEngine
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority

class SubwayOverlayService : Service() {

    companion object {
        const val ACTION_START = "com.example.subwayminipopup.START"
        const val ACTION_START_AUTO = "com.example.subwayminipopup.START_AUTO"
        const val ACTION_START_SIMULATION = "com.example.subwayminipopup.START_SIMULATION"
        const val ACTION_SET_LINE = "com.example.subwayminipopup.SET_LINE"
        const val ACTION_STOP = "com.example.subwayminipopup.STOP"
        const val EXTRA_LINE = "extra_line"
        private const val CHANNEL_ID = "subway_overlay_channel"
        private const val NOTIFICATION_ID = 1001

        val SUPPORTED_LINES = listOf(
            "AUTO" to "자동",
            "1호선" to "1",
            "2호선" to "2",
            "3호선" to "3",
            "4호선" to "4",
            "5호선" to "5",
            "6호선" to "6",
            "7호선" to "7",
            "8호선" to "8",
            "9호선" to "9",
            "인천1호선" to "인천1"
        )
    }

    private lateinit var windowManager: WindowManager
    private lateinit var fusedLocationClient: FusedLocationProviderClient
    private lateinit var repository: StationRepository
    private lateinit var routeEngine: SubwayRouteEngine

    private var overlayView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var isCollapsed = false
    private var isLinePickerOpen = false
    private var isSimulating = false
    private var currentState = SubwayRouteState()

    private val handler = Handler(Looper.getMainLooper())
    private val staleCheckRunnable = object : Runnable {
        override fun run() {
            if (!isSimulating) {
                currentState = routeEngine.markSignalWeakIfStale(currentState)
                updateOverlayUi(currentState)
            }
            handler.postDelayed(this, 10_000L)
        }
    }

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            if (isSimulating) return
            val loc = result.lastLocation ?: return
            currentState = routeEngine.onLocationUpdate(loc)
            updateOverlayUi(currentState)
            updateNotification(currentState)
        }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)
        repository = StationRepository(this)
        routeEngine = SubwayRouteEngine(repository)

        val savedLine = getSharedPreferences("subway_prefs", Context.MODE_PRIVATE)
            .getString("selected_line", "AUTO")
        routeEngine.setLockedLine(savedLine)

        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification("지하철 위치 추적 준비 중..."))
        showOverlayWindow()
        handler.postDelayed(staleCheckRunnable, 10_000L)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SET_LINE -> {
                val chosen = intent.getStringExtra(EXTRA_LINE) ?: "AUTO"
                applySelectedLine(chosen)
            }
            ACTION_START_SIMULATION -> {
                isSimulating = true
                stopLocationUpdates()
                val chosen = intent.getStringExtra(EXTRA_LINE)
                    ?: routeEngine.lockedLine
                    ?: "9호선"
                startSimulation(chosen)
            }
            else -> {
                isSimulating = false
                startLocationUpdates()
            }
        }
        return START_STICKY
    }

    private fun applySelectedLine(lineKey: String) {
        getSharedPreferences("subway_prefs", Context.MODE_PRIVATE)
            .edit()
            .putString("selected_line", lineKey)
            .apply()

        val updated = routeEngine.setLockedLine(lineKey)
        if (updated != null) {
            currentState = updated
        } else {
            val label = if (lineKey == "AUTO") "자동 감지" else "$lineKey 고정"
            currentState = currentState.copy(
                shortLine = if (lineKey == "AUTO") currentState.shortLine else lineKey,
                statusMessage = "$label 모드 · 위치 수신 대기 중"
            )
        }
        updateOverlayUi(currentState)
        updateNotification(currentState)
        if (isSimulating && lineKey != "AUTO") {
            handler.removeCallbacksAndMessages(null)
            startSimulation(lineKey)
            handler.postDelayed(staleCheckRunnable, 10_000L)
        }
    }

    @SuppressLint("MissingPermission")
    private fun startLocationUpdates() {
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 3000L)
            .setMinUpdateIntervalMillis(1500L)
            .build()
        try {
            fusedLocationClient.requestLocationUpdates(request, locationCallback, Looper.getMainLooper())
        } catch (_: SecurityException) {
            updateOverlayUi(SubwayRouteState(statusMessage = "위치 권한이 필요합니다."))
        }
    }

    private fun stopLocationUpdates() {
        fusedLocationClient.removeLocationUpdates(locationCallback)
    }

    private fun startSimulation(targetLine: String) {
        routeEngine.reset()
        routeEngine.setLockedLine(targetLine)
        val demoStations = repository.getStationsByLine(targetLine).take(8)
        var step = 0

        val simRunnable = object : Runnable {
            override fun run() {
                if (!isSimulating || demoStations.isEmpty()) return
                val st = demoStations[step % demoStations.size]
                val fakeLoc = Location("sim").apply {
                    latitude = st.lat
                    longitude = st.lng
                    speed = 14.0f
                }
                currentState = routeEngine.onLocationUpdate(fakeLoc)
                updateOverlayUi(currentState)
                updateNotification(currentState)
                step++
                handler.postDelayed(this, 2500L)
            }
        }
        handler.post(simRunnable)
    }

    @SuppressLint("ClickableViewAccessibility", "InflateParams")
    private fun showOverlayWindow() {
        if (overlayView != null) return

        val view = LayoutInflater.from(this).inflate(R.layout.layout_subway_mini_popup, null)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 40
            y = 180
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f

        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initialX + (event.rawX - initialTouchX).toInt()
                    params.y = initialY + (event.rawY - initialTouchY).toInt()
                    windowManager.updateViewLayout(view, params)
                    true
                }
                else -> false
            }
        }

        val tvLineBadge = view.findViewById<TextView>(R.id.tvLineBadge)
        val linePickerScroll = view.findViewById<HorizontalScrollView>(R.id.linePickerScroll)
        val linePickerContainer = view.findViewById<LinearLayout>(R.id.linePickerContainer)
        val routeContainer = view.findViewById<LinearLayout>(R.id.routeContainer)
        val tvStatusDetail = view.findViewById<TextView>(R.id.tvStatusDetail)
        val btnCollapse = view.findViewById<TextView>(R.id.btnCollapse)
        val btnClose = view.findViewById<TextView>(R.id.btnClose)

        // 호선 선택 칩 동적 생성 (자동, 1~9호선, 인천1호선)
        SUPPORTED_LINES.forEach { (lineKey, label) ->
            val chip = TextView(this).apply {
                text = label
                textSize = 11f
                setTextColor(Color.WHITE)
                setPadding(18, 8, 18, 8)
                background = GradientDrawable().apply {
                    cornerRadius = 16f
                    setColor(Color.parseColor("#2B3240"))
                }
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = 8 }
                layoutParams = lp
                setOnClickListener {
                    applySelectedLine(lineKey)
                    isLinePickerOpen = false
                    linePickerScroll.visibility = View.GONE
                }
            }
            linePickerContainer.addView(chip)
        }

        tvLineBadge.setOnClickListener {
            isLinePickerOpen = !isLinePickerOpen
            linePickerScroll.visibility = if (isLinePickerOpen) View.VISIBLE else View.GONE
        }

        btnCollapse.setOnClickListener {
            isCollapsed = !isCollapsed
            tvStatusDetail.visibility = if (isCollapsed) View.GONE else View.VISIBLE
            btnCollapse.text = if (isCollapsed) "+" else "—"
            routeContainer.visibility = View.VISIBLE
        }

        btnClose.setOnClickListener {
            stopSelf()
        }

        windowManager.addView(view, params)
        overlayView = view
        layoutParams = params
    }

    private fun updateOverlayUi(state: SubwayRouteState) {
        val view = overlayView ?: return
        val tvLineBadge = view.findViewById<TextView>(R.id.tvLineBadge)
        val tvDirection = view.findViewById<TextView>(R.id.tvDirection)
        val tvPrev = view.findViewById<TextView>(R.id.tvPrevStation)
        val tvCur = view.findViewById<TextView>(R.id.tvCurrentStation)
        val tvNext = view.findViewById<TextView>(R.id.tvNextStation)
        val tvStatus = view.findViewById<TextView>(R.id.tvStatusDetail)

        val baseLineText = state.shortLine.ifEmpty { "자동" }
        val lockMark = if (routeEngine.lockedLine != null) " 🔒" else " ▾"
        tvLineBadge.text = "$baseLineText$lockMark"

        val badgeBg = tvLineBadge.background as? GradientDrawable
        try {
            badgeBg?.setColor(Color.parseColor(state.lineColorHex))
        } catch (_: IllegalArgumentException) {
            badgeBg?.setColor(Color.parseColor("#0052A4"))
        }

        tvDirection.text = state.directionLabel
        tvPrev.text = state.prevStation?.name ?: "출발"
        tvCur.text = state.currentStation?.name ?: "탐색 중"
        tvNext.text = state.nextStation?.name ?: "미정"
        tvStatus.text = state.statusMessage
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, SubwayOverlayService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_directions)
            .setContentTitle("지하철 미니 전광판 실행 중")
            .setContentText(text)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "팝업 끄기", stopIntent)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(state: SubwayRouteState) {
        val nm = getSystemService(NotificationManager::class.java)
        val titleText = if (state.currentStation != null && state.nextStation != null) {
            "[${state.shortLine}] ${state.currentStation.name} → ${state.nextStation.name}"
        } else {
            state.statusMessage
        }
        nm.notify(NOTIFICATION_ID, buildNotification(titleText))
    }

    override fun onDestroy() {
        super.onDestroy()
        isSimulating = false
        handler.removeCallbacksAndMessages(null)
        stopLocationUpdates()
        overlayView?.let {
            windowManager.removeView(it)
            overlayView = null
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
