@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.example.subwayminipopup.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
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
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.example.subwayminipopup.data.AppPrefs
import com.example.subwayminipopup.data.ArrivalApi
import com.example.subwayminipopup.data.ArrivalResult
import com.example.subwayminipopup.data.ArrivalStore
import com.example.subwayminipopup.data.StationGroup
import com.example.subwayminipopup.data.StationLoader
import com.example.subwayminipopup.data.StationRepository
import com.example.subwayminipopup.data.TrainArrival
import com.example.subwayminipopup.location.SubwayPathFinder
import com.example.subwayminipopup.service.LiveStore
import kotlinx.coroutines.delay

/** 인증키 신청 안내 페이지 (서울 열린데이터광장 '지하철 실시간 도착정보') */
private const val KEY_PAGE = "https://data.seoul.go.kr/dataList/OA-12764/S/1/datasetView.do"
private const val REFRESH_MS = 30_000L

/** API와 우리 역 이름을 같은 기준으로 맞춤 ("천호(풍납토성)" → "천호", "응암순환" → "응암") */
private fun normName(n: String): String {
    val b = n.substringBefore("(").trim().removeSuffix("방면").trim()
    return when (b) {
        "서울역" -> "서울"
        "응암순환" -> "응암"
        "대모산" -> "대모산입구"
        else -> b
    }
}

// ───────────────────────── 실시간 도착 화면 ─────────────────────────

