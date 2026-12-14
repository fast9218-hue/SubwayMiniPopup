@file:OptIn(ExperimentalLayoutApi::class)

package com.example.subwayminipopup.ui

import android.content.Context
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.subwayminipopup.bus.BusApi
import com.example.subwayminipopup.bus.BusRoute
import com.example.subwayminipopup.bus.MyTrip
import com.example.subwayminipopup.bus.TripLeg
import com.example.subwayminipopup.data.AppPrefs
import com.example.subwayminipopup.data.RouteMode
import com.example.subwayminipopup.data.RoutePlan
import com.example.subwayminipopup.data.StationGroup
import com.example.subwayminipopup.data.StationLoader
import com.example.subwayminipopup.data.StationRepository
import com.example.subwayminipopup.location.SubwayPathFinder
import com.example.subwayminipopup.service.LiveStore
import com.example.subwayminipopup.service.SubwayOverlayService
import com.example.subwayminipopup.widget.CommuteWidget
import kotlinx.coroutines.launch

// ───────────────────────── 저장·켜기 ─────────────────────────

/** 저장한 내 길 읽기·쓰기 */
internal object TripStore {
    fun all(prefs: AppPrefs): List<MyTrip> = MyTrip.listFromJson(prefs.myTrips)

    fun save(prefs: AppPrefs, list: List<MyTrip>) {
        prefs.myTrips = MyTrip.listToJson(list)
    }

    fun upsert(prefs: AppPrefs, t: MyTrip) {
        val list = all(prefs)
        save(prefs, if (list.any { it.id == t.id }) list.map { if (it.id == t.id) t else it } else list + t)
    }

    fun remove(prefs: AppPrefs, id: String) {
        save(prefs, all(prefs).filterNot { it.id == id })
        if (prefs.tripCommuteWork == id) prefs.tripCommuteWork = null
        if (prefs.tripCommuteHome == id) prefs.tripCommuteHome = null
    }

    /** 출근(true)·퇴근(false)으로 정한 길 */
    fun commute(prefs: AppPrefs, toWork: Boolean): MyTrip? {
        val id = (if (toWork) prefs.tripCommuteWork else prefs.tripCommuteHome) ?: return null
        return all(prefs).firstOrNull { it.id == id }
    }

    /** 이름이 비어 있으면 처음 → 끝으로 */
    fun autoName(t: MyTrip): String {
        val first = when (val l = t.legs.firstOrNull()) {
            is TripLeg.Bus -> l.boardName
            is TripLeg.Subway -> l.from
            null -> return "내 길"
        }
        val last = when (val l = t.legs.last()) {
            is TripLeg.Bus -> l.alightName
            is TripLeg.Subway -> l.to
        }
        return "$first → $last"
    }
}

/** 내 길 안내 켜기 (출퇴근 단추에서도 씀) */
internal fun startMyTrip(ctx: Context, prefs: AppPrefs, t: MyTrip): Boolean {
    if (!SubwayOverlayService.hasLocationPermission(ctx)) {
        Toast.makeText(ctx, "위치 권한을 먼저 허용해 주세요 (전광판 탭)", Toast.LENGTH_LONG).show()
        return false
    }
    if (t.legs.any { it is TripLeg.Bus } && prefs.busApiKey.isBlank()) {
        Toast.makeText(ctx, "버스 구간이 있어요. 버스 탭에서 인증키를 먼저 넣어 주세요", Toast.LENGTH_LONG).show()
    }
    prefs.busRide = null
    prefs.activeTrip = t.toJson().toString()
    prefs.activeTripLeg = 0
    SubwayOverlayService.send(ctx, SubwayOverlayService.ACTION_START_TRIP)
    val overlay = Settings.canDrawOverlays(ctx)
    Toast.makeText(
        ctx,
        "🧭 ${t.name} 안내를 시작해요 · 구간 ${t.legs.size}개" + if (!overlay) " (화면 위 전광판은 권한이 있어야 보여요)" else "",
        Toast.LENGTH_LONG,
    ).show()
    return true
}

// ───────────────────────── 버스 탭 첫 화면에 들어가는 칸 ─────────────────────────

