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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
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
import com.example.subwayminipopup.data.RoutePlan
import com.example.subwayminipopup.data.Station
import com.example.subwayminipopup.data.StationGroup
import com.example.subwayminipopup.data.StationLoader
import com.example.subwayminipopup.data.StationRepository
import com.example.subwayminipopup.data.SubwayRouteState
import com.example.subwayminipopup.location.SubwayPathFinder
import com.example.subwayminipopup.receiver.BoardingDetector
import com.example.subwayminipopup.service.LiveStore
import com.example.subwayminipopup.service.SubwayOverlayService
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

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
fun HomeScreen(fontScale: Float, onFontScaleChange: (Float) -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { AppPrefs(ctx) }
    val repo = remember { StationLoader.get(ctx) }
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
    var stopsBefore by remember { mutableIntStateOf(prefs.alertStopsBefore) }
    var headsUp by remember { mutableStateOf(prefs.alertHeadsUp) }
    var vibrate by remember { mutableStateOf(prefs.alertVibrate) }
    var tts by remember { mutableStateOf(prefs.alertTts) }
    var eachStation by remember { mutableStateOf(prefs.announceEachStation) }
    var strong by remember { mutableStateOf(prefs.alertStrong) }
    var autoLaunch by remember { mutableStateOf(prefs.autoLaunch) }
    var popupScale by remember { mutableFloatStateOf(prefs.popupScale) }
    var popupAlpha by remember { mutableIntStateOf(prefs.popupAlpha) }

    LaunchedEffect(Unit) {
        if (prefs.autoLaunch && BoardingDetector.hasPermission(ctx)) BoardingDetector.register(ctx)
    }

    // ── 경로 미리보기 출발역: 운행 중이면 현재역, 아니면 현재 위치에서 가장 가까운 역
    val live = LiveStore.state
    val running = LiveStore.running
    val simulating = LiveStore.simulating
    var myPos by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    LaunchedEffect(perms.location) {
        if (perms.location && myPos == null) fetchLocation(ctx) { lat, lng -> myPos = lat to lng }
    }
    val lockKey = selectedLine.takeIf { it != AppPrefs.AUTO }
    val origin: Pair<Station, Double>? = live?.currentStation?.let { it to live.distanceMeters.toDouble() }
        ?: myPos?.let { (lat, lng) -> repo.nearest(lat, lng, lockKey, 1).firstOrNull() }
    val plan: RoutePlan? = remember(origin?.first?.id, destination) {
        val o = origin?.first
        val d = destination
        if (o != null && d != null) pathFinder.plan(o, d) else null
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

    Scaffold(
        containerColor = SubwayPalette.Navy,
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().imePadding(),
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp,
                top = pad.calculateTopPadding() + 12.dp,
                bottom = pad.calculateBottomPadding() + 32.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item { Header(running, simulating) }
            if (!perms.coreReady) {
                item {
                    PermissionsCard(perms, ::requestCore, ctx)
                }
            }
            item {
                ControlCard(
                    running = running, simulating = simulating, live = live, destination = destination,
                    onStart = { startBoard(false) }, onSim = { startBoard(true) }, onStop = ::stopBoard,
                    onReverse = { SubwayOverlayService.send(ctx, SubwayOverlayService.ACTION_REVERSE) },
                )
            }
            item {
                DestinationCard(
                    repo = repo, destination = destination, query = query, onQuery = { query = it },
                    favorites = favorites, recents = recents, plan = plan, origin = origin,
                    hasLocation = perms.location,
                    onChoose = ::chooseDestination,
                    onToggleFav = { name ->
                        val added = prefs.toggleFavorite(name)
                        favorites = prefs.favorites
                        toast(if (added) "★ 즐겨찾기에 추가했어요." else "즐겨찾기에서 뺐어요.")
                    },
                    onLocate = { fetchLocation(ctx) { lat, lng -> myPos = lat to lng } },
                )
            }
            item { LineCard(repo, selectedLine, ::chooseLine) }
            item {
                SectionCard("🔔 알림 설정") {
                    Text("목적지·환승역 몇 정거장 전에 알릴까요?", style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (n in 1..3) {
                            ChoiceChip("${n}정거장 전", null, stopsBefore == n) {
                                stopsBefore = n
                                prefs.alertStopsBefore = n
                                alertsChanged()
                            }
                        }
                    }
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
            item {
                SectionCard("🔠 글자 크기 · 팝업") {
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
                SectionCard("🤖 탑승 자동 감지") {
                    SettingSwitch(
                        "지하철 탑승 감지 시 알려주기",
                        "탑승이 감지되면 알림이 와요. 누르면 전광판이 켜집니다. (버스·차량에서도 감지될 수 있어요)",
                        autoLaunch,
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
                        Text("⚠️ ‘신체 활동’ 권한이 있어야 탑승을 감지할 수 있어요.", color = SubwayPalette.Amber)
                    }
                }
            }
            if (perms.coreReady) {
                item { PermissionsCard(perms, ::requestCore, ctx) }
            }
            item { TipsCard() }
        }
    }
}

@SuppressLint("MissingPermission")
private fun fetchLocation(ctx: Context, onResult: (Double, Double) -> Unit) {
    try {
        val client = LocationServices.getFusedLocationProviderClient(ctx)
        client.lastLocation.addOnSuccessListener { l -> if (l != null) onResult(l.latitude, l.longitude) }
        client.getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, null)
            .addOnSuccessListener { l -> if (l != null) onResult(l.latitude, l.longitude) }
    } catch (_: Exception) {
    }
}

private fun formatDist(m: Double): String =
    if (m >= 1000) String.format(java.util.Locale.KOREA, "%.1fkm", m / 1000) else "${m.roundToInt()}m"

@Composable
private fun Header(running: Boolean, simulating: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("🚇", fontSize = 34.sp)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text("지하철 미니 전광판", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.ExtraBold)
            Text(
                "수도권 1~9호선 · 인천 1·2호선 · 하차/환승 알림",
                style = MaterialTheme.typography.bodyMedium,
                color = SubwayPalette.SubText,
            )
        }
        val (c, t) = when {
            simulating -> SubwayPalette.Blue to "모의 주행"
            running -> SubwayPalette.Green to "운행 중"
            else -> SubwayPalette.Muted to "꺼짐"
        }
        Row(
            Modifier
                .clip(RoundedCornerShape(20.dp))
                .background(c.copy(alpha = 0.15f))
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(9.dp).clip(CircleShape).background(c))
            Spacer(Modifier.width(6.dp))
            Text(t, color = c, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun ControlCard(
    running: Boolean,
    simulating: Boolean,
    live: SubwayRouteState?,
    destination: String?,
    onStart: () -> Unit,
    onSim: () -> Unit,
    onStop: () -> Unit,
    onReverse: () -> Unit,
) {
    val title = when {
        simulating -> "🧪 모의 주행 중"
        running -> "🟢 실시간 전광판"
        else -> "▶ 시작하기"
    }
    SectionCard(title) {
        if (running) {
            if (live != null && (live.currentStation != null || live.statusMessage.isNotEmpty())) {
                LiveBoard(live)
            } else {
                Text("위치를 찾는 중이에요… 역 근처에서 자동으로 표시됩니다.", color = SubwayPalette.SubText)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onReverse, modifier = Modifier.weight(1f).height(52.dp)) { Text("⇄ 방향") }
                if (simulating) {
                    FilledTonalButton(onClick = onStart, modifier = Modifier.weight(1.2f).height(52.dp)) { Text("실제 GPS로") }
                }
                Button(
                    onClick = onStop,
                    modifier = Modifier.weight(1f).height(52.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7F1D1D), contentColor = Color.White),
                ) { Text("끄기") }
            }
        } else {
            Button(
                onClick = onStart,
                modifier = Modifier.fillMaxWidth().height(64.dp),
                shape = RoundedCornerShape(18.dp),
            ) {
                Text("전광판 켜기", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            }
            FilledTonalButton(onClick = onSim, modifier = Modifier.fillMaxWidth().height(54.dp)) {
                Text(
                    if (destination != null) "🧪 ${destination}까지 모의 주행" else "🧪 모의 주행 (테스트)",
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            Text(
                "모의 주행은 GPS 없이 실제 경로를 따라 1~2분 동안 달리면서 환승·하차 알림을 미리 보여줘요.",
                style = MaterialTheme.typography.bodyMedium,
                color = SubwayPalette.SubText,
            )
        }
    }
}

@Composable
private fun DestinationCard(
    repo: StationRepository,
    destination: String?,
    query: String,
    onQuery: (String) -> Unit,
    favorites: List<String>,
    recents: List<String>,
    plan: RoutePlan?,
    origin: Pair<Station, Double>?,
    hasLocation: Boolean,
    onChoose: (String?) -> Unit,
    onToggleFav: (String) -> Unit,
    onLocate: () -> Unit,
) {
    SectionCard("🎯 목적지 · 하차 알림") {
        if (destination != null) {
            val group = remember(destination) { repo.group(destination) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(destination, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.ExtraBold)
                Spacer(Modifier.width(8.dp))
                group?.stations?.distinctBy { it.shortLine }?.forEach {
                    LineBadge(it.shortLine, it.colorHex, 24.dp)
                    Spacer(Modifier.width(4.dp))
                }
                Spacer(Modifier.weight(1f))
                val fav = destination in favorites
                TextButton(onClick = { onToggleFav(destination) }) {
                    Text(if (fav) "★" else "☆", fontSize = 26.sp, color = if (fav) SubwayPalette.Amber else SubwayPalette.SubText)
                }
                TextButton(onClick = { onChoose(null) }) { Text("해제") }
            }
            when {
                plan != null && plan.isArrived -> Text("지금 ${destination}역 근처에 있어요.", color = SubwayPalette.Green)
                plan != null && origin != null -> {
                    Text(
                        "📍 가까운 역: ${origin.first.name} (${formatDist(origin.second)})",
                        style = MaterialTheme.typography.bodyLarge,
                        color = SubwayPalette.SubText,
                    )
                    RouteTimeline(plan, repo)
                }
                hasLocation -> TextButton(onClick = onLocate) { Text("📍 현재 위치로 경로 미리보기") }
                else -> Text("위치 권한을 허용하면 경로·도착 예정 시각을 미리 보여드려요.", color = SubwayPalette.SubText)
            }
        } else {
            Text("내릴 역을 정하면 환승역·도착 전에 알려드려요.", color = SubwayPalette.SubText)
        }

        val results = remember(query) { if (query.isBlank()) emptyList() else repo.search(query, 12) }
        OutlinedTextField(
            value = query,
            onValueChange = onQuery,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("🔍 역 이름 또는 초성 (예: 강남, ㄱㄴ)") },
            trailingIcon = {
                if (query.isNotEmpty()) TextButton(onClick = { onQuery("") }) { Text("✕", fontSize = 18.sp) }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { results.firstOrNull()?.let { onChoose(it.name) } }),
            textStyle = MaterialTheme.typography.titleMedium,
            shape = RoundedCornerShape(14.dp),
        )
        if (query.isNotBlank()) {
            if (results.isEmpty()) Text("검색 결과가 없어요.", color = SubwayPalette.SubText)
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
                Text("🕘 최근 목적지", style = MaterialTheme.typography.titleSmall, color = SubwayPalette.SubText)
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
            .clip(RoundedCornerShape(14.dp))
            .background(SubwayPalette.CardHigh)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(g.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            val full = g.stations.first().name
            if (full != g.name) Text(full, style = MaterialTheme.typography.bodyMedium, color = SubwayPalette.SubText)
        }
        g.stations.distinctBy { it.shortLine }.forEach {
            LineBadge(it.shortLine, it.colorHex, 26.dp)
            Spacer(Modifier.width(4.dp))
        }
    }
}

@Composable
private fun StationChip(name: String, repo: StationRepository, selected: Boolean, onClick: () -> Unit) {
    val g = remember(name) { repo.group(name) }
    Row(
        Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else SubwayPalette.CardHigh)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        g?.stations?.distinctBy { it.shortLine }?.take(3)?.forEach {
            Box(Modifier.size(10.dp).clip(CircleShape).background(parseLineColor(it.colorHex)))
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
            .clip(RoundedCornerShape(20.dp))
            .background(if (selected) color.copy(alpha = 0.28f) else SubwayPalette.CardHigh)
            .border(2.dp, if (selected) color else Color.Transparent, RoundedCornerShape(20.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (colorHex != null) {
            Box(Modifier.size(12.dp).clip(CircleShape).background(color))
            Spacer(Modifier.width(6.dp))
        }
        Text(
            label,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
        )
    }
}

@Composable
private fun LineCard(repo: StationRepository, selected: String, onChoose: (String) -> Unit) {
    SectionCard("🚇 탑승 호선") {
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
            Text(valueText, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = SubwayPalette.Blue)
        }
        Slider(value = value, onValueChange = onChange, valueRange = range, steps = steps, onValueChangeFinished = onFinished)
    }
}

@Composable
private fun PermissionsCard(perms: PermState, requestCore: () -> Unit, ctx: Context) {
    SectionCard(if (perms.coreReady) "✅ 권한" else "⚠️ 먼저 권한을 허용해 주세요") {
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

@Composable
private fun TipsCard() {
    SectionCard("💡 사용 팁") {
        val tips = listOf(
            "팝업의 역 이름 줄을 좌우로 밀면 앞/뒤 역을 미리 볼 수 있어요. (탭하거나 10초 지나면 복귀)",
            "방향이 반대로 잡혔다면 팝업이나 알림의 ⇄ 버튼을 누르세요.",
            "지하에서 신호가 끊기면 역 사이 소요시간으로 위치를 추정해요. (팝업의 보라색 점)",
            "목적지를 지나치거나 반대 방향 열차를 타면 바로 알려드려요.",
            "앱 아이콘을 길게 누르면 ‘전광판 켜기/끄기’ 바로가기가 있어요.",
        )
        tips.forEach { Text("• $it", style = MaterialTheme.typography.bodyLarge, color = SubwayPalette.SubText) }
        Spacer(Modifier.height(2.dp))
    }
}
