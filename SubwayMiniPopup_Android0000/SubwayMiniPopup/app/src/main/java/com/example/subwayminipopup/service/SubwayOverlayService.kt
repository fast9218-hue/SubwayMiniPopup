package com.example.subwayminipopup.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioAttributes
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.widget.Toast
import android.provider.Settings
import android.speech.tts.TextToSpeech
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.subwayminipopup.bus.BusApi
import com.example.subwayminipopup.bus.BusRide
import com.example.subwayminipopup.bus.BusLegTracker
import com.example.subwayminipopup.bus.MyTrip
import com.example.subwayminipopup.bus.TripLeg
import com.example.subwayminipopup.data.AppPrefs
import com.example.subwayminipopup.data.CrashLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import com.example.subwayminipopup.data.Commute
import com.example.subwayminipopup.data.TripExtras
import com.example.subwayminipopup.data.DestinationAlertLevel
import com.example.subwayminipopup.data.Fix
import com.example.subwayminipopup.data.Station
import com.example.subwayminipopup.data.StationLoader
import com.example.subwayminipopup.data.StationRepository
import com.example.subwayminipopup.data.SubwayRouteState
import com.example.subwayminipopup.location.SubwayPathFinder
import com.example.subwayminipopup.location.SubwayRouteEngine
import com.example.subwayminipopup.location.TrainMotionDetector
import com.example.subwayminipopup.widget.CommuteWidget
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import java.util.Locale

/** 서비스 ↔ 앱 화면 실시간 공유 상태 (같은 프로세스) */
object LiveStore {
    var state by mutableStateOf<SubwayRouteState?>(null)
    var running by mutableStateOf(false)
    var simulating by mutableStateOf(false)
    /** 팝업에서 호선을 바꾸거나 환승으로 자동 변경됐을 때 앱 화면에 반영 */
    var selectedLine by mutableStateOf<String?>(null)
    /** 내가 정한 길 안내 중: 길 이름 / 지금 구간 번호(0부터) */
    var tripName by mutableStateOf<String?>(null)
    /** 사용자가 ✕로 전광판만 닫음 (안내는 계속) */
    var popupClosed by mutableStateOf(false)
    var tripLeg by mutableStateOf(0)
    var tripLegs by mutableStateOf<List<String>>(emptyList())
}

class SubwayOverlayService : Service(), TextToSpeech.OnInitListener, OverlayController.Listener {

    companion object {
        const val ACTION_START = "com.example.subwayminipopup.START"
        const val ACTION_START_AUTO = "com.example.subwayminipopup.START_AUTO"
        const val ACTION_START_SIMULATION = "com.example.subwayminipopup.START_SIMULATION"
        /** 출퇴근 자동: 켜고 첫 위치로 집/회사 중 목적지 다시 고름 */
        const val ACTION_START_COMMUTE = "com.example.subwayminipopup.START_COMMUTE"
        const val ACTION_STOP = "com.example.subwayminipopup.STOP"
        /** 버스 타고 가기 시작 (탈 버스·정류장은 AppPrefs.busRide에 미리 저장) */
        const val ACTION_START_BUS = "com.example.subwayminipopup.START_BUS"
        /** 버스 안내만 끝내고 지하철 안내로 */
        const val ACTION_STOP_BUS = "com.example.subwayminipopup.STOP_BUS"
        /** 내가 정한 길 안내 시작 (길은 AppPrefs.activeTrip에 미리 저장) */
        const val ACTION_START_TRIP = "com.example.subwayminipopup.START_TRIP"
        /** 다음 구간으로 넘기기 */
        const val ACTION_NEXT_LEG = "com.example.subwayminipopup.NEXT_LEG"
        /** 길 안내 끝내기 (지하철 안내로) */
        const val ACTION_STOP_TRIP = "com.example.subwayminipopup.STOP_TRIP"
        const val ACTION_SET_LINE = "com.example.subwayminipopup.SET_LINE"
        const val ACTION_SET_DESTINATION = "com.example.subwayminipopup.SET_DESTINATION"
        const val ACTION_SET_STYLE = "com.example.subwayminipopup.SET_STYLE"
        const val ACTION_SET_ALERTS = "com.example.subwayminipopup.SET_ALERTS"
        const val ACTION_SET_ROUTE_MODE = "com.example.subwayminipopup.SET_ROUTE_MODE"
        const val ACTION_REVERSE = "com.example.subwayminipopup.REVERSE"
        const val ACTION_DISMISS_ALERT = "com.example.subwayminipopup.DISMISS_ALERT"
        /** 팝업 다시 띄우기 (접힌 것도 펼침) */
        const val ACTION_SHOW_POPUP = "com.example.subwayminipopup.SHOW_POPUP"
        /** 팝업이 숨어 있으면 보이게만 (앱 화면을 열 때) */
        const val ACTION_ENSURE_POPUP = "com.example.subwayminipopup.ENSURE_POPUP"
        const val EXTRA_LINE = "extra_line"
        const val EXTRA_DESTINATION = "extra_destination"

        private const val TICK_MS = 5_000L
        /** 구간 내릴 곳에 도착하고 이만큼 지나면 다음 구간으로 */
        private const val LEG_SWITCH_MS = 20_000L
        /** 위치 확인 간격 (배터리 아끼기) */
        private const val INTERVAL_NEAR_MS = 2_000L
        private const val INTERVAL_SEARCH_MS = 3_000L
        private const val INTERVAL_FREE_MS = 4_000L
        private const val INTERVAL_FAR_MS = 6_000L
        private const val INTERVAL_IDLE_MS = 10_000L
        /** 덜 자주로 바꾸는 건 이 시간이 지나야 (자주 바뀌지 않게) */
        private const val INTERVAL_RELAX_MS = 20_000L
        /** 오래 가만히 있음 → 더 드물게 */
        private const val STILL_IDLE_MS = 3 * 60_000L
        private const val PREVIEW_RESET_MS = 10_000L
        private const val ALERT_REPEAT_MS = 30 * 60_000L

        @Volatile
        var isRunning = false
            private set

        /** 앱 화면 → 서비스 명령. 시작 명령만 포그라운드 서비스로 띄우고, 나머지는 실행 중일 때만 전달 */
        fun send(context: Context, action: String, extra: String? = null) {
            val i = Intent(context, SubwayOverlayService::class.java).setAction(action)
            when (action) {
                ACTION_SET_LINE -> i.putExtra(EXTRA_LINE, extra)
                ACTION_SET_DESTINATION -> i.putExtra(EXTRA_DESTINATION, extra)
            }
            if (action == ACTION_START || action == ACTION_START_SIMULATION || action == ACTION_START_AUTO ||
                action == ACTION_START_COMMUTE || action == ACTION_START_BUS || action == ACTION_START_TRIP
            ) {
                ContextCompat.startForegroundService(context, i)
            } else if (isRunning) {
                context.startService(i)
            }
        }

        fun hasLocationPermission(ctx: Context): Boolean =
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }

