@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.example.subwayminipopup.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.subwayminipopup.data.AppPrefs
import com.example.subwayminipopup.data.CrashLog
import com.example.subwayminipopup.data.RouteMode
import com.example.subwayminipopup.data.RouteOption
import com.example.subwayminipopup.data.RoutePlan
import com.example.subwayminipopup.data.Station
import com.example.subwayminipopup.data.StationGroup
import com.example.subwayminipopup.data.StationLoader
import com.example.subwayminipopup.data.StationRepository
import com.example.subwayminipopup.data.SubwayRouteState
import com.example.subwayminipopup.location.SubwayPathFinder
import com.example.subwayminipopup.location.LastTrainInfo
import com.example.subwayminipopup.location.LastTrainPlanner
import com.example.subwayminipopup.data.QuickExit
import com.example.subwayminipopup.data.TripExtras
import androidx.compose.foundation.verticalScroll
import com.example.subwayminipopup.receiver.BoardingDetector
import com.example.subwayminipopup.service.LiveStore
import com.example.subwayminipopup.service.SubwayOverlayService
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SliderDefaults
import androidx.compose.ui.text.style.TextOverflow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 권한 상태 한 번에 읽기 */
data class PermState(
    val location: Boolean,
    val fine: Boolean,
    val notifications: Boolean,
    val overlay: Boolean,
    val activity: Boolean,
    val battery: Boolean,
) {
    val coreReady: Boolean get() = fine && notifications && overlay

    companion object {
        fun read(ctx: Context): PermState {
            fun granted(p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED
            val fine = granted(Manifest.permission.ACCESS_FINE_LOCATION)
            return PermState(
                location = fine || granted(Manifest.permission.ACCESS_COARSE_LOCATION),
                fine = fine,
                notifications = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || granted(Manifest.permission.POST_NOTIFICATIONS),
                overlay = Settings.canDrawOverlays(ctx),
                activity = BoardingDetector.hasPermission(ctx),
                battery = ctx.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(ctx.packageName) == true,
            )
        }
    }
}

@Composable
fun HomeScreen(
    fontScale: Float,
    onFontScaleChange: (Float) -> Unit,
    pad: PaddingValues = PaddingValues(),
    onOpenArrivals: (String?) -> Unit = {},
    themeMode: Int = AppPrefs.THEME_DARK,
    onThemeModeChange: (Int) -> Unit = {},
) {
    val ctx = LocalContext.current
    val prefs = remember { AppPrefs(ctx) }
    val repo = remember { StationLoader.get(ctx).also { TripExtras.init(ctx) } }
    val pathFinder = remember(repo) { SubwayPathFinder(repo) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current

    fun toast(msg: String) {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(msg)
        }
    }

    fun openAppSettings() {
        runCatching {
            ctx.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    // ── 권한
    var perms by remember { mutableStateOf(PermState.read(ctx)) }
    var crash by remember { mutableStateOf(CrashLog.last(ctx)) }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val p = PermState.read(ctx)
        perms = p
        if (prefs.autoLaunch && p.activity) BoardingDetector.register(ctx)
        if (!p.location) {
            scope.launch {
                val r = snackbar.showSnackbar("위치 권한이 없으면 현재역을 찾을 수 없어요.", actionLabel = "설정 열기")
                if (r == SnackbarResult.ActionPerformed) openAppSettings()
            }
        }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) perms = PermState.read(ctx) }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    fun requestCore() {
        val list = arrayListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) list.add(Manifest.permission.POST_NOTIFICATIONS)
        permLauncher.launch(list.toTypedArray())
    }

    // ── 설정 상태
    var selectedLine by remember { mutableStateOf(prefs.selectedLine) }
    val liveLine = LiveStore.selectedLine
    LaunchedEffect(liveLine) { if (liveLine != null) selectedLine = liveLine }
    var destination by remember { mutableStateOf(prefs.destination) }
    var favorites by remember { mutableStateOf(prefs.favorites) }
    var recents by remember { mutableStateOf(prefs.recents) }
    var query by remember { mutableStateOf("") }
    var routeMode by remember { mutableStateOf(prefs.routeMode) }
    var stopsBefore by remember { mutableIntStateOf(prefs.alertStopsBefore) }
    var headsUp by remember { mutableStateOf(prefs.alertHeadsUp) }
    var vibrate by remember { mutableStateOf(prefs.alertVibrate) }
    var tts by remember { mutableStateOf(prefs.alertTts) }
    var eachStation by remember { mutableStateOf(prefs.announceEachStation) }
    var strong by remember { mutableStateOf(prefs.alertStrong) }
    var autoLaunch by remember { mutableStateOf(prefs.autoLaunch) }
    var popupScale by remember { mutableFloatStateOf(prefs.popupScale) }
    var popupAlpha by remember { mutableIntStateOf(prefs.popupAlpha) }
    var homeStation by remember { mutableStateOf(prefs.homeStation) }
    var workStation by remember { mutableStateOf(prefs.workStation) }
    var motionOn by remember { mutableStateOf(prefs.motionCounting) }
    var batteryOn by remember { mutableStateOf(prefs.batterySaver) }
    var lastTrainOn by remember { mutableStateOf(prefs.lastTrainAlert) }
    /** 출퇴근 역 고르는 창: true 집, false 회사 */
    var pickCommute by remember { mutableStateOf<Boolean?>(null) }
    // 막차 남은 시간을 30초마다 새로
    var clock by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(30_000)
            clock = System.currentTimeMillis()
        }
    }

    LaunchedEffect(Unit) {
        if (prefs.autoLaunch && BoardingDetector.hasPermission(ctx)) BoardingDetector.register(ctx)
    }

    // ── 경로 미리보기 출발역: 운행 중이면 현재역, 아니면 현재 위치에서 가장 가까운 역
    val live = LiveStore.state
    // 지하철 경로 계산에는 지하철 안내 상태만 (버스 정류장을 역으로 착각하지 않게)
    val subwayLive = live?.takeIf { !it.isBus }
    // 위젯·바로가기로 목적지가 바뀌었으면 화면에도
    val liveDest = subwayLive?.destinationName
    LaunchedEffect(liveDest) {
        if (liveDest != null && liveDest != destination) {
            destination = liveDest
            recents = prefs.recents
        }
    }
    val running = LiveStore.running
    val simulating = LiveStore.simulating
    var myPos by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    LaunchedEffect(perms.location) {
        if (perms.location && myPos == null) fetchLocation(ctx) { lat, lng -> myPos = lat to lng }
    }
    val lockKey = selectedLine.takeIf { it != AppPrefs.AUTO }
    val origin: Pair<Station, Double>? = subwayLive?.currentStation?.let { it to subwayLive.distanceMeters.toDouble() }
        ?: myPos?.let { (lat, lng) -> repo.nearest(lat, lng, lockKey, 1).firstOrNull() }
    val routeOptions: List<RouteOption> = remember(origin?.first?.id, destination) {
        val o = origin?.first
        val d = destination
        if (o != null && d != null) pathFinder.options(o, d) else emptyList()
    }
    // '이 길로 고정'한 환승역 (목적지마다 따로 저장)
    var routeVia by remember(destination) { mutableStateOf(prefs.routeVia(destination)) }
    val plan: RoutePlan? = routeVia?.let { v ->
        routeOptions.firstOrNull { it.via == v }?.plan
            ?: origin?.first?.let { o -> destination?.let { d -> pathFinder.plan(o, d, routeMode, v) } }
    } ?: (routeOptions.firstOrNull { routeMode in it.modes } ?: routeOptions.firstOrNull())?.plan
    val minuteKey = clock / 30_000
    val lastTrain: LastTrainInfo? = remember(plan, minuteKey) { plan?.let { LastTrainPlanner.compute(it, repo, System.currentTimeMillis()) } }
    val destQuickExit: QuickExit? = remember(plan) {
        plan?.segments?.lastOrNull()?.stations?.takeIf { it.size >= 2 }?.let { st ->
            TripExtras.quickExit(st.last().id, repo.travelDirection(st[st.size - 2], st.last(), 1))
        }
    }

    // ── 동작
    fun startBoard(sim: Boolean) {
        if (!perms.location) {
            requestCore()
            toast("위치 권한을 먼저 허용해 주세요.")
            return
        }
        SubwayOverlayService.send(ctx, if (sim) SubwayOverlayService.ACTION_START_SIMULATION else SubwayOverlayService.ACTION_START)
        toast(
            when {
                sim && destination != null -> "모의 주행: ${destination}까지 실제 경로를 따라 달려봅니다."
                sim -> "모의 주행 시작! 팝업 역 이름 줄을 좌우로 밀어보세요."
                !perms.overlay -> "팝업 권한이 없어 알림창·잠금화면으로 안내해요."
                else -> "실시간 GPS 전광판을 켰어요."
            }
        )
    }

    fun stopBoard() {
        SubwayOverlayService.send(ctx, SubwayOverlayService.ACTION_STOP)
        toast("전광판을 껐어요.")
    }

    fun chooseDestination(name: String?) {
        val clean = name?.let { StationRepository.cleanName(it) }
        destination = clean
        prefs.destination = clean
        if (clean != null) {
            prefs.pushRecent(clean)
            recents = prefs.recents
        }
        query = ""
        focus.clearFocus()
        SubwayOverlayService.send(ctx, SubwayOverlayService.ACTION_SET_DESTINATION, clean)
        toast(if (clean != null) "‘$clean’ 하차·환승 알림을 설정했어요." else "하차 알림을 해제했어요.")
        if (clean != null && perms.location) fetchLocation(ctx) { lat, lng -> myPos = lat to lng }
    }

    fun chooseLine(key: String) {
        selectedLine = key
        prefs.selectedLine = key
        LiveStore.selectedLine = key
        SubwayOverlayService.send(ctx, SubwayOverlayService.ACTION_SET_LINE, key)
        toast(if (key == AppPrefs.AUTO) "자동 호선 감지 모드예요." else "$key 고정으로 설정했어요.")
    }

    fun alertsChanged() = SubwayOverlayService.send(ctx, SubwayOverlayService.ACTION_SET_ALERTS)

    /** 출근(true)·퇴근(false): 목적지 정하고 바로 켜기 */
    fun goCommute(toWork: Boolean) {
        // 내가 정한 길(버스·지하철 이어서)을 출퇴근으로 정했으면 그 길로
        TripStore.commute(prefs, toWork)?.let { t ->
            startMyTrip(ctx, prefs, t)
            return
        }
        // 버스 탭에서 버스 출퇴근을 저장했으면 그 버스로
        com.example.subwayminipopup.bus.BusRide.fromJsonString(if (toWork) prefs.busCommuteWork else prefs.busCommuteHome)?.let { r ->
            startBusRide(ctx, prefs, r)
            return
        }
        val dest = if (toWork) workStation else homeStation
        if (dest == null) {
            pickCommute = !toWork
            return
        }
        chooseDestination(dest)
        startBoard(false)
    }

    /** 경로 후보를 누르면 그 길(환승역)로 고정 */
    fun pinRoute(opt: RouteOption) {
        val d = destination ?: return
        prefs.setRouteVia(d, opt.via)
        routeVia = opt.via
        SubwayOverlayService.send(ctx, SubwayOverlayService.ACTION_SET_ROUTE_MODE)
        toast("📌 ${viaLabel(opt.via)} 길로 고정했어요.")
    }

    fun unpinRoute() {
        val d = destination ?: return
        prefs.setRouteVia(d, null)
        routeVia = null
        SubwayOverlayService.send(ctx, SubwayOverlayService.ACTION_SET_ROUTE_MODE)
        toast("고정을 풀었어요. ‘${routeMode.label}’로 안내할게요.")
    }


    fun showPopup() {
        if (perms.overlay) {
            SubwayOverlayService.send(ctx, SubwayOverlayService.ACTION_SHOW_POPUP)
            toast("팝업을 다시 띄웠어요.")
        } else {
            toast("‘다른 앱 위에 표시’를 허용해야 팝업이 떠요.")
            runCatching {
                ctx.startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
    }

    // 지금 경로에서 '다음 열차'를 볼 곳: 꺼져 있으면 출발역, 켜져 있으면 곧 갈아탈 역
    val boardSeg = plan?.takeIf { !it.isArrived }?.segments?.firstOrNull()?.takeIf { it.stations.size >= 2 }
    val transferSeg = plan?.takeIf { !it.isArrived }?.let { p ->
        if (p.startsWithTransfer) p.segments.firstOrNull() else p.segments.getOrNull(1)
    }?.takeIf { it.stations.size >= 2 }

    Box(Modifier.fillMaxSize()) {
        Scaffold(
            modifier = Modifier.padding(bottom = pad.calculateBottomPadding()),
            containerColor = Color.Transparent,
            contentColor = SubwayPalette.Text,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            snackbarHost = { SnackbarHost(snackbar) },
        ) { _ ->
            LazyColumn(
                modifier = Modifier.fillMaxSize().imePadding(),
                contentPadding = PaddingValues(
                    start = 16.dp, end = 16.dp,
                    top = pad.calculateTopPadding() + 12.dp,
                    bottom = 32.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                item { Header(running, simulating) }
                crash?.let { c ->
                    item { CrashCard(c, onClear = { CrashLog.clear(ctx); crash = null }) }
                }
                if (!perms.coreReady) {
                    item { PermissionsCard(perms, ::requestCore, ctx) }
                }
                if (perms.coreReady && !perms.battery) {
                    item { KeepAliveCard(ctx) }
                }
                item {
                    if (running) {
                        LiveCard(
                            repo = repo, live = live, simulating = simulating,
                            onReverse = { SubwayOverlayService.send(ctx, SubwayOverlayService.ACTION_REVERSE) },
                            onShowPopup = ::showPopup,
                            onStop = ::stopBoard,
                            onRealGps = { startBoard(false) },
                            extra = {
                                val ts = transferSeg
                                if (ts != null && (live?.stopsToTransfer ?: 99) <= 2) {
                                    NextTrainsStrip(
                                        title = "${ts.from.cleanName}에서 갈아탈 ${ts.shortLine}",
                                        stationName = ts.from.cleanName,
                                        family = ts.shortLine,
                                        toward = ts.stations[1].cleanName,
                                        onDark = false,
                                        onOpen = { onOpenArrivals(ts.from.cleanName) },
                                    )
                                }
                            },
                        )
                    } else {
                        HeroCard(
                            repo = repo, destination = destination, plan = plan, origin = origin,
                            hasLocation = perms.location,
                            onStart = { startBoard(false) }, onSim = { startBoard(true) },
                            extra = {
                                val bs = boardSeg
                                if (bs != null) {
                                    NextTrainsStrip(
                                        title = "${bs.from.cleanName} ${bs.shortLine} 다음 열차",
                                        stationName = bs.from.cleanName,
                                        family = bs.shortLine,
                                        toward = bs.stations[1].cleanName,
                                        onDark = true,
                                        onOpen = { onOpenArrivals(bs.from.cleanName) },
                                    )
                                }
                            },
                        )
                    }
                }
                if (LiveStore.tripName != null) item { ActiveTripCard() }
                item {
                    CommuteCard(
                        home = homeStation, work = workStation,
                        busHome = TripStore.commute(prefs, false)?.let { "🧭 ${it.name}" }
                            ?: com.example.subwayminipopup.bus.BusRide.fromJsonString(prefs.busCommuteHome)?.let { "🚌${it.route.name} ${it.alight.name}까지" },
                        busWork = TripStore.commute(prefs, true)?.let { "🧭 ${it.name}" }
                            ?: com.example.subwayminipopup.bus.BusRide.fromJsonString(prefs.busCommuteWork)?.let { "🚌${it.route.name} ${it.alight.name}까지" },
                        onGo = ::goCommute,
                        onSet = { pickCommute = it },
                    )
                }
                destination?.let { dest ->
                    item {
                        RouteCard(
                            repo = repo, destination = dest, plan = plan, origin = origin,
                            routeOptions = routeOptions, routeMode = routeMode,
                            routeVia = routeVia, onPin = ::pinRoute, onUnpin = ::unpinRoute,
                            isFavorite = dest in favorites,
                            onToggleFav = {
                                val added = prefs.toggleFavorite(dest)
                                favorites = prefs.favorites
                                toast(if (added) "★ 즐겨찾기에 추가했어요." else "즐겨찾기에서 뺐어요.")
                            },
                            onClear = { chooseDestination(null) },
                            hasLocation = perms.location,
                            onLocate = { fetchLocation(ctx) { lat, lng -> myPos = lat to lng } },
                            lastTrain = lastTrain,
                            quickExit = destQuickExit,
                        )
                    }
                }
                item {
                    SearchCard(
                        repo = repo, destination = destination, query = query, onQuery = { query = it },
                        favorites = favorites, recents = recents, onChoose = ::chooseDestination,
                    )
                }
                item { LineCard(repo, selectedLine, ::chooseLine) }
                item {
                    SectionCard("알림", accent = SubwayPalette.Amber) {
                        Text("목적지·환승역 몇 정거장 전에 알릴까요?", style = MaterialTheme.typography.titleMedium)
                        SegmentedControl(listOf("1정거장 전", "2정거장 전", "3정거장 전"), stopsBefore - 1) { i ->
                            stopsBefore = i + 1
                            prefs.alertStopsBefore = i + 1
                            alertsChanged()
                        }
                        Column {
                            SettingSwitch("잠금화면·상단 알림", "화면이 꺼져 있어도 알림으로 확실히 알려줘요", headsUp) {
                                headsUp = it; prefs.alertHeadsUp = it
                            }
                            SettingSwitch("진동", null, vibrate) { vibrate = it; prefs.alertVibrate = it }
                            SettingSwitch("음성 안내", "“다음 역은 목적지인 강남역입니다” (이어폰 추천)", tts) {
                                tts = it; prefs.alertTts = it
                            }
                            SettingSwitch("매 역 음성 안내", "“이번 역은 ○○입니다”를 역마다 읽어줘요", eachStation) {
                                eachStation = it; prefs.announceEachStation = it
                            }
                            SettingSwitch("강력 알람 (졸음 방지)", "확인을 누를 때까지 알람음이 반복돼요", strong) {
                                strong = it; prefs.alertStrong = it
                            }
                        }
                    }
                }
                item {
                    SectionCard("편의 기능", accent = SubwayPalette.Blue) {
                        Column {
                            SettingSwitch(
                                "지하에서도 정거장 세기",
                                "GPS가 안 잡히면 휴대폰 흔들림으로 열차가 서고 떠나는 걸 세서 역을 따라가요",
                                motionOn,
                            ) { motionOn = it; prefs.motionCounting = it; alertsChanged() }
                            SettingSwitch(
                                "배터리 아끼기",
                                "목적지가 멀 땐 위치를 6~10초마다, 3정거장 안으로 오면 2초마다 확인해요",
                                batteryOn,
                            ) { batteryOn = it; prefs.batterySaver = it; alertsChanged() }
                            SettingSwitch(
                                "막차 알림",
                                "경로의 막차가 15분 안으로 다가오거나 환승 막차를 놓칠 것 같으면 알려줘요 (1~9호선)",
                                lastTrainOn,
                                divider = false,
                            ) { lastTrainOn = it; prefs.lastTrainAlert = it; alertsChanged() }
                        }
                    }
                }
                item {
                    SectionCard("화면 · 글자 크기 · 팝업", accent = SubwayPalette.Sky) {
                        Text("화면 밝기", style = MaterialTheme.typography.titleMedium)
                        SegmentedControl(listOf("🌙 어둡게", "☀️ 밝게", "휴대폰 따라"), themeMode) { i -> onThemeModeChange(i) }
                        LabeledSlider(
                            "앱 글자 크기", "${(fontScale * 100).roundToInt()}%", fontScale, 1.0f..1.6f, 5,
                            onChange = onFontScaleChange,
                            onFinished = { prefs.appFontScale = fontScale },
                        )
                        LabeledSlider(
                            "팝업 글자 크기", "${(popupScale * 100).roundToInt()}%", popupScale,
                            AppPrefs.MIN_POPUP_SCALE..AppPrefs.MAX_POPUP_SCALE, 11,
                            onChange = { popupScale = it },
                            onFinished = {
                                prefs.popupScale = popupScale
                                SubwayOverlayService.send(ctx, SubwayOverlayService.ACTION_SET_STYLE)
                            },
                        )
                        LabeledSlider(
                            "팝업 진하기", "$popupAlpha%", popupAlpha.toFloat(), 50f..100f, 9,
                            onChange = { popupAlpha = it.roundToInt() },
                            onFinished = {
                                prefs.popupAlpha = popupAlpha
                                SubwayOverlayService.send(ctx, SubwayOverlayService.ACTION_SET_STYLE)
                            },
                        )
                        PopupPreview(popupScale, popupAlpha)
                    }
                }
                item {
                    SectionCard("탑승 자동 감지", accent = SubwayPalette.Purple) {
                        SettingSwitch(
                            "지하철 탑승 감지 시 알려주기",
                            "탑승이 감지되면 알림이 와요. 누르면 전광판이 켜집니다. (버스·차량에서도 감지될 수 있어요)",
                            autoLaunch,
                            divider = false,
                        ) { on ->
                            autoLaunch = on
                            prefs.autoLaunch = on
                            if (on) {
                                if (perms.activity) BoardingDetector.register(ctx)
                                else permLauncher.launch(arrayOf(Manifest.permission.ACTIVITY_RECOGNITION))
                            } else {
                                BoardingDetector.unregister(ctx)
                            }
                        }
                        if (autoLaunch && !perms.activity) {
                            AlertBanner("‘신체 활동’ 권한이 있어야 탑승을 감지할 수 있어요.", SubwayPalette.Amber)
                        }
                    }
                }
                if (perms.coreReady) {
                    item { PermissionsCard(perms, ::requestCore, ctx) }
                }
                item { TipsCard() }
            }
        }
        pickCommute?.let { forHome ->
            StationPickerDialog(
                title = if (forHome) "🏠 집 근처 역" else "🏢 회사 근처 역",
                repo = repo,
                suggestions = (listOfNotNull(destination) + favorites + recents).distinct(),
                onDismiss = { pickCommute = null },
                onPick = { name ->
                    if (forHome) { homeStation = name; prefs.homeStation = name } else { workStation = name; prefs.workStation = name }
                    pickCommute = null
                    com.example.subwayminipopup.widget.CommuteWidget.refresh(ctx)
                    toast((if (forHome) "🏠 집" else "🏢 회사") + "역을 ${name}(으)로 정했어요.")
                },
            )
        }
    }
}

@SuppressLint("MissingPermission")
internal fun fetchLocation(ctx: Context, onResult: (Double, Double) -> Unit) {
    try {
        val client = LocationServices.getFusedLocationProviderClient(ctx)
        client.lastLocation.addOnSuccessListener { l -> if (l != null) onResult(l.latitude, l.longitude) }
        client.getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, null)
            .addOnSuccessListener { l -> if (l != null) onResult(l.latitude, l.longitude) }
    } catch (_: Exception) {
    }
}

private fun formatDist(m: Double): String =
    if (m >= 1000) String.format(Locale.KOREA, "%.1fkm", m / 1000) else "${m.roundToInt()}m"

private fun etaText(seconds: Int): String =
    SimpleDateFormat("HH:mm", Locale.KOREA).format(Date(System.currentTimeMillis() + seconds * 1000L))

@Composable
private fun Header(running: Boolean, simulating: Boolean) {
    Row(Modifier.padding(horizontal = 2.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        BrandMark(46.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "지하철 다음역",
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text("수도권 24개 노선 · 하차·환승 알림", style = MaterialTheme.typography.bodyMedium, color = SubwayPalette.SubText)
        }
        Spacer(Modifier.width(8.dp))
        val (c, t) = when {
            simulating -> SubwayPalette.Blue to "모의 주행"
            running -> SubwayPalette.Green to "운행 중"
            else -> SubwayPalette.Muted to "꺼짐"
        }
        StatusPill(c, t)
    }
}

/** 꺼져 있을 때 맨 위 큰 카드: 목적지 요약 + 켜기 버튼 */
@Composable
private fun HeroCard(
    repo: StationRepository,
    destination: String?,
    plan: RoutePlan?,
    origin: Pair<Station, Double>?,
    hasLocation: Boolean,
    onStart: () -> Unit,
    onSim: () -> Unit,
    extra: @Composable () -> Unit = {},
) {
    val soft = Color.White.copy(alpha = 0.78f)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(28.dp))
            .background(SubwayPalette.Hero)
            .padding(22.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (destination != null) {
            Text("목적지", style = MaterialTheme.typography.titleSmall, color = soft)
            Row(verticalAlignment = Alignment.CenterVertically) {
                FitText(
                    destination,
                    MaterialTheme.typography.headlineLarge,
                    color = Color.White,
                    modifier = Modifier.weight(1f, fill = false),
                    minScale = 0.6f,
                )
                Spacer(Modifier.width(10.dp))
                val group = remember(destination) { repo.group(destination) }
                group?.stations?.distinctBy { it.shortLine }?.take(4)?.forEach {
                    LineBadge(it.shortLine, it.colorHex, 26.dp)
                    Spacer(Modifier.width(4.dp))
                }
            }
            Text(
                when {
                    plan != null && plan.isArrived -> "지금 ${destination}역 근처에 있어요"
                    plan != null && origin != null ->
                        "${origin.first.cleanName}에서 약 ${plan.totalMinutes}분 · 환승 ${plan.transfers}회 · ${etaText(plan.totalSeconds)} 도착"
                    hasLocation -> "현재 위치를 찾는 중이에요…"
                    else -> "위치를 허용하면 걸리는 시간을 알려드려요"
                },
                style = MaterialTheme.typography.bodyLarge,
                color = Color.White.copy(alpha = 0.9f),
            )
            extra()
        } else {
            Text("시작하기", style = MaterialTheme.typography.titleSmall, color = soft)
            Text("어디로 가세요?", style = MaterialTheme.typography.headlineLarge, color = Color.White)
            Text(
                "목적지를 정하면 환승역과 내릴 역 전에 알려드려요.",
                style = MaterialTheme.typography.bodyLarge,
                color = Color.White.copy(alpha = 0.9f),
            )
        }
        Spacer(Modifier.height(4.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(62.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Color.White)
                .clickable(onClick = onStart),
            contentAlignment = Alignment.Center,
        ) {
            Text("▶  전광판 켜기", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Black), color = Color(0xFF2848C9))
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(54.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color.White.copy(alpha = 0.16f))
                .clickable(onClick = onSim),
            contentAlignment = Alignment.Center,
        ) {
            FitText(
                if (destination != null) "${destination}까지 모의 주행" else "모의 주행으로 미리 보기",
                MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = Color.White,
                minScale = 0.7f,
            )
        }
        Text(
            "모의 주행은 GPS 없이 1~2분 동안 실제 경로를 따라 달리며 알림을 미리 보여줘요.",
            style = MaterialTheme.typography.bodyMedium,
            color = soft,
        )
    }
}

/** 켜져 있을 때 맨 위 카드: 노선 색 띠 + 실시간 전광판 + 조작 버튼 */
@Composable
private fun LiveCard(
    repo: StationRepository,
    live: SubwayRouteState?,
    simulating: Boolean,
    onReverse: () -> Unit,
    onShowPopup: () -> Unit,
    onStop: () -> Unit,
    onRealGps: () -> Unit,
    extra: @Composable () -> Unit = {},
) {
    val lineColor = parseLineColor(live?.lineColorHex, SubwayPalette.Blue)
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(26.dp),
        colors = CardDefaults.cardColors(containerColor = SubwayPalette.Card),
        border = BorderStroke(1.dp, SubwayPalette.Hairline),
    ) {
        Box(Modifier.fillMaxWidth().height(6.dp).background(lineColor))
        Column(
            Modifier.padding(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (live != null && (live.currentStation != null || live.statusMessage.isNotEmpty())) {
                LiveBoard(live, repo)
            } else {
                Text(
                    "위치를 찾는 중이에요… 역 근처에서 자동으로 표시됩니다.",
                    style = MaterialTheme.typography.titleMedium,
                    color = SubwayPalette.SubText,
                )
            }
            extra()
            if (LiveStore.popupClosed) {
                Text(
                    "📺 전광판은 닫아 두었어요. 안내(소리·진동·알림)는 계속돼요. ‘📌 팝업’을 누르면 다시 떠요.",
                    style = MaterialTheme.typography.titleMedium,
                    color = SubwayPalette.SkyText,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionTile("⇄ 방향", Modifier.weight(1f), onClick = onReverse)
                ActionTile("📌 팝업", Modifier.weight(1f), onClick = onShowPopup)
                ActionTile(
                    "끄기", Modifier.weight(1f),
                    color = SubwayPalette.RedSoftText, background = SubwayPalette.Red.copy(alpha = 0.14f), onClick = onStop,
                )
            }
            if (simulating) {
                ActionTile(
                    "실제 GPS로 바꾸기", Modifier.fillMaxWidth(),
                    color = Color.White, background = SubwayPalette.Blue, onClick = onRealGps,
                )
            }
        }
    }
}

@Composable
private fun ActionTile(
    label: String,
    modifier: Modifier,
    color: Color = SubwayPalette.Text,
    background: Color = SubwayPalette.CardHigh,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .height(54.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(background)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        FitText(label, MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold), color = color, minScale = 0.7f)
    }
}

/** 목적지까지 경로: 경로 후보 + 타임라인 */
@Composable
private fun RouteCard(
    repo: StationRepository,
    destination: String,
    plan: RoutePlan?,
    origin: Pair<Station, Double>?,
    routeOptions: List<RouteOption>,
    routeMode: RouteMode,
    routeVia: List<String>?,
    onPin: (RouteOption) -> Unit,
    onUnpin: () -> Unit,
    isFavorite: Boolean,
    onToggleFav: () -> Unit,
    onClear: () -> Unit,
    hasLocation: Boolean,
    onLocate: () -> Unit,
    lastTrain: LastTrainInfo? = null,
    quickExit: QuickExit? = null,
) {
    SectionCard(
        "${destination}까지 경로",
        accent = SubwayPalette.Blue,
        trailing = {
            Text(
                if (isFavorite) "★" else "☆",
                fontSize = 26.sp,
                color = if (isFavorite) SubwayPalette.Amber else SubwayPalette.SubText,
                modifier = Modifier.clip(CircleShape).clickable(onClick = onToggleFav).padding(horizontal = 8.dp, vertical = 2.dp),
            )
            TextButton(onClick = onClear) {
                Text("해제", style = MaterialTheme.typography.titleSmall, color = SubwayPalette.SubText)
            }
        },
    ) {
        when {
            plan != null && plan.isArrived ->
                Text("지금 ${destination}역 근처에 있어요.", style = MaterialTheme.typography.titleMedium, color = SubwayPalette.Green)
            plan != null && origin != null -> {
                Text(
                    "출발 · ${origin.first.name} (${formatDist(origin.second)})",
                    style = MaterialTheme.typography.bodyLarge,
                    color = SubwayPalette.SubText,
                )
                if (routeVia != null) {
                    // 고정한 길 + 풀기
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(SubwayPalette.Amber.copy(alpha = 0.14f))
                            .padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "📌 ${viaLabel(routeVia)} 길로 고정",
                            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                            color = SubwayPalette.Text, modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onUnpin) {
                            Text("고정 풀기", style = MaterialTheme.typography.titleSmall, color = SubwayPalette.SkyText)
                        }
                    }
                } else if (routeOptions.size > 1) {
                    Text(
                        "갈 수 있는 길이 ${routeOptions.size}가지예요. 누르면 그 길로 고정돼요.",
                        style = MaterialTheme.typography.bodyLarge, color = SubwayPalette.SubText,
                    )
                }
                if (routeOptions.size > 1) {
                    routeOptions.forEach { opt ->
                        val selected = if (routeVia != null) opt.via == routeVia else routeMode in opt.modes
                        RouteOptionCard(opt, selected = selected, pinned = routeVia != null && opt.via == routeVia) { onPin(opt) }
                    }
                }
                Spacer(Modifier.height(2.dp))
                RouteTimeline(plan, repo)
                quickExit?.let { InfoLine("🚪", "${destination}역 빠른 하차 (가까운 문)", it.text(), SubwayPalette.Sky) }
                lastTrain?.let { LastTrainLine(it) }
            }
            hasLocation -> TextButton(onClick = onLocate) {
                Text("📍 현재 위치로 경로 미리보기", style = MaterialTheme.typography.titleMedium, color = SubwayPalette.Blue)
            }
            else -> Text(
                "위치 권한을 허용하면 경로·도착 예정 시각을 미리 보여드려요.",
                style = MaterialTheme.typography.bodyLarge,
                color = SubwayPalette.SubText,
            )
        }
    }
}