/** 지금 안내 중인 내 길: 구간 차례 + 다음 구간 / 끝내기 */
@Composable
internal fun ActiveTripCard() {
    val ctx = LocalContext.current
    val name = LiveStore.tripName ?: return
    val legs = LiveStore.tripLegs
    val cur = LiveStore.tripLeg
    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = SubwayPalette.Violet.copy(alpha = 0.16f)),
        border = BorderStroke(1.5.dp, SubwayPalette.Violet),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("🧭 $name", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold, color = SubwayPalette.Text)
            Text("구간 ${cur + 1} / ${legs.size}", style = MaterialTheme.typography.titleMedium, color = SubwayPalette.SkyText)
            legs.forEachIndexed { i, label ->
                val mark = when {
                    i < cur -> "✔"
                    i == cur -> "▶"
                    else -> "○"
                }
                Text(
                    "$mark $label",
                    style = if (i == cur) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge,
                    fontWeight = if (i == cur) FontWeight.Bold else FontWeight.Normal,
                    color = if (i == cur) SubwayPalette.Text else SubwayPalette.SubText,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (cur < legs.lastIndex) {
                    BigButton("다음 구간 ▶", SubwayPalette.Blue, Modifier.weight(1f)) {
                        SubwayOverlayService.send(ctx, SubwayOverlayService.ACTION_NEXT_LEG)
                    }
                }
                BigButton("■ 길 안내 끝", SubwayPalette.Red, Modifier.weight(1f)) {
                    SubwayOverlayService.send(ctx, SubwayOverlayService.ACTION_STOP_TRIP)
                }
            }
        }
    }
}

/** 저장한 내 길 목록 + 새로 만들기 */
@Composable
internal fun TripListCard(tick: Int, onNew: () -> Unit, onEdit: (MyTrip) -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { AppPrefs(ctx) }
    var localTick by remember { mutableIntStateOf(0) }
    val trips = remember(tick, localTick) { TripStore.all(prefs) }
    val work = remember(tick, localTick) { prefs.tripCommuteWork }
    val home = remember(tick, localTick) { prefs.tripCommuteHome }

    SectionCard("🧭 내가 정한 길 (버스+지하철 이어서)", accent = SubwayPalette.Violet) {
        if (trips.isEmpty()) {
            Text(
                "타는 버스와 지하철, 갈아타는 역을 차례대로 정해 두면 그 순서대로 안내해요.\n" +
                    "예) 제일시장에서 15·33·23번 → 제물포역 → 1호선 → 구로에서 수원 방면 → 명학",
                style = MaterialTheme.typography.bodyLarge, color = SubwayPalette.SubText,
            )
        }
        trips.forEach { t ->
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(SubwayPalette.CardHigh)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(t.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold, color = SubwayPalette.Text, modifier = Modifier.weight(1f))
                    if (t.id == work) Tag("🏢 출근")
                    if (t.id == home) Tag("🏠 퇴근")
                }
                t.legs.forEach { Text(it.label, style = MaterialTheme.typography.bodyLarge, color = SubwayPalette.SubText) }
                BigButton("▶ 이 길로 출발", SubwayPalette.Blue, Modifier.fillMaxWidth()) { startMyTrip(ctx, prefs, t) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BigButton(if (t.id == work) "🏢 출근 빼기" else "🏢 출근으로", SubwayPalette.Card, Modifier.weight(1f), textColor = SubwayPalette.Text) {
                        prefs.tripCommuteWork = if (t.id == work) null else t.id
                        localTick++
                        CommuteWidget.refresh(ctx)
                    }
                    BigButton(if (t.id == home) "🏠 퇴근 빼기" else "🏠 퇴근으로", SubwayPalette.Card, Modifier.weight(1f), textColor = SubwayPalette.Text) {
                        prefs.tripCommuteHome = if (t.id == home) null else t.id
                        localTick++
                        CommuteWidget.refresh(ctx)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BigButton("✏️ 고치기", SubwayPalette.Card, Modifier.weight(1f), textColor = SubwayPalette.Text) { onEdit(t) }
                    BigButton("🗑 지우기", SubwayPalette.Card, Modifier.weight(1f), textColor = SubwayPalette.RedSoftText) {
                        TripStore.remove(prefs, t.id)
                        localTick++
                        CommuteWidget.refresh(ctx)
                    }
                }
            }
        }
        BigButton("➕ 새 길 만들기", SubwayPalette.Violet, Modifier.fillMaxWidth()) { onNew() }
    }
}

