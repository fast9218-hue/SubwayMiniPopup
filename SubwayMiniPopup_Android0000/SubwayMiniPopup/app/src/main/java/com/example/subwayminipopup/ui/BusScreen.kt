@file:OptIn(ExperimentalLayoutApi::class)

package com.example.subwayminipopup.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.subwayminipopup.bus.BusApi
import com.example.subwayminipopup.bus.BusArrival
import com.example.subwayminipopup.bus.BusFavorite
import com.example.subwayminipopup.bus.BusGeo
import com.example.subwayminipopup.bus.BusRide
import com.example.subwayminipopup.bus.BusRoute
import com.example.subwayminipopup.bus.BusStop
import com.example.subwayminipopup.bus.MyTrip
import com.example.subwayminipopup.bus.TripLeg
import com.example.subwayminipopup.data.AppPrefs
import com.example.subwayminipopup.service.LiveStore
import com.example.subwayminipopup.service.SubwayOverlayService
import com.example.subwayminipopup.widget.CommuteWidget
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 버스 탭 안의 화면 */
private sealed interface BusPage {
    data object Home : BusPage
    data class Stop(val stop: BusStop) : BusPage
    data class Route(
        val route: BusRoute,
        val boardKey: String? = null,
        val boardName: String? = null,
        /** 내 길 만들기에서 버스 구간 고르는 중이면: 넣을 구간 번호 (null = 새 구간) */
        val pickLeg: Int? = null,
        val picking: Boolean = false,
        val boardRef: BusStop? = null,
        val alightRef: BusStop? = null,
    ) : BusPage
    /** 내 길 만들기·고치기 */
    data object TripEdit : BusPage
    /** 내 길: 버스 노선 찾기 (legIndex = 같은 구간에 다른 버스 넣기, null = 새 구간) */
    data class TripBus(val legIndex: Int?) : BusPage
    /** 내 길: 지하철 구간 (legIndex = 고치기, null = 새 구간) */
    data class TripSubway(val legIndex: Int?) : BusPage
}

/** 노선 정류장은 한 번 받으면 앱이 켜져 있는 동안 기억 (조회 횟수 아끼기) */
private val routeStopCache = HashMap<String, List<BusStop>>()

/**
 * 버스 탭: 노선·정류장 찾기, 내 주변 정류장, 실시간 도착, 즐겨찾기,
 * 탈 곳·내릴 곳 골라서 '다음 정류장' 전광판과 하차 알림 켜기, 버스 출퇴근 저장.
 */