/** 막차 한 줄: 멀면 차분하게, 가까우면 노랑, 15분 안이거나 지났으면 빨강 */
@Composable
private fun LastTrainLine(info: LastTrainInfo) {
    val left = info.minutesLeft
    val color = when {
        left <= 15 -> SubwayPalette.Red
        left <= 60 -> SubwayPalette.Amber
        else -> SubwayPalette.Purple
    }
    val title = "막차 · ${info.day.label} 시간표" + if (!info.complete) " (일부 구간만)" else ""
    val text = when {
        left < 0 -> info.summary().removePrefix("⚠️ ")
        left > 180 -> "늦어도 ${info.latestDepartText}에는 타야 해요 (${info.station} ${info.line} 막차 ${info.stationLastText})"
        else -> info.summary().removePrefix("🌙 ")
    }
    InfoLine(if (left < 0) "⚠️" else "🌙", title, text, color)
}

/** 출퇴근 한 번에: 큰 출근/퇴근 버튼 + 집·회사 역 바꾸기 */
@Composable
private fun CommuteCard(
    home: String?, work: String?, busHome: String?, busWork: String?,
    onGo: (toWork: Boolean) -> Unit, onSet: (home: Boolean) -> Unit,
) {
    SectionCard("출퇴근 한 번에", accent = SubwayPalette.Green) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CommuteButton(
                "🏢 출근", busWork ?: work?.let { "${it}까지" } ?: "회사역 정하기",
                listOf(Color(0xFF2563EB), Color(0xFF4F46E5)), Modifier.weight(1f),
            ) { onGo(true) }
            CommuteButton(
                "🏠 퇴근", busHome ?: home?.let { "${it}까지" } ?: "집역 정하기",
                listOf(Color(0xFF059669), Color(0xFF0D9488)), Modifier.weight(1f),
            ) { onGo(false) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { onSet(true) }, modifier = Modifier.weight(1f)) {
                Text("🏠 집: ${home ?: "정하기"}", style = MaterialTheme.typography.titleSmall, color = SubwayPalette.SubText, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            TextButton(onClick = { onSet(false) }, modifier = Modifier.weight(1f)) {
                Text("🏢 회사: ${work ?: "정하기"}", style = MaterialTheme.typography.titleSmall, color = SubwayPalette.SubText, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Text(
            "바탕화면에 ‘지하철 다음역’ 위젯을 놓거나 앱 아이콘을 길게 누르면, 앱을 열지 않고도 출근·퇴근 안내를 바로 켤 수 있어요. " +
                "버스로 다니면 버스 탭에서 탈 곳·내릴 곳을 고르고 ‘출근으로 저장’을 누르세요.",
            style = MaterialTheme.typography.bodyMedium,
            color = SubwayPalette.SubText,
        )
    }
}

@Composable
private fun CommuteButton(title: String, sub: String, colors: List<Color>, modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier
            .clip(RoundedCornerShape(20.dp))
            .background(androidx.compose.ui.graphics.Brush.linearGradient(colors))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(title, style = MaterialTheme.typography.headlineSmall, color = Color.White)
        FitText(sub, MaterialTheme.typography.titleMedium, color = Color.White.copy(alpha = 0.9f), minScale = 0.7f)
    }
}

/** 역 하나 고르기 창 (검색 + 추천) */
@Composable
private fun StationPickerDialog(
    title: String,
    repo: StationRepository,
    suggestions: List<String>,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
) {
    var q by remember { mutableStateOf("") }
    val results = remember(q) { if (q.isBlank()) emptyList() else repo.search(q, 8) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SubwayPalette.Card,
        title = { Text(title, style = MaterialTheme.typography.headlineSmall) },
        text = {
            Column(
                Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = q,
                    onValueChange = { q = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text("역 이름 또는 초성", color = SubwayPalette.Muted) },
                    leadingIcon = { Text("🔍", fontSize = 18.sp) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { results.firstOrNull()?.let { onPick(it.name) } }),
                    textStyle = MaterialTheme.typography.titleMedium,
                    shape = RoundedCornerShape(16.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = SubwayPalette.CardHigh,
                        unfocusedContainerColor = SubwayPalette.CardHigh,
                        focusedBorderColor = SubwayPalette.Blue,
                        unfocusedBorderColor = Color.Transparent,
                        cursorColor = SubwayPalette.Blue,
                    ),
                )
                if (q.isNotBlank()) {
                    if (results.isEmpty()) Text("검색 결과가 없어요.", style = MaterialTheme.typography.bodyLarge, color = SubwayPalette.SubText)
                    results.forEach { g -> SearchResultRow(g) { onPick(g.name) } }
                } else if (suggestions.isNotEmpty()) {
                    Text("자주 쓰는 역", style = MaterialTheme.typography.titleSmall, color = SubwayPalette.SubText)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        suggestions.take(10).forEach { name -> StationChip(name, repo, false) { onPick(name) } }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("닫기", color = SubwayPalette.SubText) } },
    )
}

private fun modeColor(m: RouteMode): Color = when (m) {
    RouteMode.FAST -> SubwayPalette.Sky
    RouteMode.FEW_TRANSFERS -> SubwayPalette.Purple
    RouteMode.FEW_STOPS -> SubwayPalette.Green
}

/** 경로 후보 카드: 방식 · 시간 · 타는 노선 · 환승역 */
@Composable
private fun RouteOptionCard(opt: RouteOption, selected: Boolean, pinned: Boolean = false, onClick: () -> Unit) {
    val p = opt.plan
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(if (selected) SubwayPalette.Blue.copy(alpha = 0.12f) else SubwayPalette.CardHigh)
            .border(1.5.dp, if (selected) SubwayPalette.Blue else Color.Transparent, RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FlowRow(
                Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (pinned || opt.modes.isEmpty()) {
                    val c = if (pinned) SubwayPalette.Amber else SubwayPalette.SubText
                    Text(
                        if (pinned) "📌 고정한 길" else "🛤️ 다른 길",
                        style = MaterialTheme.typography.labelLarge,
                        color = c,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(c.copy(alpha = 0.14f))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
                opt.modes.forEach { m ->
                    val c = modeColor(m)
                    Text(
                        "${m.icon} ${m.label}",
                        style = MaterialTheme.typography.labelLarge,
                        color = c,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(c.copy(alpha = 0.12f))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text("${p.totalMinutes}", style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Black))
                Text(
                    "분",
                    style = MaterialTheme.typography.titleSmall,
                    color = SubwayPalette.SubText,
                    modifier = Modifier.padding(start = 2.dp, bottom = 3.dp),
                )
            }
            if (selected) {
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier.size(24.dp).clip(CircleShape).background(SubwayPalette.Blue),
                    contentAlignment = Alignment.Center,
                ) { Text("✓", color = Color.White, fontWeight = FontWeight.Black, fontSize = 14.sp) }
            }
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            p.segments.forEachIndexed { i, seg ->
                if (i > 0) Text("›", color = SubwayPalette.Muted, style = MaterialTheme.typography.titleMedium)
                LineBadge(seg.shortLine, seg.colorHex, 24.dp)
            }
        }
        val via = if (p.transfers > 0) {
            p.segments.drop(if (p.startsWithTransfer) 0 else 1).joinToString(", ") { it.from.cleanName } + " 환승"
        } else "환승 없음"
        Text("$via · ${p.totalStops}역", style = MaterialTheme.typography.bodyMedium, color = SubwayPalette.SubText)
    }
}

/** 고정한 길 이름: "시청 환승", "신도림 → 사당 환승", "갈아타지 않는" */
private fun viaLabel(via: List<String>): String =
    if (via.isEmpty()) "갈아타지 않는" else via.joinToString(" → ") + " 환승"

/** 목적지 고르기: 검색 + 즐겨찾기 + 최근 */
@Composable
private fun SearchCard(
    repo: StationRepository,
    destination: String?,
    query: String,
    onQuery: (String) -> Unit,
    favorites: List<String>,
    recents: List<String>,
    onChoose: (String?) -> Unit,
) {
    SectionCard(if (destination == null) "목적지 정하기" else "목적지 바꾸기", accent = SubwayPalette.Green) {
        if (destination == null) {
            Text("내릴 역을 정하면 환승역·도착 전에 알려드려요.", style = MaterialTheme.typography.bodyLarge, color = SubwayPalette.SubText)
        }
        val results = remember(query) { if (query.isBlank()) emptyList() else repo.search(query, 12) }
        OutlinedTextField(
            value = query,
            onValueChange = onQuery,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text("역 이름 또는 초성 (예: 강남, ㄱㄴ)", color = SubwayPalette.Muted) },
            leadingIcon = { Text("🔍", fontSize = 18.sp) },
            trailingIcon = {
                if (query.isNotEmpty()) TextButton(onClick = { onQuery("") }) { Text("✕", fontSize = 18.sp, color = SubwayPalette.SubText) }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { results.firstOrNull()?.let { onChoose(it.name) } }),
            textStyle = MaterialTheme.typography.titleMedium,
            shape = RoundedCornerShape(16.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = SubwayPalette.CardHigh,
                unfocusedContainerColor = SubwayPalette.CardHigh,
                focusedBorderColor = SubwayPalette.Blue,
                unfocusedBorderColor = Color.Transparent,
                cursorColor = SubwayPalette.Blue,
            ),
        )
        if (query.isNotBlank()) {
            if (results.isEmpty()) Text("검색 결과가 없어요.", style = MaterialTheme.typography.bodyLarge, color = SubwayPalette.SubText)
            results.forEach { g -> SearchResultRow(g) { onChoose(g.name) } }
        } else {
            if (favorites.isNotEmpty()) {
                Text("★ 즐겨찾기", style = MaterialTheme.typography.titleSmall, color = SubwayPalette.Amber)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    favorites.forEach { name -> StationChip(name, repo, name == destination) { onChoose(name) } }
                }
            }
            val recentOnly = recents.filter { it !in favorites }
            if (recentOnly.isNotEmpty()) {
                Text("최근 목적지", style = MaterialTheme.typography.titleSmall, color = SubwayPalette.SubText)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    recentOnly.forEach { name -> StationChip(name, repo, name == destination) { onChoose(name) } }
                }
            }
        }
    }
}