@Composable
fun ArrivalScreen(pad: PaddingValues, requested: String?, onRequestHandled: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { AppPrefs(ctx) }
    val repo = remember { StationLoader.get(ctx) }
    val pathFinder = remember(repo) { SubwayPathFinder(repo) }
    val focus = LocalFocusManager.current
    var key by remember { mutableStateOf(prefs.arrivalApiKey) }
    val destination = remember { prefs.destination }
    val favorites = remember { prefs.favorites }
    val live = LiveStore.state?.takeIf { !it.isBus }

    var myPos by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    LaunchedEffect(Unit) {
        val ok = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (ok) fetchLocation(ctx) { lat, lng -> myPos = lat to lng }
    }
    val nearest = myPos?.let { (lat, lng) -> repo.nearest(lat, lng, null, 1).firstOrNull()?.first?.cleanName }
    val current = live?.currentStation?.cleanName

    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(requested) {
        if (requested != null) {
            chosen = StationRepository.cleanName(requested)
            onRequestHandled()
        }
    }
    val stationName = chosen ?: current ?: nearest ?: destination ?: favorites.firstOrNull()
    val group: StationGroup? = remember(stationName) { stationName?.let { repo.group(it) } }

    // 목적지가 있으면: 이 역에서 탈 노선과 방면(다음 역)을 표시
    val myRoute: Map<String, String> = remember(group?.name, destination) {
        val from = group?.stations?.firstOrNull()
        val p = if (from != null && destination != null) pathFinder.plan(from, destination, via = prefs.routeVia(destination)) else null
        val seg = p?.segments?.firstOrNull()
        if (seg != null && seg.stations.size >= 2 && seg.from.cleanName == group?.name) {
            mapOf(seg.shortLine to normName(seg.stations[1].cleanName))
        } else emptyMap()
    }

    var result by remember(group?.name) { mutableStateOf<ArrivalResult?>(null) }
    var loading by remember { mutableStateOf(false) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            now = System.currentTimeMillis()
        }
    }
    LaunchedEffect(group?.name, key, refreshTick) {
        val g = group ?: return@LaunchedEffect
        if (key.isBlank()) {
            result = ArrivalResult.NoKey
            return@LaunchedEffect
        }
        if (g.stations.none { ArrivalApi.isCovered(it.shortLine) }) return@LaunchedEffect
        var force = refreshTick > 0
        while (true) {
            loading = true
            result = ArrivalStore.get(key, ArrivalApi.apiNames(g), force)
            loading = false
            force = false
            delay(REFRESH_MS)
        }
    }

    var query by remember { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier.fillMaxSize().imePadding(),
        contentPadding = PaddingValues(
            start = 16.dp, end = 16.dp,
            top = pad.calculateTopPadding() + 12.dp,
            bottom = pad.calculateBottomPadding() + 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            ScreenTitle("실시간 도착", "서울시 실시간 지하철 정보 · 30초마다 새로고침")
        }

        // ── 역 고르기
        item {
            SectionCard("역 고르기", accent = SubwayPalette.Green) {
                val results = remember(query) { if (query.isBlank()) emptyList() else repo.search(query, 8) }
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text("역 이름 또는 초성", color = SubwayPalette.Muted) },
                    leadingIcon = { Text("🔍", fontSize = 18.sp) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        results.firstOrNull()?.let { chosen = it.name; query = ""; focus.clearFocus() }
                    }),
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
                    results.forEach { g ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(SubwayPalette.CardHigh)
                                .clickable { chosen = g.name; query = ""; focus.clearFocus() }
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(g.name, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                            g.stations.distinctBy { it.shortLine }.take(4).forEach {
                                LineBadge(it.shortLine, it.colorHex, 24.dp)
                                Spacer(Modifier.width(4.dp))
                            }
                        }
                    }
                } else {
                    val quick = buildList {
                        current?.let { add("📍 지금 역" to it) }
                        nearest?.takeIf { it != current }?.let { add("📍 가까운 역" to it) }
                        destination?.let { add("🎯 목적지" to it) }
                        favorites.take(6).forEach { add("★" to it) }
                    }.distinctBy { it.second }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        quick.forEach { (tag, name) ->
                            val on = name == group?.name
                            Row(
                                Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(if (on) SubwayPalette.Blue.copy(alpha = 0.18f) else SubwayPalette.CardHigh)
                                    .border(1.5.dp, if (on) SubwayPalette.Blue else Color.Transparent, RoundedCornerShape(50))
                                    .clickable { chosen = name }
                                    .padding(horizontal = 14.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(tag, style = MaterialTheme.typography.bodyMedium, color = SubwayPalette.SubText)
                                Spacer(Modifier.width(6.dp))
                                Text(name, style = MaterialTheme.typography.titleMedium)
                            }
                        }
                    }
                }
            }
        }

        if (group == null) {
            item {
                Text(
                    "역을 고르면 들어오는 열차를 보여드려요.",
                    style = MaterialTheme.typography.titleMedium,
                    color = SubwayPalette.SubText,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        } else {
            // ── 역 이름 + 새로고침
            item {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
                    Column(Modifier.weight(1f)) {
                        FitText(group.name, MaterialTheme.typography.headlineMedium, color = SubwayPalette.Text, minScale = 0.6f)
                        val ok = result as? ArrivalResult.Ok
                        Text(
                            when {
                                loading -> "불러오는 중…"
                                ok != null -> "${((now - ok.fetchedAtMs) / 1000).coerceAtLeast(0)}초 전 정보"
                                else -> " "
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = SubwayPalette.SubText,
                        )
                    }
                    if (key.isNotBlank()) {
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(SubwayPalette.Blue.copy(alpha = 0.16f))
                                .clickable { refreshTick++ }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                        ) { Text("↻ 새로고침", style = MaterialTheme.typography.titleMedium, color = SubwayPalette.Blue) }
                    }
                }
            }

            if (key.isBlank()) {
                item { KeySetupCard(initialKey = "", onSave = { k -> prefs.arrivalApiKey = k; ArrivalStore.clear(); key = k }) }
            }

            // ── 노선별 도착 정보
            val families = group.stations.map { it.shortLine }.distinct().sortedBy { StationRepository.familyRank(it) }
            families.forEach { fam ->
                item(key = "fam_$fam") {
                    FamilyArrivals(
                        repo = repo, family = fam, result = result, now = now, hasKey = key.isNotBlank(),
                        myToward = myRoute[fam],
                    )
                }
            }

            if (key.isNotBlank()) {
                item { KeyChangeRow(key) { k -> prefs.arrivalApiKey = k; ArrivalStore.clear(); key = k } }
            }
        }
    }
}

@Composable
fun ScreenTitle(title: String, subtitle: String) {
    Column(Modifier.padding(horizontal = 4.dp, vertical = 4.dp)) {
        Text(title, style = MaterialTheme.typography.headlineSmall, color = SubwayPalette.Text)
        Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = SubwayPalette.SubText)
    }
}