@Composable
fun BusScreen(pad: PaddingValues) {
    val ctx = LocalContext.current
    val prefs = remember { AppPrefs(ctx) }
    var key by remember { mutableStateOf(prefs.busApiKey) }
    var page by remember { mutableStateOf<BusPage>(BusPage.Home) }
    var favorites by remember { mutableStateOf(BusFavorite.listFromJson(prefs.busFavorites)) }
    val api = remember(key) { BusApi(key) }

    fun toggleFavorite(f: BusFavorite) {
        favorites = if (favorites.any { it.key == f.key }) favorites.filterNot { it.key == f.key } else favorites + f
        prefs.busFavorites = BusFavorite.listToJson(favorites)
    }

    // 만들고 있는 내 길 (다른 화면에 갔다 와도 남아 있게)
    var draft by remember { mutableStateOf<MyTrip?>(null) }
    var tripsTick by remember { mutableIntStateOf(0) }

    fun back() {
        page = when (val p = page) {
            is BusPage.Route -> if (p.picking) BusPage.TripBus(p.pickLeg) else BusPage.Home
            is BusPage.TripBus, is BusPage.TripSubway -> BusPage.TripEdit
            else -> BusPage.Home
        }
    }

    BackHandler(enabled = page != BusPage.Home) { back() }

    when (val p = page) {
        BusPage.Home -> BusHome(
            pad = pad, api = api, keySet = key.isNotBlank(), favorites = favorites,
            onKey = { k -> prefs.busApiKey = k; key = k },
            onOpenStop = { page = BusPage.Stop(it) },
            onOpenRoute = { page = BusPage.Route(it) },
            tripsTick = tripsTick,
            onNewTrip = {
                draft = MyTrip("t" + System.currentTimeMillis(), "", emptyList())
                page = BusPage.TripEdit
            },
            onEditTrip = { t -> draft = t; page = BusPage.TripEdit },
        )
        BusPage.TripEdit -> draft?.let { d ->
            TripEditPage(
                pad = pad, trip = d, keySet = key.isNotBlank(),
                onChange = { draft = it },
                onAddBus = { leg -> page = BusPage.TripBus(leg) },
                onSubway = { leg -> page = BusPage.TripSubway(leg) },
                onSaved = { draft = null; tripsTick++; page = BusPage.Home },
                onBack = { draft = null; page = BusPage.Home },
            )
        }
        is BusPage.TripBus -> TripBusSearchPage(
            pad = pad, api = api,
            title = if (p.legIndex == null) "🚌 버스 구간 넣기" else "🚌 같은 구간에 다른 버스 넣기",
            hint = (p.legIndex?.let { draft?.legs?.getOrNull(it) } as? TripLeg.Bus)?.let { "${it.boardName} → ${it.alightName} 사이를 가는 버스 번호를 찾으세요" }
                ?: "타는 버스 번호를 찾으세요 (예: 15)",
            onBack = { page = BusPage.TripEdit },
            onPick = { route ->
                val leg = p.legIndex?.let { draft?.legs?.getOrNull(it) } as? TripLeg.Bus
                val prev = draft?.legs?.getOrNull((p.legIndex ?: draft?.legs?.size ?: 0) - 1) as? TripLeg.Subway
                page = BusPage.Route(
                    route, boardName = if (leg == null) prev?.to?.let { it + "역" } else null,
                    pickLeg = p.legIndex, picking = true,
                    boardRef = leg?.rides?.first()?.board, alightRef = leg?.rides?.first()?.alight,
                )
            },
        )
        is BusPage.TripSubway -> draft?.let { d ->
            val legs = d.legs
            val cur = p.legIndex?.let { legs.getOrNull(it) } as? TripLeg.Subway
            // 바로 앞 버스 구간에서 내린 곳 이름으로 출발역 짐작 (예: "제물포역" → 제물포)
            val before = legs.getOrNull((p.legIndex ?: legs.size) - 1) as? TripLeg.Bus
            TripSubwayPage(
                pad = pad, initial = cur, suggestedFrom = before?.alightName,
                onBack = { page = BusPage.TripEdit },
                onDone = { leg ->
                    draft = d.copy(legs = if (p.legIndex == null) legs + leg else legs.toMutableList().also { it[p.legIndex] = leg })
                    page = BusPage.TripEdit
                },
            )
        }
        is BusPage.Stop -> BusStopPage(
            pad = pad, api = api, stop = p.stop,
            favorite = favorites.any { it.key == BusFavorite(stop = p.stop).key },
            onToggleFavorite = { toggleFavorite(BusFavorite(stop = p.stop)) },
            onBack = { page = BusPage.Home },
            onOpenRoute = { a ->
                val route = BusRoute(p.stop.region, a.routeId, a.routeName, a.typeName, a.colorHex)
                page = BusPage.Route(route, p.stop.id, p.stop.name)
            },
        )
        is BusPage.Route -> BusRoutePage(
            pad = pad, api = api, route = p.route, boardKey = p.boardKey, boardName = p.boardName,
            favorite = favorites.any { it.key == BusFavorite(route = p.route).key },
            onToggleFavorite = { toggleFavorite(BusFavorite(route = p.route)) },
            onBack = { back() },
            onStarted = { page = BusPage.Home },
            boardRef = p.boardRef, alightRef = p.alightRef,
            onPicked = if (!p.picking) null else ({ r: BusRide ->
                val d = draft
                if (d != null) {
                    val legs = d.legs.toMutableList()
                    val i = p.pickLeg
                    val old = i?.let { legs.getOrNull(it) } as? TripLeg.Bus
                    if (i != null && old != null) {
                        legs[i] = TripLeg.Bus(old.rides.filterNot { it.route.key == r.route.key } + r)
                    } else {
                        legs += TripLeg.Bus(listOf(r))
                    }
                    draft = d.copy(legs = legs)
                }
                page = BusPage.TripEdit
            }),
        )
    }
}

// ───────────────────────── 첫 화면 ─────────────────────────

