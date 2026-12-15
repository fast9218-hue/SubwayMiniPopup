package com.example.subwayminipopup

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.subwayminipopup.bus.BusApiFixed
import com.example.subwayminipopup.data.*
import com.example.subwayminipopup.service.SubwayOverlayService

enum class AppTab(val label: String) {
    HOME("홈·출퇴근"),
    PLANNER("통합 경로"),
    BUS("버스·정류장"),
    SETTINGS("설정·진단")
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            var isDark by remember { mutableStateOf(true) }
            val scheme = if (isDark) {
                darkColorScheme(
                    primary = Color(0xFF3B82F6),
                    background = Color(0xFF0B0F17),
                    surface = Color(0xFF131926),
                    surfaceVariant = Color(0xFF1C2436)
                )
            } else {
                lightColorScheme(
                    primary = Color(0xFF2563EB),
                    background = Color(0xFFF8FAFC),
                    surface = Color(0xFFFFFFFF),
                    surfaceVariant = Color(0xFFF1F5F9)
                )
            }

            MaterialTheme(colorScheme = scheme) {
                SubwayMiniPopupProApp(
                    isDark = isDark,
                    onToggleTheme = { isDark = !isDark },
                    onLaunchOverlay = { trip ->
                        SubwayOverlayService.activeTripFlow.value = trip
                        if (!Settings.canDrawOverlays(this)) {
                            startActivity(
                                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                            )
                        } else {
                            startForegroundService(Intent(this, SubwayOverlayService::class.java))
                        }
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubwayMiniPopupProApp(
    isDark: Boolean,
    onToggleTheme: () -> Unit,
    onLaunchOverlay: (MultimodalTrip) -> Unit
) {
    val context = LocalContext.current
    var repo by remember { mutableStateOf<SubwayDataRepository?>(null) }
    val pathFinder = remember(repo) { repo?.let { SubwayPathFinder(it) } }
    var currentTab by remember { mutableStateOf(AppTab.HOME) }
    var settings by remember { mutableStateOf(PopupSettings()) }

    LaunchedEffect(Unit) {
        repo = SubwayDataRepository.load(context)
    }

    var workCommute by remember {
        mutableStateOf(
            MultimodalTrip(
                id = "work",
                title = "출근 경로",
                originLabel = "인하대후문 (버스)",
                destLabel = "역삼세무서 (버스)",
                legs = listOf(
                    BusLeg("511", "R511", "인천", "인하대후문", "37102", "37102", "주안역북부정류장", listOf("인하대후문", "미추홀구청", "제일시장", "주안역북부정류장"), "#10B981", 10, 3),
                    SubwayLeg("1호선", "주안", "신도림", listOf("주안", "부평", "부천", "구로", "신도림"), "3-4", "5-1", "23:53", "#0052A4", 31),
                    SubwayLeg("2호선", "신도림", "강남", listOf("신도림", "사당", "교대", "강남"), "6-2", "5-1", "00:46", "#00A84D", 21),
                    BusLeg("146", "R146", "서울", "강남역·강남역사거리", "22009", "22009", "역삼세무서", listOf("강남역", "역삼세무서"), "#2563EB", 6, 4)
                )
            )
        )
    }

    var homeCommute by remember {
        mutableStateOf(
            MultimodalTrip(
                id = "home",
                title = "퇴근 경로",
                originLabel = "명학 (1호선)",
                destLabel = "제물포 (1호선)",
                legs = listOf(
                    SubwayLeg("1호선(경부)", "명학", "구로", listOf("명학", "안양", "관악", "석수", "금천구청", "독산", "가산디지털단지", "구로"), "4-2", "5-1", "23:55", "#0052A4", 18),
                    SubwayLeg("1호선", "구로", "제물포", listOf("구로", "개봉", "오류동", "온수", "역곡", "소사", "부천", "중동", "송내", "부개", "부평", "백운", "동암", "간석", "주안", "도화", "제물포"), "3-4", "4-4", "00:08", "#0052A4", 34)
                )
            )
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("SubwayMiniPopup", fontWeight = FontWeight.ExtraBold, fontSize = 17.sp)
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Color(0xFF3B82F6).copy(alpha = 0.16f))
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            ) {
                                Text("PRO", color = Color(0xFF3B82F6), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        Text("버스·지하철 통합 실시간 환승", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                actions = {
                    FilledTonalButton(
                        onClick = { onLaunchOverlay(workCommute) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Icon(Icons.Rounded.PictureInPictureAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("팝업", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    IconButton(onClick = onToggleTheme) {
                        Icon(if (isDark) Icons.Rounded.LightMode else Icons.Rounded.DarkMode, contentDescription = "테마 전환")
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar {
                AppTab.entries.forEach { tab ->
                    val icon = when (tab) {
                        AppTab.HOME -> Icons.Rounded.Home
                        AppTab.PLANNER -> Icons.Rounded.AltRoute
                        AppTab.BUS -> Icons.Rounded.DirectionsBus
                        AppTab.SETTINGS -> Icons.Rounded.Tune
                    }
                    NavigationBarItem(
                        selected = currentTab == tab,
                        onClick = { currentTab = tab },
                        icon = { Icon(icon, contentDescription = tab.label) },
                        label = { Text(tab.label, fontSize = 11.sp, fontWeight = FontWeight.SemiBold) }
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding).fillMaxSize()) {
            when (currentTab) {
                AppTab.HOME -> HomeTabContent(repo, workCommute, homeCommute, onLaunchOverlay) { currentTab = AppTab.PLANNER }
                AppTab.PLANNER -> PlannerTabContent(
                    pathFinder = pathFinder,
                    onLaunchOverlay = onLaunchOverlay,
                    onSaveCommute = { isWork, trip ->
                        if (isWork) workCommute = trip.copy(id = "work", title = "출근 경로")
                        else homeCommute = trip.copy(id = "home", title = "퇴근 경로")
                    }
                )
                AppTab.BUS -> BusTabContent(onLaunchOverlay)
                AppTab.SETTINGS -> SettingsTabContent(settings) {
                    settings = it
                    SubwayOverlayService.settingsFlow.value = it
                }
            }
        }
    }
}

@Composable
fun HomeTabContent(
    repo: SubwayDataRepository?,
    work: MultimodalTrip,
    home: MultimodalTrip,
    onLaunchOverlay: (MultimodalTrip) -> Unit,
    onOpenPlanner: () -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        contentPadding = PaddingValues(vertical = 12.dp)
    ) {
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(Brush.linearGradient(listOf(Color(0xFF2563EB), Color(0xFF4338CA))))
                    .padding(18.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("✨ 버스·지하철 원스톱 연동", color = Color(0xFFDBEAFE), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    Text("출퇴근 환승, 팝업 하나로 끝", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.ExtraBold)
                    Text("지하철 빠른하차 문과 연계 버스 도착시간을 실시간 동기화합니다.", color = Color(0xFFE0E7FF), fontSize = 12.sp)
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { onLaunchOverlay(work) },
                            colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFF1D4ED8)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("출근 안내 켜기", fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = onOpenPlanner,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)
                        ) {
                            Text("경로 찾기", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        items(listOf(work, home)) { trip ->
            ElevatedCard(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(trip.title, fontWeight = FontWeight.ExtraBold, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                            Text("약 ${trip.totalMinutes}분", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Button(onClick = { onLaunchOverlay(trip) }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
                            Text("안내 시작", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    Text("${trip.originLabel} → ${trip.destLabel}", fontWeight = FontWeight.ExtraBold, fontSize = 15.sp)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        items(trip.legs.indices.toList()) { idx ->
                            val leg = trip.legs[idx]
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(parseColorSafe(leg.colorHex))
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Text(leg.label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                            if (idx < trip.legs.lastIndex) {
                                Text(" → ", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }

        item {
            ElevatedCard(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "주요 환승역 막차 가드 (${repo?.stations?.size ?: 930}개 역 실데이터)",
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 14.sp
                    )
                    val hubs = listOf("주안", "신도림", "강남", "사당")
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        hubs.take(2).forEach { name ->
                            HubLastTrainTile(name, repo?.getLastTrain(name) ?: "23:53", Modifier.weight(1f))
                        }
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        hubs.drop(2).forEach { name ->
                            HubLastTrainTile(name, repo?.getLastTrain(name) ?: "00:46", Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun HubLastTrainTile(name: String, time: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("${name}역", fontWeight = FontWeight.Bold, fontSize = 13.sp)
            Text(time, color = Color(0xFFF43F5E), fontWeight = FontWeight.ExtraBold, fontSize = 13.sp)
        }
    }
}

@Composable
fun PlannerTabContent(
    pathFinder: SubwayPathFinder?,
    onLaunchOverlay: (MultimodalTrip) -> Unit,
    onSaveCommute: (Boolean, MultimodalTrip) -> Unit
) {
    val keyboard = LocalSoftwareKeyboardController.current
    var originQuery by remember { mutableStateOf("인하대후문") }
    var destQuery by remember { mutableStateOf("제일시장") }
    var searchResult by remember { mutableStateOf<MultimodalTrip?>(null) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var savedBanner by remember { mutableStateOf<String?>(null) }

    fun runSearch() {
        keyboard?.hide()
        savedBanner = null
        val pf = pathFinder
        if (pf == null) {
            statusMessage = "노선 데이터를 불러오는 중입니다..."
            return
        }
        val found = pf.planMultimodal(originQuery, destQuery)
        searchResult = found
        statusMessage = if (found == null) {
            "'${originQuery}' → '${destQuery}' 경로를 찾지 못했습니다. 아래 추천 정류장/역 이름을 선택해 보세요."
        } else null
    }

    LaunchedEffect(pathFinder) {
        if (pathFinder != null && searchResult == null) {
            searchResult = pathFinder.planMultimodal(originQuery, destQuery)
        }
    }

    val originHints = remember(originQuery, pathFinder) {
        pathFinder?.searchCandidates(originQuery)?.take(4).orEmpty()
    }
    val destHints = remember(destQuery, pathFinder) {
        pathFinder?.searchCandidates(destQuery)?.take(4).orEmpty()
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            ElevatedCard(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("버스·지하철 통합 경로 탐색", fontWeight = FontWeight.ExtraBold, fontSize = 15.sp)
                        TextButton(onClick = {
                            val t = originQuery; originQuery = destQuery; destQuery = t
                            runSearch()
                        }) {
                            Text("⇄ 전환", fontWeight = FontWeight.Bold)
                        }
                    }

                    OutlinedTextField(
                        value = originQuery,
                        onValueChange = { originQuery = it },
                        label = { Text("출발 (정류장 또는 지하철역)") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next)
                    )
                    if (originHints.isNotEmpty()) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(originHints) { cand ->
                                SuggestionChip(
                                    onClick = { originQuery = cand.name; runSearch() },
                                    label = { Text("${if (cand.kind == "bus") "🚌 " else "🚇 "}${cand.name}", fontSize = 11.sp) }
                                )
                            }
                        }
                    }

                    OutlinedTextField(
                        value = destQuery,
                        onValueChange = { destQuery = it },
                        label = { Text("도착 (정류장 또는 지하철역)") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { runSearch() })
                    )
                    if (destHints.isNotEmpty()) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(destHints) { cand ->
                                SuggestionChip(
                                    onClick = { destQuery = cand.name; runSearch() },
                                    label = { Text("${if (cand.kind == "bus") "🚌 " else "🚇 "}${cand.name}", fontSize = 11.sp) }
                                )
                            }
                        }
                    }

                    Button(
                        onClick = { runSearch() },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("통합 경로 검색", fontWeight = FontWeight.ExtraBold)
                    }
                }
            }
        }

        if (statusMessage != null) {
            item {
                ElevatedCard(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = statusMessage ?: "",
                        modifier = Modifier.padding(16.dp),
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        val trip = searchResult
        if (trip != null) {
            item {
                ElevatedCard(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(trip.title, color = MaterialTheme.colorScheme.primary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                Text(
                                    "${trip.totalMinutes}분 · 환승 ${(trip.legs.size - 1).coerceAtLeast(0)}회",
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 17.sp
                                )
                                Text("${trip.originLabel} → ${trip.destLabel}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Button(onClick = { onLaunchOverlay(trip) }) {
                                Text("안내 시작", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            }
                        }
                        HorizontalDivider()
                        trip.legs.forEach { leg ->
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(parseColorSafe(leg.colorHex))
                                        .padding(horizontal = 8.dp, vertical = 3.dp)
                                ) {
                                    Text(leg.label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                                Column {
                                    Text("${leg.stopNames.firstOrNull() ?: ""} → ${leg.stopNames.lastOrNull() ?: ""} (${leg.estimatedMinutes}분)", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                    val sub = when (leg) {
                                        is SubwayLeg -> "${(leg.stations.size - 1).coerceAtLeast(1)}정거장 · 빠른환승 ${leg.transferDoor ?: "3-4"} · 빠른하차 ${leg.quickExitDoor ?: "5-1"} · 막차 ${leg.lastTrainTime ?: "23:50"}"
                                        is BusLeg -> "${(leg.stops.size - 1).coerceAtLeast(1)}정거장 · 도착 예정 ${leg.nextArrivalMinutes}분 후"
                                    }
                                    Text(sub, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        HorizontalDivider()
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { onSaveCommute(true, trip); savedBanner = "출근 경로로 저장되었습니다!" },
                                modifier = Modifier.weight(1f)
                            ) { Text("출근으로 저장", fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                            OutlinedButton(
                                onClick = { onSaveCommute(false, trip); savedBanner = "퇴근 경로로 저장되었습니다!" },
                                modifier = Modifier.weight(1f)
                            ) { Text("퇴근으로 저장", fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                        }
                        if (savedBanner != null) {
                            Text(savedBanner ?: "", color = Color(0xFF10B981), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun BusTabContent(onLaunchOverlay: (MultimodalTrip) -> Unit) {
    var query by remember { mutableStateOf("") }
    val stops = remember(query) {
        val q = query.trim()
        BusApiFixed.sampleStops.filter {
            q.isEmpty() || it.name.contains(q) || it.nearSubway.contains(q) || it.routes.any { r -> r.contains(q) }
        }
    }
    var selectedStop by remember { mutableStateOf(BusApiFixed.sampleStops.first()) }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("버스 번호(511, 146) 또는 정류장 검색") },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
        }
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(stops) { stop ->
                    FilterChip(
                        selected = stop.id == selectedStop.id,
                        onClick = { selectedStop = stop },
                        label = { Text(stop.name, fontSize = 12.sp) }
                    )
                }
            }
        }
        item {
            ElevatedCard(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("${selectedStop.region} · ${if (selectedStop.arsId.isNotBlank()) "정류장 ${selectedStop.arsId}" else "stationId 자동 보완"}", fontSize = 11.sp, color = Color(0xFF10B981), fontWeight = FontWeight.Bold)
                    Text(selectedStop.name, fontSize = 17.sp, fontWeight = FontWeight.ExtraBold)
                    Text("🚇 ${selectedStop.nearSubway}역 도보 ${selectedStop.walkMin}분 환승 연계", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    HorizontalDivider()
                    selectedStop.routes.forEachIndexed { idx, routeNo ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .clickable {
                                    onLaunchOverlay(
                                        MultimodalTrip(
                                            id = "bus_$routeNo",
                                            title = "$routeNo 번 버스",
                                            originLabel = selectedStop.name,
                                            destLabel = "${selectedStop.nearSubway}역 환승",
                                            legs = listOf(BusLeg(routeNo, "R$routeNo", selectedStop.region, selectedStop.name, selectedStop.id, selectedStop.arsId, "${selectedStop.nearSubway}역", listOf(selectedStop.name, "${selectedStop.nearSubway}역")))
                                        )
                                    )
                                }
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("${routeNo}번 버스", fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
                            Text("${(idx + 2)}분 후 도착 · 팝업 켜기", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SettingsTabContent(settings: PopupSettings, onUpdate: (PopupSettings) -> Unit) {
    var apiKey by remember { mutableStateOf("") }
    var keyDiagnosis by remember { mutableStateOf("공공데이터포털 / 서울시 일반 인증키를 입력해 자동 진단하세요.") }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            ElevatedCard(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("미니 팝업 및 알림 설정", fontWeight = FontWeight.ExtraBold, fontSize = 15.sp)
                    Text("팝업 진하기: ${(settings.opacity * 100).toInt()}%", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Slider(value = settings.opacity, onValueChange = { onUpdate(settings.copy(opacity = it)) }, valueRange = 0.55f..1.0f)
                    Text("팝업 글자 크기: ${(settings.fontScale * 100).toInt()}%", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Slider(value = settings.fontScale, onValueChange = { onUpdate(settings.copy(fontScale = it)) }, valueRange = 0.85f..1.25f)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("음성 안내 (TTS)", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        Switch(checked = settings.ttsEnabled, onCheckedChange = { onUpdate(settings.copy(ttsEnabled = it)) })
                    }
                }
            }
        }

        item {
            ElevatedCard(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("API 키 자동 진단 및 오류 해결 내역", fontWeight = FontWeight.ExtraBold, fontSize = 15.sp)
                    OutlinedTextField(
                        value = apiKey,
                        onValueChange = { apiKey = it },
                        label = { Text("일반 인증키 (인코딩·디코딩 무관)") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    Button(onClick = { keyDiagnosis = BusApiFixed.diagnoseKey(apiKey) }, modifier = Modifier.fillMaxWidth()) {
                        Text("인증키 진단", fontWeight = FontWeight.Bold)
                    }
                    Text(keyDiagnosis, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

private fun parseColorSafe(hex: String): Color = runCatching {
    Color(android.graphics.Color.parseColor(hex))
}.getOrDefault(Color(0xFF2563EB))