@Composable
private fun SearchResultRow(g: StationGroup, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(SubwayPalette.CardHigh)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(g.name, style = MaterialTheme.typography.titleLarge)
            val full = g.stations.first().name
            if (full != g.name) Text(full, style = MaterialTheme.typography.bodyMedium, color = SubwayPalette.SubText)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            g.stations.distinctBy { it.shortLine }.forEach { LineBadge(it.shortLine, it.colorHex, 26.dp) }
        }
    }
}

@Composable
private fun StationChip(name: String, repo: StationRepository, selected: Boolean, onClick: () -> Unit) {
    val g = remember(name) { repo.group(name) }
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) SubwayPalette.Blue.copy(alpha = 0.18f) else SubwayPalette.CardHigh)
            .border(1.5.dp, if (selected) SubwayPalette.Blue else Color.Transparent, RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        g?.stations?.distinctBy { it.shortLine }?.take(3)?.forEach {
            Box(Modifier.size(9.dp).clip(CircleShape).background(parseLineColor(it.colorHex)))
            Spacer(Modifier.width(3.dp))
        }
        Spacer(Modifier.width(4.dp))
        Text(name, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun ChoiceChip(label: String, colorHex: String?, selected: Boolean, onClick: () -> Unit) {
    val color = if (colorHex != null) parseLineColor(colorHex) else SubwayPalette.Blue
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) color.copy(alpha = 0.22f) else SubwayPalette.CardHigh)
            .border(1.5.dp, if (selected) color else Color.Transparent, RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (colorHex != null) {
            Box(Modifier.size(11.dp).clip(CircleShape).background(color))
            Spacer(Modifier.width(7.dp))
        }
        Text(
            label,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            color = if (selected) Color.White else SubwayPalette.Text,
        )
    }
}