@Composable
private fun BusHome(
    pad: PaddingValues,
    api: BusApi,
    keySet: Boolean,
    favorites: List<BusFavorite>,
    onKey: (String) -> Unit,
    onOpenStop: (BusStop) -> Unit,
    onOpenRoute: (BusRoute) -> Unit,
    tripsTick: Int,
    onNewTrip: () -> Unit,
    onEditTrip: (MyTrip) -> Unit,
) {
    val ctx = LocalContext.current
    val prefs = remember { AppPrefs(ctx) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var query by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var routes by remember { mutableStateOf<List<BusRoute>>(emptyList()) }
    var stops by remember { mutableStateOf<List<BusStop>>(emptyList()) }
    var nearby by remember { mutableStateOf<List<BusStop>?>(null) }
    var errors by remember { mutableStateOf<List<String>>(emptyList()) }
    var searched by remember { mutableStateOf(false) }
    var showKey by remember { mutableStateOf(!keySet) }
    var commuteTick by remember { mutableIntStateOf(0) }
    val live = LiveStore.state

    fun search() {
        val q = query.trim()
        if (q.isEmpty() || !keySet) return
        focus.clearFocus()
        loading = true
        nearby = null
        scope.launch {
            // 숫자가 들어 있으면 노선부터, 아니면 정류장 이름 (둘 다 찾음)
            val r = api.searchRoutes(q)
            val s = if (q.any { it.isDigit() } && q.length <= 6 && r.items.isNotEmpty()) null else api.searchStops(q)
            routes = r.items.take(40)
            stops = s?.items?.take(40).orEmpty()
            errors = (r.errors + s?.errors.orEmpty()).distinct()
            searched = true
            loading = false
        }
    }

    fun findNearby() {
        if (!keySet) return
        if (!SubwayOverlayService.hasLocationPermission(ctx)) {
            Toast.makeText(ctx, "위치 권한을 먼저 허용해 주세요 (전광판 탭)", Toast.LENGTH_LONG).show()
            return
        }
        loading = true
        searched = false
        var done = false
        fetchLocation(ctx) { lat, lng ->
            if (done) return@fetchLocation
            done = true
            scope.launch {
                val r = api.nearbyStops(lat, lng)
                nearby = r.items
                errors = r.errors
                loading = false
            }
        }
        scope.launch {
            delay(12_000)
            if (!done) {
                loading = false
                Toast.makeText(ctx, "지금 위치를 못 찾았어요. 잠시 후 다시 눌러 주세요", Toast.LENGTH_LONG).show()
            }
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = pad.calculateTopPadding() + 12.dp, bottom = pad.calculateBottomPadding() + 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Column(Modifier.padding(horizontal = 4.dp)) {
                Text("🚌 버스", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.ExtraBold, color = SubwayPalette.Text)
                Text(
                    "서울·경기·인천 버스 · 타고 가면 다음 정류장과 내릴 곳을 알려줘요",
                    style = MaterialTheme.typography.bodyLarge, color = SubwayPalette.SubText,
                )
            }
        }

        // 내가 정한 길 안내 중
        if (LiveStore.tripName != null) item { ActiveTripCard() }

        // 타고 가는 중
        if (live?.isBus == true && LiveStore.tripName == null) item { RidingCard(live.shortLine, live.lineColorHex, live.currentStation?.name, live.destinationName, live.remainingStops, live.busWaiting) }

        // 내가 정한 길 (버스·지하철 이어서)
        item { TripListCard(tick = tripsTick, onNew = onNewTrip, onEdit = onEditTrip) }

        if (!keySet || showKey) item {
            KeyCard(prefs.busApiKey, keySet, onSave = { k -> onKey(k); showKey = false }, onClose = if (keySet) ({ showKey = false }) else null)
        }

        if (keySet) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        placeholder = { Text("버스 번호 또는 정류장 이름", color = SubwayPalette.Muted) },
                        leadingIcon = { Text("🔍", fontSize = 20.sp) },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { search() }),
                        textStyle = MaterialTheme.typography.titleLarge,
                        shape = RoundedCornerShape(18.dp),
                        colors = busFieldColors(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        BigButton("🔍 찾기", SubwayPalette.Blue, Modifier.weight(1f), enabled = query.isNotBlank()) { search() }
                        BigButton("📍 내 주변 정류장", SubwayPalette.Green, Modifier.weight(1.3f)) { findNearby() }
                    }
                }
            }
        }

        if (loading) item { Text("불러오는 중…", style = MaterialTheme.typography.titleMedium, color = SubwayPalette.SubText, modifier = Modifier.padding(4.dp)) }

        if (errors.isNotEmpty()) item {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(SubwayPalette.Amber.copy(alpha = 0.12f)).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                errors.forEach { Text("⚠️ $it", style = MaterialTheme.typography.bodyLarge, color = SubwayPalette.Text) }
            }
        }

        // 검색 결과
        if (searched && !loading) {
            if (routes.isEmpty() && stops.isEmpty() && errors.isEmpty()) item {
                Text("찾는 버스나 정류장이 없어요.", style = MaterialTheme.typography.titleMedium, color = SubwayPalette.SubText)
            }
            if (routes.isNotEmpty()) {
                item { GroupTitle("노선 ${routes.size}") }
                items(routes, key = { "r" + it.key }) { r -> RouteRow(r) { onOpenRoute(r) } }
            }
            if (stops.isNotEmpty()) {
                item { GroupTitle("정류장 ${stops.size}") }
                items(stops, key = { "s" + it.key }) { s -> StopRow(s) { onOpenStop(s) } }
            }
        }
        nearby?.let { list ->
            if (!loading) {
                item { GroupTitle("내 주변 정류장 ${list.size}") }
                if (list.isEmpty()) item { Text("가까운 정류장을 못 찾았어요.", style = MaterialTheme.typography.titleMedium, color = SubwayPalette.SubText) }
                items(list, key = { "n" + it.key }) { s -> StopRow(s) { onOpenStop(s) } }
            }
        }

        // 즐겨찾기
        if (favorites.isNotEmpty()) {
            item { GroupTitle("⭐ 즐겨찾기") }
            items(favorites, key = { "f" + it.key }) { f ->
                f.route?.let { RouteRow(it) { onOpenRoute(it) } }
                f.stop?.let { StopRow(it) { onOpenStop(it) } }
            }
        }

        // 버스 출퇴근
        item {
            androidx.compose.runtime.key(commuteTick) {
                val work = BusRide.fromJsonString(prefs.busCommuteWork)
                val home = BusRide.fromJsonString(prefs.busCommuteHome)
                SectionCard("🚌 버스로 출퇴근", accent = SubwayPalette.Green) {
                    if (work == null && home == null) {
                        Text(
                            "노선을 열고 탈 곳·내릴 곳을 고른 다음 '출근으로 저장' 또는 '퇴근으로 저장'을 누르세요. " +
                                "그러면 첫 화면과 위젯의 출근·퇴근 단추가 버스 안내로 켜져요.",
                            style = MaterialTheme.typography.bodyLarge, color = SubwayPalette.SubText,
                        )
                    }
                    work?.let { r ->
                        CommuteLine("🏢 출근", r) { prefs.busCommuteWork = null; commuteTick++; CommuteWidget.refresh(ctx) }
                    }
                    home?.let { r ->
                        CommuteLine("🏠 퇴근", r) { prefs.busCommuteHome = null; commuteTick++; CommuteWidget.refresh(ctx) }
                    }
                }
            }
        }

        if (keySet && !showKey) item {
            Text(
                "🔑 버스 인증키 바꾸기",
                style = MaterialTheme.typography.titleMedium, color = SubwayPalette.SkyText,
                modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable { showKey = true }.padding(10.dp),
            )
        }
    }
}