@Composable
private fun Tag(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = SubwayPalette.Text,
        modifier = Modifier.padding(start = 6.dp).clip(RoundedCornerShape(10.dp)).background(SubwayPalette.Violet.copy(alpha = 0.3f))
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

// ───────────────────────── 길 만들기·고치기 ─────────────────────────

@Composable
internal fun TripEditPage(
    pad: PaddingValues,
    trip: MyTrip,
    keySet: Boolean,
    onChange: (MyTrip) -> Unit,
    onAddBus: (Int?) -> Unit,
    onSubway: (Int?) -> Unit,
    onSaved: () -> Unit,
    onBack: () -> Unit,
) {
    val ctx = LocalContext.current
    val prefs = remember { AppPrefs(ctx) }
    val legs = trip.legs

    fun move(i: Int, d: Int) {
        val j = i + d
        if (j !in legs.indices) return
        onChange(trip.copy(legs = legs.toMutableList().also { val t = it[i]; it[i] = it[j]; it[j] = t }))
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = pad.calculateTopPadding() + 8.dp, bottom = pad.calculateBottomPadding() + 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { BackBar(onBack) }
        item {
            Text("🧭 내 길 만들기", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.ExtraBold, color = SubwayPalette.Text)
            Text(
                "타는 차례대로 구간을 넣으세요. 앞 구간에서 내리면 다음 구간 안내로 저절로 넘어가요.",
                style = MaterialTheme.typography.bodyLarge, color = SubwayPalette.SubText,
            )
        }
        item {
            OutlinedTextField(
                value = trip.name,
                onValueChange = { onChange(trip.copy(name = it)) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("길 이름 (예: 출근길)") },
                placeholder = { Text(TripStore.autoName(trip), color = SubwayPalette.Muted) },
                textStyle = MaterialTheme.typography.titleLarge,
                shape = RoundedCornerShape(18.dp),
                colors = busFieldColors(),
            )
        }
        itemsIndexed(legs, key = { i, l -> "$i${l.label}" }) { i, leg ->
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(SubwayPalette.Card)
                    .border(1.dp, SubwayPalette.Hairline, RoundedCornerShape(20.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("구간 ${i + 1}", style = MaterialTheme.typography.titleMedium, color = SubwayPalette.SkyText, fontWeight = FontWeight.Bold)
                when (leg) {
                    is TripLeg.Bus -> {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            leg.rides.forEach { r ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.clip(RoundedCornerShape(14.dp)).background(SubwayPalette.CardHigh).padding(6.dp),
                                ) {
                                    BusBadge(r.route.name, r.route.colorHex, 30.dp)
                                    if (leg.rides.size > 1) {
                                        Text(
                                            " ✕", fontSize = 20.sp, color = SubwayPalette.SubText,
                                            modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable {
                                                val rest = leg.rides.filterNot { it.route.key == r.route.key }
                                                onChange(trip.copy(legs = legs.toMutableList().also { it[i] = TripLeg.Bus(rest) }))
                                            }.padding(4.dp),
                                        )
                                    }
                                }
                            }
                        }
                        Text(
                            "🚏 ${leg.boardName} → ${leg.alightName}",
                            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = SubwayPalette.Text,
                        )
                        if (leg.rides.size > 1) {
                            Text("먼저 오는 버스 아무거나 타도 돼요", style = MaterialTheme.typography.bodyLarge, color = SubwayPalette.SubText)
                        }
                        BigButton("➕ 같은 구간 다른 버스", SubwayPalette.CardHigh, Modifier.fillMaxWidth(), enabled = keySet, textColor = SubwayPalette.Text) { onAddBus(i) }
                    }
                    is TripLeg.Subway -> {
                        Text(
                            leg.label,
                            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = SubwayPalette.Text,
                        )
                        if (leg.via.isNotEmpty()) {
                            Text("🔁 ${leg.via.joinToString(", ")}에서 갈아타요", style = MaterialTheme.typography.bodyLarge, color = SubwayPalette.SubText)
                        }
                        BigButton("✏️ 역 고치기", SubwayPalette.CardHigh, Modifier.fillMaxWidth(), textColor = SubwayPalette.Text) { onSubway(i) }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BigButton("▲ 위로", SubwayPalette.CardHigh, Modifier.weight(1f), enabled = i > 0, textColor = SubwayPalette.Text) { move(i, -1) }
                    BigButton("▼ 아래로", SubwayPalette.CardHigh, Modifier.weight(1f), enabled = i < legs.lastIndex, textColor = SubwayPalette.Text) { move(i, 1) }
                    BigButton("🗑 빼기", SubwayPalette.CardHigh, Modifier.weight(1f), textColor = SubwayPalette.RedSoftText) {
                        onChange(trip.copy(legs = legs.filterIndexed { j, _ -> j != i }))
                    }
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (legs.isNotEmpty()) Text("다음 구간 넣기", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = SubwayPalette.Text)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BigButton("➕ 🚌 버스 구간", SubwayPalette.Green, Modifier.weight(1f), enabled = keySet) { onAddBus(null) }
                    BigButton("➕ 🚇 지하철 구간", SubwayPalette.Blue, Modifier.weight(1f)) { onSubway(null) }
                }
                if (!keySet) {
                    Text("버스 구간은 버스 탭에서 인증키를 넣어야 고를 수 있어요.", style = MaterialTheme.typography.bodyLarge, color = SubwayPalette.SubText)
                }
            }
        }
        item {
            BigButton("💾 저장", SubwayPalette.Violet, Modifier.fillMaxWidth(), enabled = legs.isNotEmpty()) {
                val t = trip.copy(name = trip.name.trim().ifBlank { TripStore.autoName(trip) })
                TripStore.upsert(prefs, t)
                CommuteWidget.refresh(ctx)
                Toast.makeText(ctx, "‘${t.name}’ 저장했어요", Toast.LENGTH_SHORT).show()
                onSaved()
            }
        }
    }
}

// ───────────────────────── 버스 구간: 노선 찾기 ─────────────────────────

@Composable
internal fun TripBusSearchPage(
    pad: PaddingValues,
    api: BusApi,
    title: String,
    hint: String,
    onBack: () -> Unit,
    onPick: (BusRoute) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var query by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var routes by remember { mutableStateOf<List<BusRoute>?>(null) }
    var errors by remember { mutableStateOf<List<String>>(emptyList()) }

    fun search() {
        val q = query.trim()
        if (q.isEmpty()) return
        focus.clearFocus()
        loading = true
        scope.launch {
            val r = api.searchRoutes(q)
            routes = r.items.take(40)
            errors = r.errors
            loading = false
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = pad.calculateTopPadding() + 8.dp, bottom = pad.calculateBottomPadding() + 32.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item { BackBar(onBack) }
        item {
            Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.ExtraBold, color = SubwayPalette.Text)
            Text(hint, style = MaterialTheme.typography.bodyLarge, color = SubwayPalette.SubText)
        }
        item {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("버스 번호", color = SubwayPalette.Muted) },
                leadingIcon = { Text("🔍", fontSize = 20.sp) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { search() }),
                textStyle = MaterialTheme.typography.titleLarge,
                shape = RoundedCornerShape(18.dp),
                colors = busFieldColors(),
            )
        }
        item { BigButton("🔍 찾기", SubwayPalette.Blue, Modifier.fillMaxWidth(), enabled = query.isNotBlank()) { search() } }
        if (loading) item { Text("불러오는 중…", style = MaterialTheme.typography.titleMedium, color = SubwayPalette.SubText) }
        if (errors.isNotEmpty()) item { ErrorBox(errors) }
        routes?.let { list ->
            if (!loading) {
                if (list.isEmpty() && errors.isEmpty()) item {
                    Text("찾는 버스가 없어요.", style = MaterialTheme.typography.titleMedium, color = SubwayPalette.SubText)
                }
                if (list.isNotEmpty()) item { GroupTitle("노선 ${list.size} · 지역을 보고 고르세요") }
                items(list, key = { it.key }) { r -> RouteRow(r) { onPick(r) } }
            }
        }
    }
}