@Composable
private fun LineCard(repo: StationRepository, selected: String, onChoose: (String) -> Unit) {
    SectionCard("탑승 호선", accent = SubwayPalette.Indigo) {
        Text(
            "보통은 ‘자동’이 편해요. 여러 노선이 겹치는 곳에서 엉뚱한 노선으로 잡히면 타는 호선을 고정하세요.",
            style = MaterialTheme.typography.bodyMedium,
            color = SubwayPalette.SubText,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ChoiceChip("자동", null, selected == AppPrefs.AUTO) { onChoose(AppPrefs.AUTO) }
            repo.families.forEach { f -> ChoiceChip(f.label, f.colorHex, selected == f.key) { onChoose(f.key) } }
        }
    }
}

@Composable
private fun LabeledSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    onChange: (Float) -> Unit,
    onFinished: () -> Unit,
) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Text(
                valueText,
                style = MaterialTheme.typography.titleSmall,
                color = SubwayPalette.Blue,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(SubwayPalette.Blue.copy(alpha = 0.14f))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = range,
            steps = steps,
            onValueChangeFinished = onFinished,
            colors = SliderDefaults.colors(
                thumbColor = Color.White,
                activeTrackColor = SubwayPalette.Blue,
                inactiveTrackColor = SubwayPalette.Line,
                activeTickColor = Color.White.copy(alpha = 0.35f),
                inactiveTickColor = SubwayPalette.Muted,
            ),
        )
    }
}