@Composable
private fun RidingCard(route: String, colorHex: String, cur: String?, dest: String?, left: Int?, waiting: Boolean) {
    val ctx = LocalContext.current
    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = parseLineColor(colorHex).copy(alpha = 0.16f)),
        border = BorderStroke(1.5.dp, parseLineColor(colorHex)),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BusBadge(route, colorHex, 30.dp)
                Spacer(Modifier.width(10.dp))
                Text(
                    if (waiting) "버스 기다리는 중" else "타고 가는 중",
                    style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = SubwayPalette.Text,
                )
            }
            Text(
                listOfNotNull(cur?.let { "지금 $it" }, dest?.let { "→ 🎯 $it" + (left?.let { n -> " (${n}정거장)" } ?: "") }).joinToString("  "),
                style = MaterialTheme.typography.titleMedium, color = SubwayPalette.Text,
            )
            BigButton("■ 버스 안내 끝내기", SubwayPalette.Red, Modifier.fillMaxWidth()) {
                SubwayOverlayService.send(ctx, SubwayOverlayService.ACTION_STOP_BUS)
            }
        }
    }
}

@Composable
private fun CommuteLine(label: String, r: BusRide, onRemove: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = SubwayPalette.Text)
        Spacer(Modifier.width(8.dp))
        BusBadge(r.route.name, r.route.colorHex, 26.dp)
        Spacer(Modifier.width(8.dp))
        Text(
            "${r.board.name} → ${r.alight.name}",
            style = MaterialTheme.typography.bodyLarge, color = SubwayPalette.Text, modifier = Modifier.weight(1f),
        )
        Text(
            "지우기", style = MaterialTheme.typography.titleSmall, color = SubwayPalette.SubText,
            modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onRemove).padding(8.dp),
        )
    }
}

/** 인증키 넣기 + 받는 방법 */
@Composable
private fun KeyCard(current: String, keySet: Boolean, onSave: (String) -> Unit, onClose: (() -> Unit)?) {
    if (onClose != null) {
        SectionCard("🔑 버스 인증키", accent = SubwayPalette.Amber, trailing = { CloseText(onClose) }) { KeyBody(current, keySet, onSave) }
    } else {
        SectionCard("🔑 버스 인증키", accent = SubwayPalette.Amber) { KeyBody(current, keySet, onSave) }
    }
}