// ───────────────────────── 지하철 구간: 출발역 · 갈아탈 역 · 도착역 ─────────────────────────

/** 버스 정류장 이름에서 지하철역 이름 짐작: "제물포역.인천대제물포캠퍼스" → 제물포 */
internal fun guessStation(repo: StationRepository, busStopName: String?): String? {
    val raw = busStopName?.trim().orEmpty()
    if (raw.isEmpty()) return null
    val head = raw.split('.', '(', '·', ' ', ',', '/').firstOrNull().orEmpty()
    for (cand in listOf(head, raw)) {
        val clean = StationRepository.cleanName(cand.removeSuffix("역").ifBlank { cand })
        repo.group(clean)?.let { return it.name }
        if (cand.endsWith("역")) repo.search(cand, 1).firstOrNull()?.takeIf { it.name == clean }?.let { return it.name }
    }
    return null
}

/** 정한 역들로 길 미리 계산 (출발역의 여러 호선 중 가장 빠른 것) */
internal fun previewPlan(repo: StationRepository, finder: SubwayPathFinder, from: String, to: String, via: List<String>): RoutePlan? {
    val g = repo.group(from) ?: return null
    return g.stations.mapNotNull { finder.plan(it, to, RouteMode.FAST, via.takeIf { v -> v.isNotEmpty() }) }
        .minByOrNull { it.totalSeconds + if (it.startsWithTransfer) 3600 else 0 }
}