@Composable
private fun PermissionsCard(perms: PermState, requestCore: () -> Unit, ctx: Context) {
    SectionCard(
        if (perms.coreReady) "권한" else "먼저 권한을 허용해 주세요",
        accent = if (perms.coreReady) SubwayPalette.Green else SubwayPalette.Amber,
    ) {
        PermissionRow(
            "정확한 위치",
            if (perms.location && !perms.fine) "‘정확한 위치’를 켜야 역을 구분할 수 있어요" else "현재역을 찾는 데 필요해요",
            perms.fine, "허용",
        ) { requestCore() }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            PermissionRow("알림", "잠금화면 전광판·하차 알림에 필요해요", perms.notifications, "허용") {
                if (!perms.location) requestCore()
                else runCatching {
                    ctx.startActivity(
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }
        }
        PermissionRow("다른 앱 위에 표시", "미니 팝업 전광판 (없어도 알림으로 안내해요)", perms.overlay, "설정") {
            runCatching {
                ctx.startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
        PermissionRow("배터리 최적화 제외 (권장)", "지하·장시간 이동 중 추적이 끊기지 않게 해요", perms.battery, "설정") {
            val ok = runCatching {
                @SuppressLint("BatteryLife")
                val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(i)
            }.isSuccess
            if (!ok) runCatching {
                ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }
}

/** 전광판이 저절로 꺼지지 않게: 배터리 제한 풀기 안내 */
@Composable
private fun KeepAliveCard(ctx: Context) {
    SectionCard("📵 전광판이 저절로 꺼지나요?", accent = SubwayPalette.Amber) {
        Text(
            "휴대폰이 배터리를 아끼려고 앱을 멈추면 전광판이 사라져요. 아래 단추를 누르고 '허용'을 고르세요.",
            style = MaterialTheme.typography.bodyLarge, color = SubwayPalette.Text,
        )
        Button(
            onClick = {
                val ok = runCatching {
                    @SuppressLint("BatteryLife")
                    val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    ctx.startActivity(i)
                }.isSuccess
                if (!ok) runCatching {
                    ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            },
            modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = SubwayPalette.Amber, contentColor = Color(0xFF1F1300)),
        ) { Text("🔋 배터리 제한 풀기", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold) }
        Text(
            "삼성 휴대폰은 하나 더: 설정 → 애플리케이션 → 지하철 다음역 → 배터리 → '제한 없음'.",
            style = MaterialTheme.typography.bodyLarge, color = SubwayPalette.SubText,
        )
        TextButton(onClick = {
            runCatching {
                ctx.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }) { Text("앱 설정 열기", style = MaterialTheme.typography.titleMedium, color = SubwayPalette.SkyText) }
    }
}

/** 지난번에 앱이 오류로 멈췄으면 그 내용 (복사해서 보내 주면 고치기 쉬움) */
@Composable
private fun CrashCard(text: String, onClear: () -> Unit) {
    val ctx = LocalContext.current
    SectionCard("⚠️ 전광판이 오류로 멈춘 적이 있어요", accent = SubwayPalette.Red) {
        Text(
            "아래 '복사'를 눌러 대화창에 붙여 보내 주시면 원인을 찾아 고칠게요.",
            style = MaterialTheme.typography.bodyLarge, color = SubwayPalette.Text,
        )
        Text(
            text.lineSequence().take(6).joinToString("\n"),
            style = MaterialTheme.typography.bodySmall, color = SubwayPalette.SubText,
            maxLines = 6, overflow = TextOverflow.Ellipsis,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = {
                    val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
                    cm?.setPrimaryClip(android.content.ClipData.newPlainText("오류 내용", text))
                    android.widget.Toast.makeText(ctx, "오류 내용을 복사했어요", android.widget.Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                shape = RoundedCornerShape(16.dp),
            ) { Text("복사", style = MaterialTheme.typography.titleMedium) }
            TextButton(onClick = onClear, modifier = Modifier.weight(1f).heightIn(min = 52.dp)) {
                Text("지우기", style = MaterialTheme.typography.titleMedium, color = SubwayPalette.SubText)
            }
        }
    }
}

@Composable
private fun TipsCard() {
    SectionCard("사용 팁", accent = SubwayPalette.Muted) {
        val tips = listOf(
            "팝업의 역 이름 줄을 좌우로 밀면 앞/뒤 역을 미리 볼 수 있어요. (탭하거나 10초 지나면 복귀)",
            "방향이 반대로 잡혔다면 팝업이나 알림의 ⇄ 버튼을 누르세요.",
            "지하에서 신호가 끊기면 역 사이 소요시간으로 위치를 추정해요. (팝업의 보라색 점)",
            "목적지를 지나치거나 반대 방향 열차를 타면 바로 알려드려요.",
            "앱 아이콘을 길게 누르면 ‘전광판 켜기/끄기’ 바로가기가 있어요.",
            "아래 ‘노선도’에서 역을 누르면 바로 목적지로 정할 수 있어요.",
            "‘도착 정보’에 서울시 무료 인증키를 한 번 넣으면 다음 열차가 몇 분 뒤 오는지 보여요.",
        )
        tips.forEachIndexed { i, tip ->
            Row(verticalAlignment = Alignment.Top) {
                Box(
                    Modifier.size(26.dp).clip(CircleShape).background(SubwayPalette.CardHigh),
                    contentAlignment = Alignment.Center,
                ) { Text("${i + 1}", style = MaterialTheme.typography.labelLarge, color = SubwayPalette.SkyText) }
                Spacer(Modifier.width(12.dp))
                Text(tip, style = MaterialTheme.typography.bodyLarge, color = SubwayPalette.SubText, modifier = Modifier.weight(1f))
            }
        }
    }
}