@Composable
private fun KeyBody(current: String, keySet: Boolean, onSave: (String) -> Unit) {
    val ctx = LocalContext.current
    var text by remember { mutableStateOf(current) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            if (keySet) "인증키를 바꾸려면 새 키를 붙여 넣고 저장하세요."
            else "버스 정보는 공공데이터포털 인증키가 있어야 볼 수 있어요. 무료이고, 신청하면 바로 나와요.",
            style = MaterialTheme.typography.bodyLarge, color = SubwayPalette.Text,
        )
        Text("① 공공데이터포털에 가입하고 로그인", style = MaterialTheme.typography.titleMedium, color = SubwayPalette.Text)
        Text("② 아래 8가지를 하나씩 검색해서 '활용신청' (모두 자동 승인)", style = MaterialTheme.typography.titleMedium, color = SubwayPalette.Text)
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(SubwayPalette.CardHigh).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            SERVICES.forEach { Text("• $it", style = MaterialTheme.typography.bodyLarge, color = SubwayPalette.Text) }
        }
        Text("③ 마이페이지 → 개발계정에서 '일반 인증키'를 복사해 여기에 붙여 넣기 (인코딩·디코딩 아무거나)", style = MaterialTheme.typography.titleMedium, color = SubwayPalette.Text)
        BigButton("🌐 공공데이터포털 열기", SubwayPalette.Sky, Modifier.fillMaxWidth()) {
            runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.data.go.kr")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("인증키 붙여 넣기", color = SubwayPalette.Muted) },
            textStyle = MaterialTheme.typography.titleMedium,
            shape = RoundedCornerShape(16.dp),
            colors = busFieldColors(),
            maxLines = 3,
        )
        BigButton("저장", SubwayPalette.Blue, Modifier.fillMaxWidth(), enabled = text.isNotBlank()) {
            val k = BusApi.cleanKey(text)
            text = k
            onSave(k)
            Toast.makeText(ctx, "버스 인증키를 저장했어요", Toast.LENGTH_SHORT).show()
        }
        Text(
            "활용신청은 바로 승인되지만, 실제로 쓰이기까지 길게는 한 시간쯤 걸릴 수 있어요. " +
                "'활용 신청이 안 됐어요'라고 나오면 잠시 뒤 다시 해 보세요. 정보 종류마다 하루 1,000번씩 볼 수 있어요.",
            style = MaterialTheme.typography.bodyMedium, color = SubwayPalette.SubText,
        )
    }
}

@Composable
private fun CloseText(onClose: () -> Unit) {
    Text(
        "닫기", color = SubwayPalette.SubText, style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onClose).padding(8.dp),
    )
}

private val SERVICES = listOf(
    "서울특별시_노선정보조회 서비스",
    "서울특별시_정류소정보조회 서비스",
    "경기도_버스노선 조회",
    "경기도_정류소 조회",
    "경기도_버스도착정보 조회",
    "국토교통부_(TAGO)_버스노선정보",
    "국토교통부_(TAGO)_버스정류소정보",
    "국토교통부_(TAGO)_버스도착정보",
)

// ───────────────────────── 정류장: 실시간 도착 ─────────────────────────

@Composable
private fun BusStopPage(
    pad: PaddingValues,
    api: BusApi,
    stop: BusStop,
    favorite: Boolean,
    onToggleFavorite: () -> Unit,
    onBack: () -> Unit,
    onOpenRoute: (BusArrival) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var list by remember(stop.key) { mutableStateOf<List<BusArrival>?>(null) }
    var errors by remember(stop.key) { mutableStateOf<List<String>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var updated by remember { mutableStateOf("") }
    var refreshes by remember(stop.key) { mutableIntStateOf(0) }

    fun load() {
        loading = true
        scope.launch {
            val r = api.arrivals(stop)
            list = r.items
            errors = r.errors
            loading = false
            updated = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.KOREA).format(java.util.Date())
        }
    }
    // 보고 있는 동안 30초마다 새로 (최대 20번 = 10분)
    LaunchedEffect(stop.key) {
        load()
        while (refreshes < 20) {
            delay(30_000)
            refreshes++
            load()
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = pad.calculateTopPadding() + 8.dp, bottom = pad.calculateBottomPadding() + 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item { BackBar(onBack) }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stop.name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.ExtraBold, color = SubwayPalette.Text)
                    Text(
                        listOfNotNull(stop.region.label, stop.number?.let { "정류장 번호 $it" }).joinToString(" · "),
                        style = MaterialTheme.typography.titleMedium, color = SubwayPalette.SubText,
                    )
                }
                StarButton(favorite, onToggleFavorite)
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (loading) "불러오는 중…" else if (updated.isNotEmpty()) "$updated 기준 · 30초마다 새로" else "",
                    style = MaterialTheme.typography.bodyLarge, color = SubwayPalette.SubText, modifier = Modifier.weight(1f),
                )
                BigButton("↻ 새로", SubwayPalette.Blue, Modifier.widthIn(min = 110.dp)) { load() }
            }
        }
        if (errors.isNotEmpty()) item { ErrorBox(errors) }
        list?.let { arr ->
            if (arr.isEmpty() && errors.isEmpty()) item { Text("지금 오는 버스 정보가 없어요.", style = MaterialTheme.typography.titleMedium, color = SubwayPalette.SubText) }
            item { Text("버스를 누르면 그 버스 노선에서 내릴 곳을 고를 수 있어요", style = MaterialTheme.typography.bodyLarge, color = SubwayPalette.SubText) }
            items(arr) { a -> ArrivalRow(a) { onOpenRoute(a) } }
        }
    }
}