@Composable
internal fun TripSubwayPage(
    pad: PaddingValues,
    initial: TripLeg.Subway?,
    suggestedFrom: String?,
    onBack: () -> Unit,
    onDone: (TripLeg.Subway) -> Unit,
) {
    val ctx = LocalContext.current
    val repo = remember { StationLoader.get(ctx) }
    val finder = remember(repo) { SubwayPathFinder(repo) }
    var from by remember { mutableStateOf(initial?.from ?: guessStation(repo, suggestedFrom)) }
    var to by remember { mutableStateOf(initial?.to) }
    var via by remember { mutableStateOf(initial?.via ?: emptyList()) }
    // 지금 고르는 칸: 0 출발, 1 갈아탈 역, 2 도착
    var picking by remember { mutableStateOf<Int?>(if (initial == null) (if (from == null) 0 else 2) else null) }

    val plan = remember(from, to, via) {
        val f = from
        val t = to
        if (f == null || t == null) null else previewPlan(repo, finder, f, t, via)
    }
    // 길에서 갈아타는 역 (같은 1호선이라도 구로처럼 방면이 갈리는 곳 포함)
    val planVia = plan?.let { p ->
        (SubwayPathFinder.viaOf(p) + (1 until p.segments.size).filter { p.segments[it].line != p.segments[it - 1].line }
            .map { p.segments[it].from.cleanName }).distinct()
    }.orEmpty()
    // 정한 갈아탈 역을 안 지나면 (같은 호선 계열 갈아타기는 길에 '갈아탐'으로 안 잡힐 수 있어 역 이름으로 봄)
    val missing = via.filter { v -> plan != null && plan.segments.none { seg -> seg.stations.any { it.cleanName == v } } }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = pad.calculateTopPadding() + 8.dp, bottom = pad.calculateBottomPadding() + 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { BackBar(onBack) }
        item {
            Text("🚇 지하철 구간", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.ExtraBold, color = SubwayPalette.Text)
            Text(
                "타는 역, 갈아탈 역(차례대로), 내릴 역을 정하세요. 갈아탈 역을 정하면 그 역에서 갈아타는 길로만 안내해요.",
                style = MaterialTheme.typography.bodyLarge, color = SubwayPalette.SubText,
            )
        }
        item {
            StationSlot("① 타는 역", from, picking == 0, onOpen = { picking = 0 }, onClear = { from = null; picking = 0 }) { g -> from = g.name; picking = if (to == null) 2 else null }
        }
        item {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(SubwayPalette.Card)
                    .border(1.dp, SubwayPalette.Hairline, RoundedCornerShape(18.dp)).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("② 갈아탈 역 (없으면 비워 두기)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = SubwayPalette.SkyText)
                via.forEachIndexed { i, v ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("🔁 ${i + 1}. $v", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = SubwayPalette.Text, modifier = Modifier.weight(1f))
                        Text(
                            "빼기", style = MaterialTheme.typography.titleSmall, color = SubwayPalette.RedSoftText,
                            modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable { via = via.filterIndexed { j, _ -> j != i } }.padding(8.dp),
                        )
                    }
                }
                if (picking == 1) {
                    StationSearch(onPick = { g -> if (g.name !in via) via = via + g.name; picking = null }, onCancel = { picking = null })
                } else {
                    BigButton("➕ 갈아탈 역 넣기", SubwayPalette.CardHigh, Modifier.fillMaxWidth(), textColor = SubwayPalette.Text) { picking = 1 }
                }
                // 계산된 길에서 갈아타는 역 추천 (한 번 누르면 넣기)
                val suggest = planVia.filter { it !in via }
                if (suggest.isNotEmpty() && picking != 1) {
                    Text("이 길에서 갈아타는 역: 누르면 넣어요", style = MaterialTheme.typography.bodyLarge, color = SubwayPalette.SubText)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        suggest.forEach { s ->
                            Text(
                                "＋ $s", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = SubwayPalette.Text,
                                modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(SubwayPalette.CardHigh).clickable { via = via + s }
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
            }
        }
        item {
            StationSlot("③ 내릴 역", to, picking == 2, onOpen = { picking = 2 }, onClear = { to = null; picking = 2 }) { g -> to = g.name; picking = null }
        }
        if (plan != null) item { PlanPreview(repo, plan, missing) }
        else if (from != null && to != null) item {
            Text("이 역들로는 길을 못 찾았어요. 역을 다시 골라 주세요.", style = MaterialTheme.typography.titleMedium, color = SubwayPalette.Amber)
        }
        item {
            val f = from
            val t = to
            BigButton("✔ 이 구간으로 넣기", SubwayPalette.Green, Modifier.fillMaxWidth(), enabled = f != null && t != null && f != t && plan != null) {
                if (f != null && t != null) onDone(TripLeg.Subway(f, t, via))
            }
        }
    }
}

/** 역 한 칸: 골랐으면 이름, 아니면 찾기 */
@Composable
private fun StationSlot(
    title: String,
    value: String?,
    open: Boolean,
    onOpen: () -> Unit,
    onClear: () -> Unit,
    onPick: (StationGroup) -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(SubwayPalette.Card)
            .border(1.dp, if (open) SubwayPalette.Blue else SubwayPalette.Hairline, RoundedCornerShape(18.dp)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = SubwayPalette.SkyText)
        if (value != null && !open) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("🚉 $value", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.ExtraBold, color = SubwayPalette.Text, modifier = Modifier.weight(1f))
                Text(
                    "바꾸기", style = MaterialTheme.typography.titleMedium, color = SubwayPalette.SkyText,
                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onClear).padding(8.dp),
                )
            }
        } else if (open) {
            StationSearch(onPick = onPick, onCancel = if (value != null) onOpen else null)
        } else {
            BigButton("역 고르기", SubwayPalette.CardHigh, Modifier.fillMaxWidth(), textColor = SubwayPalette.Text) { onOpen() }
        }
    }
}