/** 한 노선의 도착 정보: 방면별로 다음 열차 2~3대 */
@Composable
private fun FamilyArrivals(
    repo: StationRepository,
    family: String,
    result: ArrivalResult?,
    now: Long,
    hasKey: Boolean,
    myToward: String?,
) {
    SectionCard(
        title = family,
        accent = parseLineColor(repo.familyColor(family)),
        trailing = { LineBadge(family, repo.familyColor(family), 28.dp) },
    ) {
        when {
            !ArrivalApi.isCovered(family) ->
                Text("이 노선은 실시간 도착 정보가 제공되지 않아요.", style = MaterialTheme.typography.bodyLarge, color = SubwayPalette.SubText)
            !hasKey ->
                Text("인증키를 넣으면 보여드려요.", style = MaterialTheme.typography.bodyLarge, color = SubwayPalette.SubText)
            result == null ->
                Text("불러오는 중…", style = MaterialTheme.typography.bodyLarge, color = SubwayPalette.SubText)
            result is ArrivalResult.Fail ->
                AlertBanner(result.message, SubwayPalette.Amber)
            result is ArrivalResult.Ok -> {
                val trains = result.trains.filter { it.family == family }
                if (trains.isEmpty()) {
                    Text(
                        "지금 들어오는 열차 정보가 없어요. (운행 시간이 아니거나, 서울시 밖 역은 정보가 없어요)",
                        style = MaterialTheme.typography.bodyLarge,
                        color = SubwayPalette.SubText,
                    )
                } else {
                    val byDir = trains.groupBy { it.toward.ifBlank { it.updn } }
                        .toList()
                        .sortedWith(compareBy({ if (myToward != null && normName(it.first) == myToward) 0 else 1 }, { it.first }))
                    byDir.forEachIndexed { i, (dir, list) ->
                        if (i > 0) Hairline()
                        val mine = myToward != null && normName(dir) == myToward
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (list.first().toward.isNotBlank()) "$dir 방면" else dir,
                                style = MaterialTheme.typography.titleLarge,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Spacer(Modifier.width(8.dp))
                            val updn = list.first().updn
                            if (updn.isNotBlank() && list.first().toward.isNotBlank()) {
                                Text(updn, style = MaterialTheme.typography.bodyMedium, color = SubwayPalette.Muted)
                            }
                            if (mine) {
                                Spacer(Modifier.width(8.dp))
                                Pill("내 경로", SubwayPalette.Blue)
                            }
                        }
                        list.sortedBy { it.rank(result.fetchedAtMs, now) }
                            .filter { it.code != 2 || list.size == 1 }
                            .take(3)
                            .forEach { t -> TrainRow(t, result.fetchedAtMs, now, highlight = mine) }
                    }
                }
            }
            else -> {}
        }
    }
}

@Composable
private fun Pill(text: String, color: Color) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = color,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.16f))
            .padding(horizontal = 9.dp, vertical = 3.dp),
    )
}

@Composable
private fun TrainRow(t: TrainArrival, fetchedAt: Long, now: Long, highlight: Boolean) {
    val eta = t.etaText(fetchedAt, now)
    val soon = eta == "곧 도착" || eta == "도착" || eta == "1분 이내" || eta == "전역 도착" || eta == "전역 진입"
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(if (highlight) SubwayPalette.Blue.copy(alpha = 0.10f) else SubwayPalette.CardHigh)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(0.45f)) {
            FitText(
                eta,
                MaterialTheme.typography.headlineSmall,
                color = if (soon) SubwayPalette.Amber else SubwayPalette.Text,
                minScale = 0.6f,
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(0.55f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${t.destination}행",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                t.kind?.let { Spacer(Modifier.width(6.dp)); Pill(it, SubwayPalette.Red) }
                if (t.isLast) { Spacer(Modifier.width(6.dp)); Pill("막차", SubwayPalette.Amber) }
            }
            if (t.location.isNotBlank()) {
                Text("지금 ${t.location}", style = MaterialTheme.typography.bodyMedium, color = SubwayPalette.SubText, maxLines = 1)
            }
        }
    }
}

/** 인증키 넣기 안내 */
@Composable
fun KeySetupCard(initialKey: String, onSave: (String) -> Unit) {
    val ctx = LocalContext.current
    var text by remember { mutableStateOf(initialKey) }
    SectionCard("인증키가 필요해요", accent = SubwayPalette.Amber) {
        Text(
            "실시간 도착 정보는 서울시가 무료로 주는 ‘실시간 지하철 인증키’로 받아와요. 한 번만 넣으면 돼요. (하루 1,000번까지 조회)",
            style = MaterialTheme.typography.bodyLarge,
            color = SubwayPalette.SubText,
        )
        val steps = listOf(
            "아래 ‘인증키 받으러 가기’를 눌러 서울 열린데이터광장에 로그인해요.",
            "화면의 ‘인증키 신청’에서 실시간 지하철 인증키를 신청해요. (승인까지 기다려야 할 수 있어요)",
            "받은 인증키를 길게 눌러 복사한 뒤, 아래 칸에 붙여넣고 ‘저장’을 눌러요. (인증키 글자만 넣어요)",
        )
        steps.forEachIndexed { i, s ->
            Row(verticalAlignment = Alignment.Top) {
                Box(
                    Modifier.size(26.dp).clip(CircleShape).background(SubwayPalette.CardHigh),
                    contentAlignment = Alignment.Center,
                ) { Text("${i + 1}", style = MaterialTheme.typography.labelLarge, color = SubwayPalette.SkyText) }
                Spacer(Modifier.width(10.dp))
                Text(s, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            }
        }
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(SubwayPalette.CardHigh)
                .clickable {
                    runCatching {
                        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(KEY_PAGE)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }
                .padding(vertical = 14.dp),
            contentAlignment = Alignment.Center,
        ) { Text("🔑 인증키 받으러 가기", style = MaterialTheme.typography.titleMedium, color = SubwayPalette.SkyText) }
        OutlinedTextField(
            value = text,
            onValueChange = { text = it.trim() },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text("인증키 붙여넣기", color = SubwayPalette.Muted) },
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
        Box(
            Modifier
                .fillMaxWidth()
                .height(54.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(if (text.isNotBlank()) SubwayPalette.Blue else SubwayPalette.CardHigh)
                .clickable(enabled = text.isNotBlank()) { onSave(text) },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "저장",
                style = MaterialTheme.typography.titleLarge,
                color = if (text.isNotBlank()) Color.White else SubwayPalette.Muted,
            )
        }
    }
}

/** 인증키를 넣은 뒤: 바꾸기 / 지우기 */
@Composable
private fun KeyChangeRow(key: String, onChange: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    if (open) {
        KeySetupCard(initialKey = key, onSave = { onChange(it); open = false })
    } else {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "인증키 ${key.take(4)}••••  ·  정보 제공: 서울특별시",
                style = MaterialTheme.typography.bodyMedium,
                color = SubwayPalette.Muted,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { open = true }) { Text("인증키 바꾸기", color = SubwayPalette.SubText) }
        }
    }
}