@Composable
private fun ArrivalRow(a: BusArrival, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(SubwayPalette.Card)
            .border(1.dp, SubwayPalette.Hairline, RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BusBadge(a.routeName, a.colorHex, 34.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(a.first, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = arrivalColor(a.first))
            a.second?.let { Text("다음 버스 $it", style = MaterialTheme.typography.bodyLarge, color = SubwayPalette.SubText) }
            a.toward?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = SubwayPalette.SubText) }
        }
        Text("›", fontSize = 28.sp, color = SubwayPalette.SubText)
    }
}

private fun arrivalColor(t: String): Color = when {
    t.startsWith("곧") -> SubwayPalette.Green
    t.contains("정보 없음") || t.contains("종료") || t.contains("대기") -> SubwayPalette.SubText
    else -> SubwayPalette.Text
}

// ───────────────────────── 노선: 탈 곳·내릴 곳 고르기 ─────────────────────────

@Composable
private fun BusRoutePage(
    pad: PaddingValues,
    api: BusApi,
    route: BusRoute,
    boardKey: String?,
    boardName: String?,
    favorite: Boolean,
    onToggleFavorite: () -> Unit,
    onBack: () -> Unit,
    onStarted: () -> Unit,
    /** 같은 구간 다른 버스: 이 정류장들과 같은(이름 같거나 300m 안) 곳을 미리 골라 둠 */
    boardRef: BusStop? = null,
    alightRef: BusStop? = null,
    /** 내 길 만들기에서 왔으면: 안내 시작 대신 '이 구간으로 넣기' */
    onPicked: ((BusRide) -> Unit)? = null,
) {
    val ctx = LocalContext.current
    val prefs = remember { AppPrefs(ctx) }
    var stops by remember(route.key) { mutableStateOf(routeStopCache[route.key]) }
    var errors by remember(route.key) { mutableStateOf<List<String>>(emptyList()) }
    var board by remember(route.key) { mutableStateOf<Int?>(null) }
    var alight by remember(route.key) { mutableStateOf<Int?>(null) }
    var myPos by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    val listState = rememberLazyListState()

    LaunchedEffect(route.key) {
        if (stops == null) {
            val r = api.routeStops(route)
            if (r.items.isNotEmpty()) routeStopCache[route.key] = r.items
            stops = r.items
            errors = r.errors
        }
        if (SubwayOverlayService.hasLocationPermission(ctx)) fetchLocation(ctx) { lat, lng -> myPos = lat to lng }
    }
    // 탈 곳 미리 고르기: 정류장에서 왔으면 그 정류장, 아니면 가까운 정류장
    val list = stops
    val nearest: Int? = remember(list, myPos) {
        val p = myPos ?: return@remember null
        list?.indices?.minByOrNull { BusGeo.meters(p.first, p.second, list[it].lat, list[it].lng) }
            ?.takeIf { BusGeo.meters(p.first, p.second, list[it].lat, list[it].lng) < 800 }
    }
    LaunchedEffect(list, nearest) {
        if (list == null || board != null) return@LaunchedEffect
        // 같은 구간 다른 버스: 앞 버스의 탈 곳·내릴 곳과 같은 곳 찾기
        fun near(ref: BusStop, from: Int): Int? = (from until list.size)
            .filter { list[it].name == ref.name || BusGeo.meters(list[it].lat, list[it].lng, ref.lat, ref.lng) < 300 }
            .minByOrNull { BusGeo.meters(list[it].lat, list[it].lng, ref.lat, ref.lng) }
        if (boardRef != null) {
            val b = near(boardRef, 0)
            if (b != null) {
                board = b
                alight = alightRef?.let { near(it, b + 1) }
                listState.scrollToItem((b + 2).coerceAtLeast(0))
                return@LaunchedEffect
            }
        }
        val fromStop = list.indexOfFirst { it.id == boardKey }.takeIf { it >= 0 }
            ?: boardName?.let { n -> list.indexOfFirst { it.name == n }.takeIf { it >= 0 } }
            ?: boardName?.let { n -> list.indexOfFirst { it.name.startsWith(n) }.takeIf { it >= 0 } }
        val pick = fromStop ?: nearest
        if (pick != null) {
            board = pick
            listState.scrollToItem((pick + 2).coerceAtLeast(0))
        }
    }

    fun ride(): BusRide? {
        val l = list ?: return null
        val b = board ?: return null
        val a = alight ?: return null
        return BusRide(route, l, b, a).takeIf { it.isValid }
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            state = listState,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = pad.calculateTopPadding() + 8.dp, bottom = pad.calculateBottomPadding() + 200.dp),
        ) {
            item { BackBar(onBack) }
            item {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 6.dp)) {
                    BusBadge(route.name, route.colorHex, 40.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("${route.name}번", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.ExtraBold, color = SubwayPalette.Text)
                        Text(route.subtitle, style = MaterialTheme.typography.bodyLarge, color = SubwayPalette.SubText)
                    }
                    StarButton(favorite, onToggleFavorite)
                }
            }
            item {
                val step = when {
                    list == null -> "정류장을 불러오는 중…"
                    board == null -> "① 탈 정류장을 누르세요"
                    alight == null -> "② 내릴 정류장을 누르세요 (탈 곳 아래쪽)"
                    onPicked != null -> "③ 아래 '이 구간으로 넣기'를 누르세요 · 다른 곳을 누르면 다시 골라요"
                    else -> "③ 아래 '안내 시작'을 누르세요 · 다른 곳을 누르면 다시 골라요"
                }
                Text(
                    step,
                    style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = SubwayPalette.SkyText,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            }
            if (errors.isNotEmpty()) item { ErrorBox(errors) }
            list?.let { l ->
                itemsIndexed(l, key = { i, s -> "${s.id}_$i" }) { i, s ->
                    val role = when (i) {
                        board -> "탈 곳"
                        alight -> "내릴 곳"
                        else -> null
                    }
                    val inRide = board != null && alight != null && i > board!! && i < alight!!
                    StopLine(
                        stop = s,
                        color = parseLineColor(route.colorHex),
                        first = i == 0,
                        last = i == l.lastIndex,
                        role = role,
                        inRide = inRide,
                        near = i == nearest,
                    ) {
                        val b = board
                        when {
                            b == null -> board = i
                            i > b && alight != i -> alight = i
                            i == b -> { board = null; alight = null }
                            else -> {
                                // 탈 곳보다 위를 눌렀으면: 길 건너편(반대 방향) 같은 정류장에서 타려는 것일 수 있음
                                // → 누른 곳보다 앞에 있는 '탈 곳과 같은 이름이거나 300m 안' 정류장을 탈 곳으로
                                val from = l[b]
                                val alt = (0 until i).lastOrNull { j ->
                                    l[j].name == from.name || BusGeo.meters(l[j].lat, l[j].lng, from.lat, from.lng) < 300
                                }
                                if (alt != null) { board = alt; alight = i } else { board = i; alight = null }
                            }
                        }
                    }
                }
            }
        }

        // 아래: 고른 결과 + 시작
        val r = ride()
        if (r != null) {
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = pad.calculateBottomPadding() + 10.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(SubwayPalette.Card)
                    .border(1.dp, SubwayPalette.Hairline, RoundedCornerShape(22.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "${r.board.name} → ${r.alight.name} · ${r.stopCount}정거장",
                    style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = SubwayPalette.Text,
                )
                if (onPicked != null) {
                    BigButton("✔ 이 구간으로 넣기", SubwayPalette.Green, Modifier.fillMaxWidth()) { onPicked(r) }
                } else {
                BigButton("▶ 안내 시작", SubwayPalette.Blue, Modifier.fillMaxWidth()) {
                    if (startBusRide(ctx, prefs, r)) onStarted()
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BigButton("🏢 출근으로 저장", SubwayPalette.CardHigh, Modifier.weight(1f), textColor = SubwayPalette.Text) {
                        prefs.busCommuteWork = r.toJson().toString()
                        CommuteWidget.refresh(ctx)
                        Toast.makeText(ctx, "출근 단추를 누르면 ${r.route.name}번 안내가 켜져요", Toast.LENGTH_LONG).show()
                    }
                    BigButton("🏠 퇴근으로 저장", SubwayPalette.CardHigh, Modifier.weight(1f), textColor = SubwayPalette.Text) {
                        prefs.busCommuteHome = r.toJson().toString()
                        CommuteWidget.refresh(ctx)
                        Toast.makeText(ctx, "퇴근 단추를 누르면 ${r.route.name}번 안내가 켜져요", Toast.LENGTH_LONG).show()
                    }
                }
                }
            }
        }
    }
}