/** 역 이름 찾기 (초성도 됨) */
@Composable
private fun StationSearch(onPick: (StationGroup) -> Unit, onCancel: (() -> Unit)?) {
    val ctx = LocalContext.current
    val repo = remember { StationLoader.get(ctx) }
    var q by remember { mutableStateOf("") }
    val results = remember(q) { if (q.isBlank()) emptyList() else repo.search(q, 6) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(
            value = q,
            onValueChange = { q = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text("역 이름 (예: 구로, ㄱㄹ)", color = SubwayPalette.Muted) },
            leadingIcon = { Text("🔍", fontSize = 20.sp) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { results.firstOrNull()?.let(onPick) }),
            textStyle = MaterialTheme.typography.titleLarge,
            shape = RoundedCornerShape(16.dp),
            colors = busFieldColors(),
        )
        results.forEach { g ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(SubwayPalette.CardHigh).clickable { onPick(g) }.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(g.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = SubwayPalette.Text, modifier = Modifier.weight(1f))
                g.families.take(4).forEach { f ->
                    Spacer(Modifier.width(4.dp))
                    LineBadge(f, repo.familyColor(f), 26.dp)
                }
            }
        }
        if (onCancel != null) {
            Text(
                "취소", style = MaterialTheme.typography.titleMedium, color = SubwayPalette.SubText,
                modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onCancel).padding(8.dp),
            )
        }
    }
}

/** 미리보기: 호선별로 어디서 어디까지, 몇 정거장, 무슨 방면 */
@Composable
private fun PlanPreview(repo: StationRepository, plan: RoutePlan, missing: List<String>) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(SubwayPalette.Blue.copy(alpha = 0.12f)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            "미리 보기 · 약 ${plan.totalMinutes}분 · ${plan.totalStops}정거장",
            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold, color = SubwayPalette.Text,
        )
        plan.segments.forEachIndexed { i, seg ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                LineBadge(seg.shortLine, seg.colorHex.ifBlank { repo.familyColor(seg.shortLine) }, 28.dp)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        (if (i > 0) "🔁 " else "") + "${seg.from.name} → ${seg.to.name}",
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = SubwayPalette.Text,
                    )
                    Text("${seg.boundLabel} · ${seg.stops}정거장", style = MaterialTheme.typography.bodyLarge, color = SubwayPalette.SubText)
                }
            }
        }
        if (missing.isNotEmpty()) {
            Text(
                "⚠️ ${missing.joinToString(", ")}에서 갈아타는 길은 못 찾아서 보통 길로 보여요",
                style = MaterialTheme.typography.bodyLarge, color = SubwayPalette.Amber,
            )
        }
    }
}
