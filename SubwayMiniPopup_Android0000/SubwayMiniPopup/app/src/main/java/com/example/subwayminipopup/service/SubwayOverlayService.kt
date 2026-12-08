package com.example.subwayminipopup.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.IntentFilter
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
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.example.subwayminipopup.MainActivity
import com.example.subwayminipopup.R
import com.example.subwayminipopup.data.DestinationAlertLevel
import com.example.subwayminipopup.data.StationRepository
import com.example.subwayminipopup.data.SubwayRouteState
import com.example.subwayminipopup.location.SubwayRouteEngine
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import java.util.Locale
import kotlin.math.abs

class SubwayOverlayService : Service(), TextToSpeech.OnInitListener {

    companion object {
        const val ACTION_START = "com.example.subwayminipopup.START"
        const val ACTION_START_AUTO = "com.example.subwayminipopup.START_AUTO"
        const val ACTION_START_SIMULATION = "com.example.subwayminipopup.START_SIMULATION"
        const val ACTION_SET_LINE = "com.example.subwayminipopup.SET_LINE"
        const val ACTION_SET_DESTINATION = "com.example.subwayminipopup.SET_DESTINATION"
        const val ACTION_SET_STYLE = "com.example.subwayminipopup.SET_STYLE"
        const val ACTION_STOP = "com.example.subwayminipopup.STOP"
        const val EXTRA_LINE = "extra_line"
        const val EXTRA_DESTINATION = "extra_destination"
        private const val CHANNEL_ID = "subway_live_lockscreen_v2"
        private const val NOTIFICATION_ID = 1001

        @Volatile
        var isRunning: Boolean = false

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
            "인천1호선" to "인천1",
            "인천2호선" to "인천2"
        )
    }

    private lateinit var windowManager: WindowManager
    private lateinit var fusedLocationClient: FusedLocationProviderClient
    private lateinit var repository: StationRepository
    private lateinit var routeEngine: SubwayRouteEngine

    private var tts: TextToSpeech? = null
    private var isTtsReady = false

    private var overlayView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var isCollapsed = false
    private var isLinePickerOpen = false
    private var isSimulating = false
    private var isScreenLocked = false
    private var isReceiverRegistered = false
    private var previewOffset = 0
    private var lastAlertKey: String = ""
    private var currentState = SubwayRouteState()

    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    isScreenLocked = true
                    overlayView?.visibility = View.GONE
                    updateNotification(currentState)
                }
                Intent.ACTION_USER_PRESENT -> {
                    isScreenLocked = false
                    overlayView?.visibility = View.VISIBLE
                    updateNotification(currentState)
                }
                Intent.ACTION_SCREEN_ON -> {
                    val km = getSystemService(KeyguardManager::class.java)
                    if (km != null && !km.isKeyguardLocked) {
                        isScreenLocked = false
                        overlayView?.visibility = View.VISIBLE
                        updateNotification(currentState)
                    }
                }
            }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val previewResetRunnable = Runnable {
        previewOffset = 0
        updateOverlayUi(currentState)
    }
    private val staleCheckRunnable = object : Runnable {
        override fun run() {
            if (!isSimulating) {
                currentState = routeEngine.markSignalWeakIfStale(currentState)
                updateOverlayUi(routeEngine.getPreviewState(currentState, previewOffset))
            }
            handler.postDelayed(this, 10_000L)
        }
    }

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            if (isSimulating) return
            val loc = result.lastLocation ?: return
            val wasLocked = routeEngine.lockedLine != null
            currentState = routeEngine.onLocationUpdate(loc)
            if (wasLocked && routeEngine.lockedLine == null) {
                getSharedPreferences("subway_prefs", Context.MODE_PRIVATE)
                    .edit().putString("selected_line", "AUTO").apply()
            }
            handleDestinationAlert(currentState)
            updateOverlayUi(routeEngine.getPreviewState(currentState, previewOffset))
            updateNotification(currentState)
        }
    }

    override fun onCreate() {
        super.onCreate()
        val hasFine = androidx.core.content.ContextCompat.checkSelfPermission(
            this, android.Manifest.permission.ACCESS_FINE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!hasFine || !android.provider.Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }

        isRunning = true
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)
        repository = StationRepository(this)
        routeEngine = SubwayRouteEngine(repository)
        tts = TextToSpeech(this, this)

        val prefs = getSharedPreferences("subway_prefs", Context.MODE_PRIVATE)
        routeEngine.setLockedLine(prefs.getString("selected_line", "AUTO"))
        routeEngine.destinationStationName = prefs.getString("destination_station", null)

        try {
            createNotificationChannel()
            startForeground(NOTIFICATION_ID, buildNotification("지하철 위치 추적 준비 중..."))
            showOverlayWindow()
            applyPopupStyle()
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            registerReceiver(screenStateReceiver, filter)
            isReceiverRegistered = true
            handler.postDelayed(staleCheckRunnable, 10_000L)
        } catch (_: Exception) {
            isRunning = false
            stopSelf()
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val res = tts?.setLanguage(Locale.KOREAN)
            isTtsReady = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!isRunning) {
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SET_LINE -> {
                val chosen = intent.getStringExtra(EXTRA_LINE) ?: "AUTO"
                applySelectedLine(chosen)
            }
            ACTION_SET_DESTINATION -> {
                val dest = intent.getStringExtra(EXTRA_DESTINATION)
                routeEngine.destinationStationName = dest?.takeIf { it.isNotBlank() }
                lastAlertKey = ""
                routeEngine.recomputeLastState()?.let {
                    currentState = it
                    updateOverlayUi(routeEngine.getPreviewState(currentState, previewOffset))
                    updateNotification(currentState)
                }
            }
            ACTION_SET_STYLE -> {
                applyPopupStyle()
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

    private fun applyPopupStyle() {
        val view = overlayView ?: return
        val prefs = getSharedPreferences("subway_prefs", Context.MODE_PRIVATE)
        val alphaPct = prefs.getInt("popup_alpha", 92).coerceIn(50, 100)
        val textScale = prefs.getFloat("popup_scale", 1.0f).coerceIn(0.85f, 1.25f)

        view.alpha = alphaPct / 100f
        view.findViewById<TextView>(R.id.tvPrevStation).textSize = 12f * textScale
        view.findViewById<TextView>(R.id.tvCurrentStation).textSize = 15.5f * textScale
        view.findViewById<TextView>(R.id.tvNextStation).textSize = 13f * textScale
    }

    private fun applySelectedLine(lineKey: String) {
        getSharedPreferences("subway_prefs", Context.MODE_PRIVATE)
            .edit()
            .putString("selected_line", lineKey)
            .apply()

        previewOffset = 0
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
        if (::fusedLocationClient.isInitialized) {
            fusedLocationClient.removeLocationUpdates(locationCallback)
        }
    }

    private fun startSimulation(targetLine: String) {
        routeEngine.reset()
        routeEngine.setLockedLine(targetLine)
        val demoStations = repository.getStationsByLine(targetLine).take(10)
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
                handleDestinationAlert(currentState)
                updateOverlayUi(routeEngine.getPreviewState(currentState, previewOffset))
                updateNotification(currentState)
                step++
                handler.postDelayed(this, 2500L)
            }
        }
        handler.post(simRunnable)
    }

    private fun handleDestinationAlert(state: SubwayRouteState) {
        if (state.alertLevel == DestinationAlertLevel.NONE) return
        val curName = state.currentStation?.name ?: return
        val key = "${state.alertLevel.name}_$curName"
        if (key == lastAlertKey) return
        lastAlertKey = key

        val prefs = getSharedPreferences("subway_prefs", Context.MODE_PRIVATE)
        val vibrateEnabled = prefs.getBoolean("alert_vibrate", true)
        val ttsEnabled = prefs.getBoolean("alert_tts", false)

        if (vibrateEnabled) {
            val isDouble = state.alertLevel == DestinationAlertLevel.ARRIVED ||
                state.alertLevel == DestinationAlertLevel.ARRIVED_TRANSFER
            triggerVibration(isDouble)
        }
        if (ttsEnabled && isTtsReady) {
            val targetLine = state.nextTransferTargetLine ?: ""
            val bound = state.nextTransferBound?.let { " $it" } ?: ""
            val doorSpeech = state.fastTransferDoor?.let { " 빠른 환승은 ${it}번 문입니다." } ?: ""
            val speech = when (state.alertLevel) {
                DestinationAlertLevel.ONE_STOP_BEFORE_TRANSFER ->
                    "다음 역은 환승역인 ${state.nextStation?.name ?: ""}역입니다. ${targetLine}${bound} 환승을 준비하세요.${doorSpeech}"
                DestinationAlertLevel.ARRIVED_TRANSFER ->
                    "이번 역은 환승역인 ${curName}역입니다. ${targetLine}${bound}으로 갈아타세요."
                DestinationAlertLevel.ONE_STOP_BEFORE ->
                    "다음 역은 목적지인 ${state.nextStation?.name ?: ""}역입니다. 내리실 준비를 하세요."
                DestinationAlertLevel.ARRIVED ->
                    "이번 역은 목적지인 ${curName}역입니다. 하차하세요."
                else -> ""
            }
            if (speech.isNotEmpty()) {
                tts?.speak(speech, TextToSpeech.QUEUE_FLUSH, null, key)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun triggerVibration(isArrival: Boolean) {
        val pattern = if (isArrival) longArrayOf(0, 350, 150, 350) else longArrayOf(0, 250)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = getSystemService(VibratorManager::class.java)
            vm?.defaultVibrator?.vibrate(VibrationEffect.createWaveform(pattern, -1))
        } else {
            @Suppress("DEPRECATION")
            val v = getSystemService(Vibrator::class.java)
            v?.vibrate(VibrationEffect.createWaveform(pattern, -1))
        }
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
            val prefs = getSharedPreferences("subway_prefs", Context.MODE_PRIVATE)
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getInt("popup_x", 40)
            y = prefs.getInt("popup_y", 180)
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
                MotionEvent.ACTION_UP -> {
                    getSharedPreferences("subway_prefs", Context.MODE_PRIVATE)
                        .edit()
                        .putInt("popup_x", params.x)
                        .putInt("popup_y", params.y)
                        .apply()
                    true
                }
                else -> false
            }
        }

        val tvLineBadge = view.findViewById<TextView>(R.id.tvLineBadge)
        val linePickerScroll = view.findViewById<HorizontalScrollView>(R.id.linePickerScroll)
        val linePickerContainer = view.findViewById<LinearLayout>(R.id.linePickerContainer)
        val routeContainer = view.findViewById<LinearLayout>(R.id.routeContainer)
        val progressTransit = view.findViewById<ProgressBar>(R.id.progressTransit)
        val tvPrev = view.findViewById<TextView>(R.id.tvPrevStation)
        val tvArrowPrev = view.findViewById<TextView>(R.id.tvArrowPrev)
        val tvStatusDetail = view.findViewById<TextView>(R.id.tvStatusDetail)
        val btnTtsToggle = view.findViewById<TextView>(R.id.btnTtsToggle)
        val btnReverse = view.findViewById<TextView>(R.id.btnReverse)
        val btnCollapse = view.findViewById<TextView>(R.id.btnCollapse)
        val btnClose = view.findViewById<TextView>(R.id.btnClose)

        fun refreshTtsIcon() {
            val on = getSharedPreferences("subway_prefs", Context.MODE_PRIVATE).getBoolean("alert_tts", false)
            btnTtsToggle.text = if (on) "🔊" else "🔇"
        }
        refreshTtsIcon()
        btnTtsToggle.setOnClickListener {
            val prefs = getSharedPreferences("subway_prefs", Context.MODE_PRIVATE)
            val next = !prefs.getBoolean("alert_tts", false)
            prefs.edit().putBoolean("alert_tts", next).apply()
            refreshTtsIcon()
        }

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

        btnReverse.setOnClickListener {
            previewOffset = 0
            routeEngine.reverseDirection()?.let {
                currentState = it
                updateOverlayUi(currentState)
                updateNotification(currentState)
            }
        }

        // 역 구간 좌우 스와이프 시 앞뒤 역 미리보기 (10초 후 현위치 자동 복귀)
        var swipeStartX = 0f
        var swipeStartY = 0f
        var dragStartWinX = 0
        var dragStartWinY = 0
        var isDraggingWindow = false

        routeContainer.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    swipeStartX = event.rawX
                    swipeStartY = event.rawY
                    dragStartWinX = params.x
                    dragStartWinY = params.y
                    isDraggingWindow = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - swipeStartX
                    val dy = event.rawY - swipeStartY
                    if (!isDraggingWindow && abs(dy) > 25 && abs(dy) > abs(dx)) {
                        isDraggingWindow = true
                    }
                    if (isDraggingWindow) {
                        params.x = dragStartWinX + dx.toInt()
                        params.y = dragStartWinY + dy.toInt()
                        windowManager.updateViewLayout(view, params)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val dx = event.rawX - swipeStartX
                    val dy = event.rawY - swipeStartY
                    if (!isDraggingWindow && abs(dx) > 40 && abs(dx) > abs(dy)) {
                        if (dx < 0) previewOffset += 1 else previewOffset -= 1
                        handler.removeCallbacks(previewResetRunnable)
                        if (previewOffset != 0) {
                            handler.postDelayed(previewResetRunnable, 10_000L)
                        }
                        updateOverlayUi(routeEngine.getPreviewState(currentState, previewOffset))
                    } else if (!isDraggingWindow && abs(dx) < 15 && abs(dy) < 15 && previewOffset != 0) {
                        // 미리보기 중 역 구간을 한 번 탭하면 즉시 현위치로 복귀
                        handler.removeCallbacks(previewResetRunnable)
                        previewOffset = 0
                        updateOverlayUi(currentState)
                    }
                    true
                }
                else -> false
            }
        }

        btnCollapse.setOnClickListener {
            isCollapsed = !isCollapsed
            val vis = if (isCollapsed) View.GONE else View.VISIBLE
            tvStatusDetail.visibility = vis
            progressTransit.visibility = vis
            tvPrev.visibility = vis
            tvArrowPrev.visibility = vis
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
        val tvLiveDot = view.findViewById<TextView>(R.id.tvLiveDot)
        val tvDirection = view.findViewById<TextView>(R.id.tvDirection)
        val btnTtsToggle = view.findViewById<TextView>(R.id.btnTtsToggle)
        val ttsOn = getSharedPreferences("subway_prefs", Context.MODE_PRIVATE).getBoolean("alert_tts", false)
        btnTtsToggle.text = if (ttsOn) "🔊" else "🔇"
        tvLiveDot.setTextColor(
            when {
                state.isPreviewMode -> Color.parseColor("#60A5FA")
                state.isSignalWeak -> Color.parseColor("#FBBF24")
                else -> Color.parseColor("#4ADE80")
            }
        )
        val tvPrev = view.findViewById<TextView>(R.id.tvPrevStation)
        val tvCur = view.findViewById<TextView>(R.id.tvCurrentStation)
        val tvNext = view.findViewById<TextView>(R.id.tvNextStation)
        val progressBar = view.findViewById<ProgressBar>(R.id.progressTransit)
        val tvStatus = view.findViewById<TextView>(R.id.tvStatusDetail)

        val baseLineText = state.shortLine.ifEmpty { "자동" }
        val lockMark = if (routeEngine.lockedLine != null) " 🔒" else " ▾"
        tvLineBadge.text = "$baseLineText$lockMark"

        val badgeBg = tvLineBadge.background as? GradientDrawable
        val lineColor = try {
            Color.parseColor(state.lineColorHex)
        } catch (_: IllegalArgumentException) {
            Color.parseColor("#0052A4")
        }
        badgeBg?.setColor(lineColor)

        tvDirection.text = state.directionLabel
        tvPrev.text = state.prevStation?.name ?: "출발"
        tvCur.text = state.currentStation?.name ?: "탐색 중"
        tvNext.text = state.nextStation?.name ?: "미정"
        tvStatus.text = state.statusMessage

        progressBar.progress = if (state.isPreviewMode) 100 else state.progressPercent

        // 목적지 알림 시 텍스트 강조
        progressBar.progressTintList = android.content.res.ColorStateList.valueOf(lineColor)
        tvStatus.setTextColor(
            when (state.alertLevel) {
                DestinationAlertLevel.ARRIVED -> Color.parseColor("#4ADE80")
                DestinationAlertLevel.ARRIVED_TRANSFER -> Color.parseColor("#38BDF8")
                DestinationAlertLevel.ONE_STOP_BEFORE,
                DestinationAlertLevel.ONE_STOP_BEFORE_TRANSFER -> Color.parseColor("#FBBF24")
                DestinationAlertLevel.NONE -> if (state.isPreviewMode) Color.parseColor("#93C5FD") else Color.parseColor("#94A3B8")
            }
        )
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "지하철 실시간 전광판 (잠금화면/AOD)",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(
        title: String,
        body: String = "",
        progress: Int = 0,
        showProgress: Boolean = false
    ): Notification {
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

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_directions)
            .setContentTitle(title)
            .setContentText(body.ifEmpty { title })
            .setSubText(if (isScreenLocked) "잠금화면·AOD 모드" else "미니 팝업 실행 중")
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "종료", stopIntent)

        if (body.isNotEmpty()) {
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(body))
        }
        if (showProgress && progress in 1..99) {
            builder.setProgress(100, progress, false)
        }
        return builder.build()
    }

    private fun updateNotification(state: SubwayRouteState) {
        val nm = getSystemService(NotificationManager::class.java)
        val lineTag = if (state.shortLine.isNotEmpty()) "[${state.shortLine}] " else ""
        val title = when {
            state.currentStation != null && state.nextStation != null ->
                "${lineTag}${state.currentStation.name} ▸ ${state.nextStation.name}"
            state.currentStation != null ->
                "${lineTag}${state.currentStation.name}역"
            else -> "지하철 미니 전광판"
        }
        val body = buildString {
            if (state.directionLabel.isNotEmpty()) append(state.directionLabel)
            if (state.statusMessage.isNotEmpty()) {
                if (isNotEmpty()) append(" · ")
                append(state.statusMessage)
            }
        }
        nm.notify(
            NOTIFICATION_ID,
            buildNotification(
                title = title,
                body = body,
                progress = state.progressPercent,
                showProgress = state.nextStation != null
            )
        )
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        isSimulating = false
        if (isReceiverRegistered) {
            try {
                unregisterReceiver(screenStateReceiver)
            } catch (_: Exception) {}
            isReceiverRegistered = false
        }
        handler.removeCallbacksAndMessages(null)
        stopLocationUpdates()
        tts?.stop()
        tts?.shutdown()
        overlayView?.let {
            windowManager.removeView(it)
            overlayView = null
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