    private lateinit var prefs: AppPrefs
    private lateinit var repo: StationRepository
    private lateinit var engine: SubwayRouteEngine
    private var overlay: OverlayController? = null
    private var fused: FusedLocationProviderClient? = null
    private var locationManager: LocationManager? = null
    private var updatesActive = false
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val handler = Handler(Looper.getMainLooper())
    private var state: SubwayRouteState? = null
    private var previewOffset = 0
    private var simulating = false
    private var simSteps: List<SimStep> = emptyList()
    private var simIndex = 0
    private var screenLocked = false
    /** ✕로 전광판만 닫았으면 자동으로 다시 띄우지 않음 (안내는 계속). 직접 '전광판 보이기'나 새로 켤 때만 다시 */
    private var popupClosed = false
        set(v) {
            field = v
            LiveStore.popupClosed = v
        }
    private var receiverRegistered = false
    /** 같은 알림 중복 방지 (30분 지나면 다시 울릴 수 있음) */
    private val firedAlertKeys = HashMap<String, Long>()
    private var lastAnnouncedStationId: String? = null
    private var lastNotifiedKey = ""

    // 지하 정거장 세기 (움직임 감지)
    private var sensorManager: SensorManager? = null
    private var motionSensor: Sensor? = null
    private val gravity = FloatArray(3)
    private var gravityReady = false
    private val detector = TrainMotionDetector { e -> engine.onMotionEvent(e) }

    // 배터리 아끼기
    private var intervalMs = INTERVAL_NEAR_MS
    private var intervalChangedAt = 0L

    /** 출퇴근 자동: 첫 위치를 받으면 집/회사 중 목적지 다시 고르기 */
    private var pendingCommuteCheck = false

    /** 버스 타고 가는 중이면 지하철 계산 대신 이걸로 */
    private var bus: BusLegTracker? = null

    /** 내가 정한 길 (버스·지하철 이어서) */
    private var trip: MyTrip? = null
    private var legIndex = 0
    private var legDoneAt = 0L
    /** 지하철 구간에서 사용자가 정한 환승역 (그 구간 도착역에만) */
    private var tripVia: List<String>? = null
    private var tripViaDest: String? = null
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var busArrivalAt = 0L
    private var busArrivalCount = 0

    private fun now() = System.currentTimeMillis()

    // ───────────────────────── 생명주기 ─────────────────────────

    override fun onCreate() {
        super.onCreate()
        prefs = AppPrefs(this)
        repo = StationLoader.get(this)
        TripExtras.init(this)
        engine = SubwayRouteEngine(repo).apply {
            alertStopsBefore = prefs.alertStopsBefore
            onLockChanged = { key ->
                val v = key ?: AppPrefs.AUTO
                prefs.selectedLine = v
                LiveStore.selectedLine = v
            }
        }
        CrashLog.install(this)
        Notifier.ensureChannels(this)
        if (!startForegroundSafely()) {
            // 휴대폰이 멈춘 뒤 다시 살리려 했는데 막힘 → 켜 두던 중이었으면 '눌러서 다시 켜기' 알림
            if (prefs.serviceWanted) Notifier.postRestartPrompt(this)
            stopSelf()
            return
        }
        prefs.serviceWanted = true
        getSystemService(android.app.NotificationManager::class.java)?.cancel(Notifier.ID_RESTART)
        isRunning = true
        LiveStore.running = true
        engine.setLockedFamily(prefs.selectedLine, now())
        engine.setRouteMode(prefs.routeMode, now())
        engine.viaFor = { d ->
            if (tripVia != null && StationRepository.cleanName(d) == tripViaDest) tripVia else prefs.routeVia(d)
        }
        engine.setDestination(prefs.destination, now())
        tts = TextToSpeech(this, this)
        ensureOverlay()
        registerScreenReceiver()
        engine.motionCounting = prefs.motionCounting
        if (prefs.motionCounting) startMotion()
        handler.postDelayed(tickRunnable, TICK_MS)
        CommuteWidget.pushState(this, null, running = true)
    }