/** 버스 안내 켜기 (출퇴근 단추에서도 씀) */
internal fun startBusRide(ctx: android.content.Context, prefs: AppPrefs, r: BusRide): Boolean {
    if (!SubwayOverlayService.hasLocationPermission(ctx)) {
        Toast.makeText(ctx, "위치 권한을 먼저 허용해 주세요 (전광판 탭)", Toast.LENGTH_LONG).show()
        return false
    }
    prefs.busRide = r.toJson().toString()
    SubwayOverlayService.send(ctx, SubwayOverlayService.ACTION_START_BUS)
    val overlay = Settings.canDrawOverlays(ctx)
    Toast.makeText(
        ctx,
        "🚌 ${r.route.name}번 · ${r.alight.name}까지 안내할게요" + if (!overlay) " (화면 위 전광판은 권한이 있어야 보여요)" else "",
        Toast.LENGTH_LONG,
    ).show()
    return true
}

/** 노선도처럼: 세로 선 + 점 + 정류장 이름 */
@Composable
private fun StopLine(
    stop: BusStop,
    color: Color,
    first: Boolean,
    last: Boolean,
    role: String?,
    inRide: Boolean,
    near: Boolean,
    onClick: () -> Unit,
) {
    val highlight = role != null
    Row(
        Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .heightIn(min = 64.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(
                when {
                    highlight -> color.copy(alpha = 0.22f)
                    inRide -> color.copy(alpha = 0.08f)
                    else -> Color.Transparent
                }
            )
            .clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .width(44.dp)
                .fillMaxHeight()
                .drawBehind {
                    val w = 6.dp.toPx()
                    val cx = size.width / 2
                    if (!first) drawLine(color, Offset(cx, 0f), Offset(cx, size.height / 2), w)
                    if (!last) drawLine(color, Offset(cx, size.height / 2), Offset(cx, size.height), w)
                },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .size(if (highlight) 22.dp else 16.dp)
                    .clip(CircleShape)
                    .background(if (highlight) color else Color.White)
                    .border(3.dp, color, CircleShape)
            )
        }
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stop.name,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = if (highlight) FontWeight.ExtraBold else FontWeight.Medium,
                    color = SubwayPalette.Text,
                    modifier = Modifier.weight(1f, fill = false),
                )
                role?.let {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        it, color = Color.White, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold,
                        modifier = Modifier.clip(RoundedCornerShape(50)).background(color).padding(horizontal = 10.dp, vertical = 3.dp),
                    )
                }
            }
            val sub = listOfNotNull(
                stop.number?.let { "번호 $it" },
                if (near) "📍 가장 가까운 정류장" else null,
                if (stop.turn) "↩ 여기서 돌아 나가요" else null,
            ).joinToString(" · ")
            if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodyMedium, color = if (near) SubwayPalette.Green else SubwayPalette.SubText)
        }
    }
}

