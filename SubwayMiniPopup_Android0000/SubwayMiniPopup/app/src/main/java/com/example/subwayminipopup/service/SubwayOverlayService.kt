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

        val updated = routeEngine.