// ───────────────────────── 다른 화면에 끼우는 '다음 열차' 줄 ─────────────────────────

/**
 * 한 역·한 노선·한 방면의 다음 열차 2대를 작게 보여줌.
 * 예) ⏱ 선유도 9호선 다음 열차 · 3분 10초 (중앙보훈병원행) · 9분 (김포공항행)
 */
@Composable
fun NextTrainsStrip(
    title: String,
    stationName: String,
    family: String,
    toward: String?,
    onDark: Boolean,
    onOpen: () -> Unit,
) {
    if (!ArrivalApi.isCovered(family)) return
    val ctx = LocalContext.current
    val prefs = remember { AppPrefs(ctx) }
    val repo = remember { StationLoader.get(ctx) }
    val key = remember { prefs.arrivalApiKey }
    var result by remember(stationName) { mutableStateOf<ArrivalResult?>(null) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(stationName, key) {
        val g = repo.group(stationName) ?: return@LaunchedEffect
        while (true) {
            result = ArrivalStore.get(key, ArrivalApi.apiNames(g))
            now = System.currentTimeMillis()
            repeat((REFRESH_MS / 5_000).toInt()) {
                delay(5_000)
                now = System.currentTimeMillis()
            }
        }
    }
    val bg = if (onDark) Color.White.copy(alpha = 0.14f) else SubwayPalette.CardHigh
    val sub = if (onDark) Color.White.copy(alpha = 0.8f) else SubwayPalette.SubText
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(bg)
            .clickable(onClick = onOpen)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("⏱ $title", style = MaterialTheme.typography.titleSmall, color = sub, modifier = Modifier.weight(1f))
            Text("전체 보기 ›", style = MaterialTheme.typography.bodyMedium, color = sub)
        }
        when (val r = result) {
            ArrivalResult.NoKey -> Text("인증키를 넣으면 다음 열차가 몇 분 뒤 오는지 보여드려요 ›", style = MaterialTheme.typography.bodyLarge, color = Color.White.takeIf { onDark } ?: SubwayPalette.Text)
            is ArrivalResult.Fail -> Text(r.message, style = MaterialTheme.typography.bodyLarge, color = SubwayPalette.Amber)
            is ArrivalResult.Ok -> {
                val list = r.trains
                    .filter { it.family == family && (toward == null || normName(it.toward) == normName(toward)) && it.code != 2 }
                    .sortedBy { it.rank(r.fetchedAtMs, now) }
                    .take(2)
                if (list.isEmpty()) {
                    Text("지금 들어오는 열차 정보가 없어요.", style = MaterialTheme.typography.bodyLarge, color = sub)
                } else {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        list.forEach { t ->
                            Row(verticalAlignment = Alignment.Bottom) {
                                Text(
                                    t.etaText(r.fetchedAtMs, now),
                                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Black),
                                    color = if (onDark) Color.White else SubwayPalette.Text,
                                )
                                Text(
                                    " ${t.destination}행" + (t.kind?.let { " · $it" } ?: ""),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = sub,
                                    modifier = Modifier.padding(bottom = 2.dp),
                                )
                            }
                        }
                    }
                }
            }
            null -> Text("불러오는 중…", style = MaterialTheme.typography.bodyLarge, color = sub)
        }
    }
}