// ───────────────────────── 작은 부품 ─────────────────────────

/** 버스 번호 배지 (번호를 줄이지 않고 다 보여줌) */
@Composable
fun BusBadge(name: String, colorHex: String, size: Dp = 28.dp) {
    Box(
        Modifier
            .heightIn(min = size)
            .widthIn(min = size * 1.4f)
            .clip(RoundedCornerShape(size / 3))
            .background(parseLineColor(colorHex))
            .padding(horizontal = (size.value * 0.25f).dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(name, color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = (size.value * 0.5f).sp, maxLines = 1)
    }
}

@Composable
internal fun RouteRow(r: BusRoute, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(SubwayPalette.Card)
            .border(1.dp, SubwayPalette.Hairline, RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BusBadge(r.name, r.colorHex, 34.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text("${r.name}번", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = SubwayPalette.Text)
            Text(r.subtitle, style = MaterialTheme.typography.bodyLarge, color = SubwayPalette.SubText)
        }
        Text("›", fontSize = 28.sp, color = SubwayPalette.SubText)
    }
}

@Composable
private fun StopRow(s: BusStop, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(SubwayPalette.Card)
            .border(1.dp, SubwayPalette.Hairline, RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("🚏", fontSize = 28.sp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(s.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = SubwayPalette.Text)
            Text(
                listOfNotNull(s.region.label, s.number?.let { "번호 $it" }, s.distanceM?.let { "${it}m" }).joinToString(" · "),
                style = MaterialTheme.typography.bodyLarge, color = SubwayPalette.SubText,
            )
        }
        Text("›", fontSize = 28.sp, color = SubwayPalette.SubText)
    }
}

@Composable
internal fun GroupTitle(text: String) {
    Text(
        text, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold, color = SubwayPalette.Text,
        modifier = Modifier.padding(top = 6.dp, start = 4.dp),
    )
}

@Composable
internal fun ErrorBox(errors: List<String>) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(SubwayPalette.Amber.copy(alpha = 0.12f)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        errors.forEach { Text("⚠️ $it", style = MaterialTheme.typography.bodyLarge, color = SubwayPalette.Text) }
    }
}

@Composable
internal fun BackBar(onBack: () -> Unit) {
    Text(
        "‹ 뒤로",
        style = MaterialTheme.typography.titleLarge, color = SubwayPalette.SkyText,
        modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onBack).padding(horizontal = 6.dp, vertical = 10.dp),
    )
}

@Composable
private fun StarButton(on: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(52.dp).clip(CircleShape).background(SubwayPalette.CardHigh).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(if (on) "⭐" else "☆", fontSize = 26.sp, color = if (on) SubwayPalette.Amber else SubwayPalette.SubText) }
}

@Composable
internal fun BigButton(
    label: String,
    color: Color,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    textColor: Color = Color.White,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .heightIn(min = 54.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(if (enabled) color else color.copy(alpha = 0.35f))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        FitText(label, MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold), color = textColor, minScale = 0.6f)
    }
}

@Composable
internal fun busFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedContainerColor = SubwayPalette.CardHigh,
    unfocusedContainerColor = SubwayPalette.CardHigh,
    focusedBorderColor = SubwayPalette.Blue,
    unfocusedBorderColor = Color.Transparent,
    cursorColor = SubwayPalette.Blue,
    focusedTextColor = SubwayPalette.Text,
    unfocusedTextColor = SubwayPalette.Text,
)