    private fun startForegroundSafely(): Boolean = try {
        val n = Notifier.buildLive(this, null, screenLocked = false, simulating = false)
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
        ServiceCompat.startForeground(this, Notifier.ID_LIVE, n, type)
        true
    } catch (e: Exception) {
        // 위치 권한이 없거나 백그라운드 시작 제한 → 조용히 종료 (앱이 죽지 않도록)
        false
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!isRunning) {
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_STOP -> {
                prefs.busRide = null
                clearTrip()
                prefs.serviceWanted = false
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START_TRIP -> {
                popupClosed = false
                ensureOverlay()
                if (simulating) stopSimulation()
                startTrip()
                startLocationUpdates()
                Notifier.cancelBoarding(this)
            }
            ACTION_NEXT_LEG -> if (trip != null) advanceLeg(manual = true)
            ACTION_STOP_TRIP -> {
                clearTrip()
                if (bus != null) stopBus() else publish(engine.recompute(now()) ?: state ?: SubwayRouteState())
            }
            ACTION_START_BUS -> {
                popupClosed = false
                ensureOverlay()
                if (simulating) stopSimulation()
                clearTrip()
                startBus()
                startLocationUpdates()
                Notifier.cancelBoarding(this)
            }
            ACTION_STOP_BUS -> stopBus()
            ACTION_SET_LINE -> applyLine(intent.getStringExtra(EXTRA_LINE) ?: AppPrefs.AUTO)
            ACTION_SET_DESTINATION -> applyDestination(intent.getStringExtra(EXTRA_DESTINATION))
            ACTION_SET_STYLE -> {
                ensureOverlay()
                overlay?.applyStyle()
            }
            ACTION_SET_ALERTS -> {
                engine.alertStopsBefore = prefs.alertStopsBefore
                engine.motionCounting = prefs.motionCounting
                if (prefs.motionCounting) startMotion() else stopMotion()
                engine.recompute(now())?.let { publish(it) }
                state?.let { adjustInterval(it, force = true) }
            }
            ACTION_SET_ROUTE_MODE -> {
                // 고르는 방식이나 '고정한 길'이 바뀜 → 다시 계산
                firedAlertKeys.clear()
                engine.setRouteMode(prefs.routeMode, now())
                engine.refreshRoute(now())?.let { publish(it) }
            }
            ACTION_REVERSE -> onReverse()
            ACTION_DISMISS_ALERT -> {
                Notifier.cancelAlert(this)
                tts?.stop()
            }
            ACTION_SHOW_POPUP, ACTION_ENSURE_POPUP -> {
                screenLocked = false
                // 앱을 열 때(ENSURE)는 닫아 둔 전광판을 그대로 둠, '전광판 보이기'(SHOW)를 누르면 다시 띄움
                if (intent.action == ACTION_SHOW_POPUP && popupClosed) {
                    popupClosed = false
                    updateNotification(state, force = true)
                }
                ensureOverlay()
                overlay?.reveal(expand = intent.action == ACTION_SHOW_POPUP)
                state?.let { overlay?.render(it, prefs.alertTts) }
            }
            ACTION_START_SIMULATION -> {
                popupClosed = false
                ensureOverlay()
                startSimulation()
            }
            else -> { // START, START_AUTO, START_COMMUTE, 시스템 재시작(null)
                if (intent?.action == ACTION_START_COMMUTE) pendingCommuteCheck = true
                // 직접 켰으면 닫아 둔 전광판도 다시 (탑승 감지로 저절로 켜진 건 그대로)
                if (intent?.action == ACTION_START || intent?.action == ACTION_START_COMMUTE) popupClosed = false
                ensureOverlay()
                if (simulating) stopSimulation()
                when {
                    // 시스템이 다시 살렸는데 정한 길·버스 안내 중이었으면 이어서
                    intent?.action == null && prefs.activeTrip != null && trip == null -> startTrip()
                    intent?.action == null && prefs.busRide != null && bus == null -> startBus()
                    // 지하철을 직접 켠 경우에만 버스·길 안내를 끝냄 (탑승 감지 자동 켜기는 버스에서도 와서 무시)
                    intent?.action == ACTION_START || intent?.action == ACTION_START_COMMUTE -> {
                        clearTrip()
                        if (bus != null) stopBus(publishSubway = false)
                    }
                }
                startLocationUpdates()
                Notifier.cancelBoarding(this)
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        isRunning = false
        LiveStore.running = false
        LiveStore.simulating = false
        simulating = false
        handler.removeCallbacksAndMessages(null)
        io.cancel()
        stopLocationUpdates()
        stopMotion()
        CommuteWidget.pushState(this, null, running = false)
        if (receiverRegistered) {
            runCatching { unregisterReceiver(screenReceiver) }
            receiverRegistered = false
        }
        tts?.stop()
        tts?.shutdown()
        tts = null
        overlay?.remove()
        overlay = null
        Notifier.cancelAlert(this)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    /** 팝업을 붙인 시각 (붙은 직후엔 아직 화면에 안 붙었다고 나올 수 있어서) */
    private var overlayAt = 0L

    private fun ensureOverlay() {
        if (popupClosed) return
        if (overlay == null && Settings.canDrawOverlays(this)) {
            val o = OverlayController(this, prefs, repo.families, this)
            try {
                o.show()
                overlay = o
                overlayAt = now()
                state?.let { o.render(it, prefs.alertTts) }
            } catch (_: Exception) {
                // 팝업 권한이 막혀도 알림·진동·음성 안내는 계속 동작
            }
        }
    }

    // ───────────────────────── 위치 ─────────────────────────

    private val fusedCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            result.lastLocation?.let { onLocation(it) }
        }
    }

    private val frameworkListener = object : LocationListener {
        override fun onLocationChanged(location: Location) = onLocation(location)

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
    }

    @SuppressLint("MissingPermission")
    private fun startLocationUpdates() {
        if (updatesActive) return
        if (!hasLocationPermission(this)) {
            publish(SubwayRouteState(statusMessage = "위치 권한이 필요합니다. 앱에서 권한을 허용해 주세요."))
            return
        }
        updatesActive = true
        try {
            val client = LocationServices.getFusedLocationProviderClient(this)
            fused = client
            val req = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, intervalMs)
                .setMinUpdateIntervalMillis((intervalMs / 2).coerceAtLeast(1_000L))
                .setWaitForAccurateLocation(false)
                .build()
            client.requestLocationUpdates(req, fusedCallback, Looper.getMainLooper())
                .addOnFailureListener { startFrameworkUpdates() }
            client.lastLocation.addOnSuccessListener { loc ->
                if (loc != null && state?.currentStation == null && !simulating) onLocation(loc)
            }
        } catch (e: Exception) {
            // 구글 플레이 서비스가 없는 기기 → 안드로이드 기본 위치로 대체
            startFrameworkUpdates()
        }
    }

    @SuppressLint("MissingPermission")
    private fun startFrameworkUpdates() {
        val lm = getSystemService(LocationManager::class.java) ?: return
        locationManager = lm
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            try {
                if (lm.isProviderEnabled(p)) lm.requestLocationUpdates(p, intervalMs, 0f, frameworkListener, Looper.getMainLooper())
            } catch (_: Exception) {
            }
        }
    }

    private fun stopLocationUpdates() {
        fused?.removeLocationUpdates(fusedCallback)
        locationManager?.let { lm -> runCatching { lm.removeUpdates(frameworkListener) } }
        fused = null
        locationManager = null
        updatesActive = false
    }

    private fun onLocation(loc: Location) {
        if (simulating) return
        val fix = Fix(
            lat = loc.latitude,
            lng = loc.longitude,
            timeMs = now(),
            speedMps = if (loc.hasSpeed()) loc.speed else null,
            bearingDeg = if (loc.hasBearing()) loc.bearing else null,
            accuracyM = if (loc.hasAccuracy()) loc.accuracy else null,
        )
        bus?.let { b ->
            publish(b.onFix(fix))
            return
        }
        if (pendingCommuteCheck) {
            pendingCommuteCheck = false
            val home = prefs.homeStation
            val work = prefs.workStation
            Commute.byLocation(repo, home, work, fix.lat, fix.lng)?.let { target ->
                val dest = Commute.destinationFor(target, home, work)
                if (dest != null && dest != prefs.destination) {
                    prefs.destination = dest
                    prefs.pushRecent(dest)
                    engine.setDestination(dest, fix.timeMs)
                    firedAlertKeys.clear()
                }
            }
        }
        publish(engine.onFix(fix, fix.timeMs))
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            restoreOverlayIfNeeded()
            val b = bus
            if (b != null) {
                b.tick(now())?.let { publish(it) }
                fetchBusArrival(b)
            } else if (!simulating) {
                engine.onMotionStatus(detector.isMoving, detector.lastSampleMs)
                engine.tick(now())?.let { publish(it) }
            }
            state?.let { maybeAdvanceLeg(it) }
            handler.postDelayed(this, TICK_MS)
        }
    }

    /**
     * 화면이 켜져 있고 잠금이 풀려 있는데 팝업이 숨어 있으면 다시 보이게.
     * (휴대폰에 따라 '잠금 풀림' 신호가 안 오는 경우가 있어서 5초마다 확인)
     * 팝업 권한을 나중에 허용한 경우에도 여기서 팝업이 새로 생깁니다.
     */
    private fun restoreOverlayIfNeeded() {
        val interactive = getSystemService(PowerManager::class.java)?.isInteractive ?: true
        val locked = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked ?: false
        if (!interactive || locked) return
        if (screenLocked) {
            screenLocked = false
            updateNotification(state, force = true)
        }
        // 휴대폰(시스템 화면)이 팝업 창을 떼어 버렸으면 새로 붙임
        val o = overlay
        if (o != null && !o.isAttached && now() - overlayAt > 4_000L) {
            o.remove()
            overlay = null
        }
        ensureOverlay()
        overlay?.setVisible(true)
    }

    // ───────────────────────── 상태 반영 ─────────────────────────

    private fun publish(s: SubwayRouteState) {
        state = s
        LiveStore.state = s
        overlay?.render(previewOf(s), prefs.alertTts)
        updateNotification(s)
        handleAlert(s)
        handleLastTrain(s)
        announceStation(s)
        adjustInterval(s)
        CommuteWidget.pushState(this, s, running = true)
        maybeAdvanceLeg(s)
    }

    private fun updateNotification(s: SubwayRouteState?, force: Boolean = false) {
        val key = listOf(
            s?.currentStation?.id, s?.nextStation?.id, s?.progressPercent?.div(5), s?.statusMessage,
            s?.remainingStops, s?.etaText, s?.directionLabel, s?.quickExit, s?.lastTrainNote, screenLocked, simulating,
        ).joinToString("|")
        if (!force && key == lastNotifiedKey) return
        lastNotifiedKey = key
        try {
            getSystemService(NotificationManager::class.java)
                ?.notify(Notifier.ID_LIVE, Notifier.buildLive(this, s, screenLocked, simulating))
        } catch (_: SecurityException) {
        }
    }

    private fun handleAlert(s: SubwayRouteState) {
        val level = s.alertLevel
        if (s.likelyAtDestination && !s.isPreviewMode) {
            handleLikelyArrival(s)
            return
        }
        if (level == DestinationAlertLevel.NONE || s.isPreviewMode) return
        val station = s.currentStation?.cleanName ?: return
        // 환승역에 '도착'(위치로 확인)과 '이번 역'(추정)은 같은 알림으로 한 번만
        val atXfer = level == DestinationAlertLevel.AT_TRANSFER ||
            (level == DestinationAlertLevel.APPROACHING_TRANSFER && (s.stopsToTransfer ?: 9) <= 0)
        val key = if (atXfer) "XFER_NOW_${station}_${s.destinationName}" else "${level}_${station}_${s.destinationName}_${s.nextTransferStation}"
        val firedAt = firedAlertKeys[key]
        if (firedAt != null && now() - firedAt < ALERT_REPEAT_MS) return
        firedAlertKeys[key] = now()

        val (title, body) = alertTexts(s)
        // 갈아탈 역 바로 앞·도착도 내려야 하는 순간이라 목적지처럼 강하게
        val transferNow = level == DestinationAlertLevel.AT_TRANSFER ||
            (level == DestinationAlertLevel.APPROACHING_TRANSFER && (s.stopsToTransfer ?: 9) <= 1)
        val strong = prefs.alertStrong && (level == DestinationAlertLevel.APPROACHING ||
            level == DestinationAlertLevel.ARRIVED || level == DestinationAlertLevel.PASSED || transferNow)
        if (prefs.alertVibrate) vibrate(if (transferNow) DestinationAlertLevel.ARRIVED else level)
        if (prefs.alertHeadsUp || strong) Notifier.postAlert(this, title, body, strong, s.lineColorHex)
        if (prefs.alertTts) speak(spokenText(s), key, flush = true)
        overlay?.flash(level)
    }

    /** 지하에서 정차 횟수로 센 위치가 목적지 → 확신은 못 하니 '역 이름 확인' */
    private fun handleLikelyArrival(s: SubwayRouteState) {
        val dest = s.destinationName ?: return
        val key = "LIKELY_$dest"
        val firedAt = firedAlertKeys[key]
        if (firedAt != null && now() - firedAt < ALERT_REPEAT_MS) return
        firedAlertKeys[key] = now()
        val title = "🔔 ${dest}역에 선 것 같아요"
        val body = "지하라서 정차 횟수로 센 위치예요. 역 이름을 확인하고 내리세요." + (s.quickExitShort?.let { " 빠른 하차 $it" } ?: "")
        if (prefs.alertVibrate) vibrate(DestinationAlertLevel.ARRIVED)
        val strong = prefs.alertStrong
        if (prefs.alertHeadsUp || strong) Notifier.postAlert(this, title, body, strong, s.lineColorHex)
        if (prefs.alertTts) speak("목적지인 ${dest}역에 도착한 것 같습니다. 역 이름을 확인하고 내리세요.", key, flush = true)
        overlay?.flash(DestinationAlertLevel.ARRIVED)
    }

    /** 막차가 15분 안이거나 놓칠 것 같으면 한 번 알림 */
    private fun handleLastTrain(s: SubwayRouteState) {
        if (!prefs.lastTrainAlert || s.isPreviewMode || !s.lastTrainUrgent) return
        val note = s.lastTrainNote ?: return
        val key = "LAST_${s.destinationName}_${note.substringAfter("(").take(24)}_${note.startsWith("⚠️")}"
        val firedAt = firedAlertKeys[key]
        if (firedAt != null && now() - firedAt < ALERT_REPEAT_MS) return
        firedAlertKeys[key] = now()
        if (prefs.alertVibrate) vibrate(DestinationAlertLevel.APPROACHING_TRANSFER)
        if (prefs.alertHeadsUp) Notifier.postAlert(this, "🌙 막차 확인", note, false, s.lineColorHex)
        if (prefs.alertTts) speak(note.replace(Regex("[⚠️🌙·]"), " "), key, flush = false)
    }

    // ───────────────────────── 움직임 감지 ─────────────────────────

    private val motionListener = object : SensorEventListener {
        override fun onSensorChanged(ev: SensorEvent) {
            // 센서 시각(부팅 후 나노초) → 벽시계 밀리초
            val wall = System.currentTimeMillis() - (SystemClock.elapsedRealtimeNanos() - ev.timestamp) / 1_000_000L
            val v = ev.values
            if (ev.sensor.type == Sensor.TYPE_LINEAR_ACCELERATION) {
                detector.onSample(v[0], v[1], v[2], wall)
            } else {
                // 일반 가속도 센서: 느리게 따라가는 값을 중력으로 보고 뺌
                if (!gravityReady) {
                    gravity[0] = v[0]; gravity[1] = v[1]; gravity[2] = v[2]
                    gravityReady = true
                }
                for (i in 0..2) gravity[i] = 0.9f * gravity[i] + 0.1f * v[i]
                detector.onSample(v[0] - gravity[0], v[1] - gravity[1], v[2] - gravity[2], wall)
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private fun startMotion() {
        if (motionSensor != null) return
        val sm = getSystemService(SensorManager::class.java) ?: return
        val sensor = sm.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION, true)
            ?: sm.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
            ?: sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            ?: return
        // 초당 20번, 최대 3초씩 모아서 받기 (화면이 꺼져도 끊기지 않게, 배터리는 아끼게)
        val ok = runCatching { sm.registerListener(motionListener, sensor, 50_000, 3_000_000, handler) }.getOrDefault(false)
        if (ok) {
            sensorManager = sm
            motionSensor = sensor
            detector.reset()
            gravityReady = false
        }
    }

    private fun stopMotion() {
        sensorManager?.let { sm -> runCatching { sm.unregisterListener(motionListener) } }
        sensorManager = null
        motionSensor = null
        engine.onMotionStatus(false, 0L)
    }

    // ───────────────────────── 배터리 아끼기 ─────────────────────────

    private fun desiredInterval(s: SubwayRouteState): Long {
        if (!prefs.batterySaver || simulating) return INTERVAL_NEAR_MS
        if (s.isBus) return when {
            s.busWaiting -> INTERVAL_FREE_MS
            s.alertLevel != DestinationAlertLevel.NONE || (s.remainingStops ?: 99) <= 3 -> INTERVAL_NEAR_MS
            else -> INTERVAL_SEARCH_MS
        }
        val near = s.alertLevel != DestinationAlertLevel.NONE || s.likelyAtDestination ||
            (s.remainingStops ?: Int.MAX_VALUE) <= 3 || (s.stopsToTransfer ?: Int.MAX_VALUE) <= 2
        val longStill = motionSensor != null && !detector.isMoving && detector.stateSinceMs > 0 &&
            now() - detector.stateSinceMs > STILL_IDLE_MS
        return when {
            near -> INTERVAL_NEAR_MS
            s.currentStation == null -> INTERVAL_SEARCH_MS
            s.isOutOfRange -> INTERVAL_IDLE_MS
            longStill -> INTERVAL_IDLE_MS
            s.destinationName == null -> INTERVAL_FREE_MS
            else -> INTERVAL_FAR_MS
        }
    }

    /** 위치 확인 간격 조절: 급할 땐 바로 자주, 느슨하게는 천천히 */
    private fun adjustInterval(s: SubwayRouteState, force: Boolean = false) {
        if (!updatesActive || s.isPreviewMode) return
        val want = desiredInterval(s)
        if (want == intervalMs) return
        val t = now()
        if (!force && want > intervalMs && t - intervalChangedAt < INTERVAL_RELAX_MS) return
        intervalMs = want
        intervalChangedAt = t
        stopLocationUpdates()
        startLocationUpdates()
    }

    private fun alertTexts(s: SubwayRouteState): Pair<String, String> {
        if (s.isBus) return busAlertTexts(s)
        val dest = s.destinationName ?: ""
        val est = if (s.isEstimated) " (신호가 끊겨 시간으로 추정한 위치예요)" else ""
        val door = s.fastTransferDoor?.let { " · 빠른환승 $it" } ?: ""
        val bound = s.nextTransferBound?.let { " $it" } ?: ""
        return when (s.alertLevel) {
            DestinationAlertLevel.APPROACHING -> {
                val n = s.remainingStops ?: 0
                val qe = s.quickExitShort?.let { " 빠른 하차 $it" } ?: ""
                (if (n <= 0) "🔔 곧 ${dest}역 도착" else "🔔 ${n}정거장 후 ${dest}역") to
                    "내릴 준비를 하세요.$qe$est"
            }
            DestinationAlertLevel.ARRIVED -> "🎯 ${dest}역 도착!" to ("지금 내리세요." + (s.quickExitShort?.let { " 빠른 하차 $it" } ?: ""))
            DestinationAlertLevel.APPROACHING_TRANSFER -> {
                val n = s.stopsToTransfer ?: 0
                val t = s.nextTransferStation ?: ""
                val to = "${s.nextTransferLine ?: ""}$bound".trim()
                when {
                    n <= 0 -> "🔁 이번 역 ${t}에서 내리세요" to "내려서 $to(으)로 갈아타세요$door$est"
                    n == 1 -> "🔁 다음 역 ${t}에서 내려요" to "내릴 준비를 하세요. $to(으)로 갈아탑니다$door$est"
                    else -> "🔁 ${n}정거장 후 ${t} 환승" to "${t}역에서 $to(으)로 갈아타세요$door$est"
                }
            }
            DestinationAlertLevel.AT_TRANSFER ->
                "🔁 ${s.currentStation?.cleanName}역 · 지금 내리세요" to "${s.nextTransferLine ?: s.shortLine}$bound 열차로 갈아타세요$door"
            DestinationAlertLevel.PASSED ->
                "⚠️ 목적지를 지나쳤어요" to "${dest}역을 지나쳤습니다. 다음 역에서 내려 반대 방향 열차를 타세요."
            DestinationAlertLevel.WRONG_DIRECTION ->
                "⚠️ 반대 방향 열차 같아요" to "${dest} 쪽이 아니에요. 다음 역에서 반대편 열차로 갈아타세요. (방향이 맞다면 ⇄로 수정)"
            DestinationAlertLevel.NONE -> "" to ""
        }
    }

    private fun busAlertTexts(s: SubwayRouteState): Pair<String, String> {
        val dest = s.destinationName ?: ""
        val bus = "${s.shortLine}번"
        return when (s.alertLevel) {
            DestinationAlertLevel.APPROACHING -> {
                val n = s.remainingStops ?: 0
                if (n <= 1) "🔔 다음 정류장에서 내려요" to "다음 정류장이 $dest 입니다. 하차 벨을 누르세요. ($bus)"
                else "🔔 ${n}정거장 뒤 $dest" to "내릴 준비를 하세요. ($bus)"
            }
            DestinationAlertLevel.ARRIVED -> "🎯 $dest 도착!" to "지금 내리세요. ($bus)"
            DestinationAlertLevel.PASSED -> "⚠️ 내릴 곳을 지나쳤어요" to "$dest 을(를) 지나쳤습니다. 다음 정류장에서 내리세요."
            else -> "" to ""
        }
    }

    private fun busSpokenText(s: SubwayRouteState): String {
        val dest = s.destinationName ?: ""
        return when (s.alertLevel) {
            DestinationAlertLevel.APPROACHING -> {
                val n = s.remainingStops ?: 0
                if (n <= 1) "다음 정류장은 내리실 $dest 입니다. 하차 벨을 눌러 주세요."
                else "${n}정거장 뒤에 $dest 에서 내립니다. 내리실 준비를 하세요."
            }
            DestinationAlertLevel.ARRIVED -> "이번 정류장은 $dest 입니다. 지금 내리세요."
            DestinationAlertLevel.PASSED -> "내릴 정류장인 $dest 을 지나쳤습니다. 다음 정류장에서 내리세요."
            else -> ""
        }
    }

    private fun spokenText(s: SubwayRouteState): String {
        if (s.isBus) return busSpokenText(s)
        val dest = s.destinationName ?: ""
        val bound = s.nextTransferBound?.let { " $it" } ?: ""
        val door = s.fastTransferDoor?.let { " 빠른 환승은 ${it.replace("-", "다시")}번 문입니다." } ?: ""
        return when (s.alertLevel) {
            DestinationAlertLevel.APPROACHING -> {
                val n = s.remainingStops ?: 0
                val qe = s.quickExitSpoken?.takeIf { it.isNotEmpty() }?.let { " 빠른 하차는 $it 입니다." } ?: ""
                if (n <= 1) "다음 역은 목적지인 ${dest}역입니다. 내리실 준비를 하세요.$qe"
                else "${n}정거장 후 목적지인 ${dest}역입니다. 내리실 준비를 하세요.$qe"
            }
            DestinationAlertLevel.ARRIVED -> "이번 역은 목적지인 ${dest}역입니다. 지금 내리세요."
            DestinationAlertLevel.APPROACHING_TRANSFER -> {
                val n = s.stopsToTransfer ?: 1
                when {
                    n <= 0 -> "이번 역은 환승역인 ${s.nextTransferStation}역입니다. 지금 내려서 ${s.nextTransferLine}$bound 열차로 갈아타세요.$door"
                    n == 1 -> "다음 역은 환승역인 ${s.nextTransferStation}역입니다. 내리실 준비를 하세요. ${s.nextTransferLine}$bound 열차로 갈아탑니다.$door"
                    else -> "${n}정거장 후 ${s.nextTransferStation}역에서 ${s.nextTransferLine}$bound 열차로 갈아타세요.$door"
                }
            }
            DestinationAlertLevel.AT_TRANSFER ->
                "이번 역은 환승역인 ${s.currentStation?.cleanName}역입니다. 지금 내려서 ${s.nextTransferLine ?: s.shortLine}$bound 열차로 갈아타세요.$door"
            DestinationAlertLevel.PASSED -> "목적지인 ${dest}역을 지나쳤습니다. 다음 역에서 내려 반대 방향 열차를 타세요."
            DestinationAlertLevel.WRONG_DIRECTION -> "${dest} 방향과 반대로 가고 있는 것 같습니다. 열차 방향을 확인하세요."
            DestinationAlertLevel.NONE -> ""
        }
    }

    /** 매 역 음성 안내 (설정 시) */
    private fun announceStation(s: SubwayRouteState) {
        if (!prefs.announceEachStation || s.isPreviewMode || s.isEstimated) return
        val cur = s.currentStation ?: return
        if (s.isBus) {
            if (s.busWaiting || s.distanceMeters > 60 || cur.id == lastAnnouncedStationId) return
            lastAnnouncedStationId = cur.id
            if (s.alertLevel != DestinationAlertLevel.NONE) return
            val nx = s.nextStation?.let { " 다음 정류장은 ${it.name} 입니다." } ?: ""
            speak("이번 정류장은 ${cur.name} 입니다.$nx", "bst_${cur.id}", flush = false)
            return
        }
        if (s.distanceMeters > SubwayRouteEngine.ARRIVAL_RADIUS_M || cur.id == lastAnnouncedStationId) return
        lastAnnouncedStationId = cur.id
        if (s.alertLevel != DestinationAlertLevel.NONE) return // 알림 음성이 우선
        val next = s.nextStation?.let { " 다음 역은 ${it.name}역입니다." } ?: ""
        speak("이번 역은 ${cur.name}역입니다.$next", "st_${cur.id}", flush = false)
    }

    private fun vibrate(level: DestinationAlertLevel) {
        val pattern = when (level) {
            DestinationAlertLevel.ARRIVED, DestinationAlertLevel.PASSED, DestinationAlertLevel.WRONG_DIRECTION ->
                longArrayOf(0, 500, 200, 500, 200, 500)
            DestinationAlertLevel.AT_TRANSFER, DestinationAlertLevel.APPROACHING_TRANSFER -> longArrayOf(0, 300, 150, 300)
            else -> longArrayOf(0, 350, 150, 350)
        }
        val effect = VibrationEffect.createWaveform(pattern, -1)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                getSystemService(VibratorManager::class.java)?.defaultVibrator?.vibrate(effect)
            } else {
                @Suppress("DEPRECATION")
                (getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator)?.vibrate(effect)
            }
        } catch (_: Exception) {
        }
    }

    // ───────────────────────── 음성 ─────────────────────────

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) return
        val t = tts ?: return
        val r = t.setLanguage(Locale.KOREAN)
        ttsReady = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED
        t.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
    }

    private fun speak(text: String, id: String, flush: Boolean) {
        if (!ttsReady || text.isBlank()) return
        tts?.speak(text, if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, id)
    }

    // ───────────────────────── 팝업 조작 ─────────────────────────

    override fun onPickLine(key: String) {
        // 버스 타는 중에 호선을 고르면 지하철 안내로 돌아감
        if (bus != null) stopBus(publishSubway = false)
        applyLine(key)
    }

    /** 미리보기(역 이름 줄을 민 경우)면 그 모양으로 */
    private fun previewOf(s: SubwayRouteState): SubwayRouteState = when {
        previewOffset == 0 -> s
        bus != null -> bus!!.previewState(s, previewOffset)
        else -> engine.previewState(s, previewOffset)
    }

    // ───────────────────────── 버스 ─────────────────────────

    // ───────────────────────── 내가 정한 길 ─────────────────────────

    private fun startTrip() {
        val t = MyTrip.fromJsonString(prefs.activeTrip) ?: return
        trip = t
        LiveStore.tripName = t.name
        LiveStore.tripLegs = t.legs.map { it.label }
        startLeg(prefs.activeTripLeg.coerceIn(0, t.legs.lastIndex))
    }

    private fun startLeg(i: Int) {
        val t = trip ?: return
        val leg = t.legs.getOrNull(i) ?: return finishTrip()
        legIndex = i
        legDoneAt = 0L
        prefs.activeTripLeg = i
        LiveStore.tripLeg = i
        previewOffset = 0
        firedAlertKeys.clear()
        lastAnnouncedStationId = null
        when (leg) {
            is TripLeg.Bus -> {
                tripVia = null
                tripViaDest = null
                val b = BusLegTracker(leg.rides, prefs.alertStopsBefore)
                bus = b
                busArrivalAt = 0L
                busArrivalCount = 0
                stopMotion()
                publish(b.state(now()))
                fetchBusArrival(b)
            }
            is TripLeg.Subway -> {
                // 버스에서 내려 지하철로 갈아타면 지하철 계산을 새로 시작 (버스 타는 동안 위치를 안 받았으므로)
                if (bus != null || i > 0) engine.reset()
                bus = null
                prefs.busRide = null
                tripVia = leg.via
                tripViaDest = StationRepository.cleanName(leg.to)
                if (prefs.motionCounting) startMotion()
                prefs.destination = leg.to
                engine.setDestination(leg.to, now())?.let { publish(it) }
                    ?: publish(SubwayRouteState(destinationName = leg.to, statusMessage = "🚇 ${leg.from}역에서 지하철을 타세요 · ${leg.to}까지 안내"))
            }
        }
    }

    /** 구간 끝(내릴 곳 도착)이면 잠시 뒤 다음 구간으로 */
    private fun maybeAdvanceLeg(s: SubwayRouteState) {
        val t = trip ?: return
        val leg = t.legs.getOrNull(legIndex) ?: return
        val done = when (leg) {
            is TripLeg.Bus -> s.isBus && (s.alertLevel == DestinationAlertLevel.ARRIVED || s.alertLevel == DestinationAlertLevel.PASSED)
            is TripLeg.Subway -> !s.isBus && s.alertLevel == DestinationAlertLevel.ARRIVED &&
                s.destinationName?.let { StationRepository.cleanName(it) } == StationRepository.cleanName(leg.to)
        }
        if (!done) return
        if (legDoneAt == 0L) legDoneAt = now()
        val waitMs = if (s.alertLevel == DestinationAlertLevel.PASSED) 0L else LEG_SWITCH_MS
        if (now() - legDoneAt >= waitMs) handler.post { if (trip === t && legIndex == t.legs.indexOf(leg)) advanceLeg(manual = false) }
    }

    private fun advanceLeg(manual: Boolean) {
        val t = trip ?: return
        val next = legIndex + 1
        if (next >= t.legs.size) {
            finishTrip()
            return
        }
        val leg = t.legs[next]
        val (title, body, spoken) = when (leg) {
            is TripLeg.Bus -> Triple(
                "🚌 다음: ${leg.routeNames}번 타기",
                "${leg.boardName}에서 타서 ${leg.alightName}에서 내려요",
                "다음은 버스입니다. ${leg.boardName}에서 ${leg.routeNames.replace("·", ", ")}번 버스를 타세요.",
            )
            is TripLeg.Subway -> Triple(
                "🚇 다음: ${leg.from}역에서 지하철",
                "${leg.to}까지 안내할게요" + if (leg.via.isNotEmpty()) " · ${leg.via.joinToString(", ")}에서 갈아타기" else "",
                "다음은 지하철입니다. ${leg.from}역에서 타서 ${leg.to}역까지 안내합니다.",
            )
        }
        if (!manual) {
            if (prefs.alertVibrate) vibrate(DestinationAlertLevel.APPROACHING_TRANSFER)
            if (prefs.alertHeadsUp) Notifier.postAlert(this, title, body, false, null)
            if (prefs.alertTts) speak(spoken, "leg_$next", flush = false)
        }
        startLeg(next)
    }

    private fun finishTrip() {
        val name = trip?.name
        clearTrip()
        if (name != null && prefs.alertTts) speak("$name 안내를 마칩니다.", "trip_end", flush = false)
    }

    private fun clearTrip() {
        trip = null
        tripVia = null
        tripViaDest = null
        legDoneAt = 0L
        prefs.activeTrip = null
        prefs.activeTripLeg = 0
        LiveStore.tripName = null
        LiveStore.tripLeg = 0
        LiveStore.tripLegs = emptyList()
    }

    private fun startBus() {
        val ride = BusRide.fromJsonString(prefs.busRide) ?: return
        bus = BusLegTracker(listOf(ride), prefs.alertStopsBefore)
        busArrivalAt = 0L
        busArrivalCount = 0
        previewOffset = 0
        firedAlertKeys.clear()
        lastAnnouncedStationId = null
        stopMotion()
        publish(bus!!.state(now()))
        fetchBusArrival(bus!!)
    }

    private fun stopBus(publishSubway: Boolean = true) {
        // 정한 길 안내 중에 버스만 끄면 길 안내도 끝냄
        if (trip != null) clearTrip()
        bus = null
        prefs.busRide = null
        previewOffset = 0
        firedAlertKeys.clear()
        if (prefs.motionCounting) startMotion()
        if (publishSubway) {
            publish(engine.recompute(now()) ?: SubwayRouteState(statusMessage = "지하철 안내로 돌아왔어요 · 위치 수신 대기 중"))
        }
    }

    /** 버스를 기다리는 동안 30초마다 '몇 분 뒤 오는지' (최대 40번). 탈 수 있는 버스가 여러 대면 빠른 순으로 */
    private fun fetchBusArrival(b: BusLegTracker) {
        if (!b.isWaiting || busArrivalCount >= 40) return
        val key = prefs.busApiKey
        if (key.isBlank() || now() - busArrivalAt < 30_000L) return
        busArrivalAt = now()
        busArrivalCount++
        io.launch {
            val text = runCatching {
                val all = BusApi(key).arrivals(b.rides.first().board).items
                val mine = b.rides.mapNotNull { r -> all.firstOrNull { it.routeId == r.route.id || it.routeName == r.route.name } }
                    .sortedBy { it.sortSec }
                when {
                    mine.isEmpty() -> null
                    b.rides.size == 1 -> mine.first().first
                    else -> mine.take(3).joinToString(" · ") { "${it.routeName}번 ${it.first.substringBefore(" ·")}" }
                }
            }.getOrNull()
            handler.post {
                if (bus === b && b.isWaiting && text != b.waitingInfo) {
                    b.waitingInfo = text
                    publish(b.state(now()))
                }
            }
        }
    }

    private fun applyLine(key: String) {
        prefs.selectedLine = key
        LiveStore.selectedLine = key
        previewOffset = 0
        val s = engine.setLockedFamily(key, now())
        if (s != null) {
            publish(s)
        } else {
            val label = if (key == AppPrefs.AUTO) "자동 감지" else "$key 고정"
            publish(
                (state ?: SubwayRouteState()).copy(
                    shortLine = if (key == AppPrefs.AUTO) "" else key,
                    lineColorHex = if (key == AppPrefs.AUTO) "#475569" else repo.familyColor(key),
                    isLocked = key != AppPrefs.AUTO,
                    statusMessage = "$label 모드 · 위치 수신 대기 중",
                )
            )
        }
        if (simulating) startSimulation()
    }

    private fun applyDestination(name: String?) {
        // 정한 길 안내 중에 다른 목적지를 고르면 길 안내는 끝냄
        val leg = trip?.legs?.getOrNull(legIndex)
        if (trip != null && (leg !is TripLeg.Subway || name == null ||
                StationRepository.cleanName(name) != StationRepository.cleanName(leg.to))) clearTrip()
        firedAlertKeys.clear()
        engine.setDestination(name, now())?.let { publish(it) }
            ?: state?.let { publish(it.copy(destinationName = name)) }
    }

    override fun onReverse() {
        if (bus != null) return
        previewOffset = 0
        firedAlertKeys.keys.removeAll { it.startsWith("WRONG") || it.startsWith("PASSED") }
        engine.reverseDirection(now())?.let { publish(it) }
    }

    /** ✕: 전광판만 닫고 안내(소리·진동·알림)는 계속. 완전히 끄기는 알림의 '종료'나 앱의 '끄기' */
    override fun onClose() {
        popupClosed = true
        handler.removeCallbacks(previewReset)
        previewOffset = 0
        overlay?.remove()
        overlay = null
        updateNotification(state, force = true)
        Toast.makeText(
            this,
            "전광판만 닫았어요. 안내는 계속돼요.\n다시 보기: 알림의 ‘전광판 보이기’\n완전히 끄기: 알림의 ‘종료’",
            Toast.LENGTH_LONG,
        ).show()
    }

    override fun onToggleTts() {
        val on = !prefs.alertTts
        prefs.alertTts = on
        state?.let { overlay?.render(previewOf(it), on) }
        if (on) speak("음성 안내를 켰습니다.", "tts_on", flush = true) else tts?.stop()
    }

    private val previewReset = Runnable {
        previewOffset = 0
        state?.let { overlay?.render(it, prefs.alertTts) }
    }

    override fun onPreview(offset: Int) {
        val base = state ?: return
        previewOffset += offset
        handler.removeCallbacks(previewReset)
        if (previewOffset != 0) handler.postDelayed(previewReset, PREVIEW_RESET_MS)
        overlay?.render(previewOf(base), prefs.alertTts)
    }

    override fun onPreviewReset() {
        handler.removeCallbacks(previewReset)
        previewReset.run()
    }

    // ───────────────────────── 화면 켜짐/꺼짐 ─────────────────────────

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    screenLocked = true
                    overlay?.setVisible(false)
                }
                Intent.ACTION_SCREEN_ON -> {
                    val km = getSystemService(KeyguardManager::class.java)
                    if (km != null && !km.isKeyguardLocked) {
                        screenLocked = false
                        overlay?.setVisible(true)
                    }
                }
                Intent.ACTION_USER_PRESENT -> {
                    screenLocked = false
                    overlay?.setVisible(true)
                }
            }
            updateNotification(state, force = true)
        }
    }

    private fun registerScreenReceiver() {
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        // '잠금 풀림'(USER_PRESENT)은 시스템 화면 앱이 보내는 신호라 NOT_EXPORTED로 등록하면 전달되지 않음.
        // 세 신호 모두 시스템만 보낼 수 있는 보호된 신호라 EXPORTED여도 안전합니다.
        ContextCompat.registerReceiver(this, screenReceiver, f, ContextCompat.RECEIVER_EXPORTED)
        receiverRegistered = true
    }

    // ───────────────────────── 모의 주행 ─────────────────────────

    private class SimStep(val lat: Double, val lng: Double, val speed: Float, val bearing: Float?, val delayMs: Long)

    /** 목적지가 있으면 실제 경로(환승 포함)를 따라, 없으면 선택 호선 10개 역을 달립니다. */
    private fun startSimulation() {
        stopLocationUpdates()
        handler.removeCallbacks(simRunnable)
        simulating = true
        LiveStore.simulating = true
        previewOffset = 0
        val path = buildSimPath()
        engine.reset()
        val dest = prefs.destination
        // 경로에 환승이 있으면 호선 고정을 풀어야 따라갈 수 있음
        engine.setLockedFamily(if (dest != null) null else prefs.selectedLine, now())
        engine.setDestination(dest, now())
        firedAlertKeys.clear()
        lastAnnouncedStationId = null
        simSteps = buildSimSteps(path)
        simIndex = 0
        handler.post(simRunnable)
    }

    private fun stopSimulation() {
        simulating = false
        LiveStore.simulating = false
        handler.removeCallbacks(simRunnable)
        engine.reset()
        engine.setLockedFamily(prefs.selectedLine, now())
        engine.setDestination(prefs.destination, now())
        firedAlertKeys.clear()
        lastAnnouncedStationId = null
        publish(SubwayRouteState(statusMessage = "실시간 GPS 추적을 시작합니다…", isLocked = engine.lockedFamily != null))
    }

    private val simRunnable = object : Runnable {
        override fun run() {
            if (!simulating) return
            val step = simSteps.getOrNull(simIndex)
            if (step == null) {
                state?.let { publish(it.copy(statusMessage = "🏁 모의 주행 끝 · ‘전광판 켜기’를 누르면 실제 GPS로 전환")) }
                return
            }
            simIndex++
            val fix = Fix(step.lat, step.lng, now(), step.speed, step.bearing, 10f)
            publish(engine.onFix(fix, now()))
            handler.postDelayed(this, step.delayMs)
        }
    }

    private fun buildSimPath(): List<Station> {
        val dest = prefs.destination
        val lineKey = prefs.selectedLine.takeIf { it != AppPrefs.AUTO }
        if (dest != null) {
            val group = repo.group(dest)
            val origin: Station? = state?.currentStation?.takeIf { it.cleanName != dest } ?: group?.let { g ->
                val d = g.stations.firstOrNull { lineKey == null || it.shortLine == lineKey } ?: g.stations.first()
                val list = repo.lineStations(d.line)
                val idx = list.indexOfFirst { it.id == d.id }
                val before = list.getOrNull(idx - 8) ?: list.getOrNull(idx + 8) ?: list.firstOrNull { it.id != d.id }
                before
            }
            val plan = origin?.let { SubwayPathFinder(repo).plan(it, dest, prefs.routeMode) }
            if (plan != null && !plan.isArrived) {
                val out = ArrayList<Station>()
                out.add(plan.origin)
                for (seg in plan.segments) for (st in seg.stations) if (out.last().id != st.id) out.add(st)
                return if (out.size > 25) out.takeLast(25) else out
            }
        }
        val line = lineKey?.let { k -> repo.stations.firstOrNull { it.shortLine == k }?.line }
            ?: state?.currentStation?.line ?: "2호선"
        val list = repo.lineStations(line)
        val start = state?.currentStation?.let { c -> list.indexOfFirst { it.id == c.id } }?.takeIf { it >= 0 } ?: 0
        return list.drop(start).take(10).ifEmpty { list.take(10) }
    }

    private fun buildSimSteps(path: List<Station>): List<SimStep> {
        val out = ArrayList<SimStep>()
        for (i in path.indices) {
            val s = path[i]
            repeat(2) { out.add(SimStep(s.lat, s.lng, 0f, null, 900)) }
            val n = path.getOrNull(i + 1) ?: break
            if (n.cleanName == s.cleanName) { // 환승 걷기
                out.add(SimStep(n.lat, n.lng, 1f, null, 1400))
                continue
            }
            val b = StationRepository.bearingDegrees(s.lat, s.lng, n.lat, n.lng).toFloat()
            val steps = 6
            for (k in 1 until steps) {
                val f = k.toDouble() / steps
                out.add(SimStep(s.lat + (n.lat - s.lat) * f, s.lng + (n.lng - s.lng) * f, 12f, b, 700))
            }
        }
        return out
    }
}
