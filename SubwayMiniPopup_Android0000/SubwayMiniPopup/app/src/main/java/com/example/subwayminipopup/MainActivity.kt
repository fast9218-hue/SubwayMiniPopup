package com.example.subwayminipopup

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.example.subwayminipopup.data.StationRepository
import com.example.subwayminipopup.receiver.BoardingTransitionReceiver
import com.example.subwayminipopup.service.SubwayOverlayService
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionRequest
import com.google.android.gms.location.DetectedActivity
import kotlin.math.roundToInt

private data class LineUiOption(val key: String, val label: String, val colorHex: Long)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val colorScheme = lightColorScheme(
                primary = Color(0xFF1D4ED8),
                secondary = Color(0xFF0EA5E9),
                background = Color(0xFFF1F5F9),
                surface = Color(0xFFFFFFFF),
                surfaceVariant = Color(0xFFE2E8F0)
            )
            MaterialTheme(colorScheme = colorScheme) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    SubwayHomeScreen()
                }
            }
        }
    }
}

@Composable
fun SubwayHomeScreen() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("subway_prefs", Context.MODE_PRIVATE) }
    val repository = remember { StationRepository(context) }

    var hasLocationPerm by remember { mutableStateOf(checkLocationPermission(context)) }
    var hasOverlayPerm by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var autoLaunchEnabled by remember { mutableStateOf(prefs.getBoolean("auto_launch_enabled", true)) }
    var selectedLine by remember { mutableStateOf(prefs.getString("selected_line", "AUTO") ?: "AUTO") }

    var destinationName by remember { mutableStateOf(prefs.getString("destination_station", "") ?: "") }
    var destQuery by remember { mutableStateOf("") }
    var favoriteStations by remember {
        val raw = prefs.getString("favorite_stations", "선유도,안양,강남,여의도") ?: "선유도,안양,강남,여의도"
        mutableStateOf(raw.split(",").filter { it.isNotBlank() })
    }

    var vibrateAlert by remember { mutableStateOf(prefs.getBoolean("alert_vibrate", true)) }
    var ttsAlert by remember { mutableStateOf(prefs.getBoolean("alert_tts", false)) }

    var popupAlpha by remember { mutableStateOf(prefs.getInt("popup_alpha", 92).toFloat()) }
    var popupScale by remember { mutableStateOf(prefs.getFloat("popup_scale", 1.0f)) }

    var statusText by remember { mutableStateOf("원하는 설정을 마친 뒤 상단 버튼을 눌러 실행하세요.") }

    val lineOptions = remember {
        listOf(
            LineUiOption("AUTO", "자동", 0xFF334155),
            LineUiOption("1호선", "1호선", 0xFF0052A4),
            LineUiOption("2호선", "2호선", 0xFF00A84D),
            LineUiOption("3호선", "3호선", 0xFFEF7C1C),
            LineUiOption("4호선", "4호선", 0xFF00A5DE),
            LineUiOption("5호선", "5호선", 0xFF996CAC),
            LineUiOption("6호선", "6호선", 0xFFCD7C2F),
            LineUiOption("7호선", "7호선", 0xFF747F00),
            LineUiOption("8호선", "8호선", 0xFFE6186C),
            LineUiOption("9호선", "9호선", 0xFFBDB092),
            LineUiOption("인천1호선", "인천1", 0xFF6E98BB),
            LineUiOption("인천2호선", "인천2", 0xFFED8B00)
        )
    }

    val activeLineOption = lineOptions.firstOrNull { it.key == selectedLine } ?: lineOptions.first()

    val searchResults = remember(destQuery, selectedLine) {
        if (destQuery.isBlank()) emptyList()
        else repository.searchStations(destQuery, null).take(8)
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasLocationPerm = checkLocationPermission(context)
                hasOverlayPerm = Settings.canDrawOverlays(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        hasLocationPerm = checkLocationPermission(context)
        hasOverlayPerm = Settings.canDrawOverlays(context)
        if (hasLocationPerm && autoLaunchEnabled) {
            registerActivityTransition(context)
        }
    }

    val overlaySettingsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        hasOverlayPerm = Settings.canDrawOverlays(context)
    }

    fun selectDestination(name: String) {
        destinationName = name
        destQuery = ""
        prefs.edit().putString("destination_station", name).apply()
        if (name.isNotBlank()) {
            val updatedFavs = (listOf(name) + favoriteStations.filter { it != name }).take(5)
            favoriteStations = updatedFavs
            prefs.edit().putString("favorite_stations", updatedFavs.joinToString(",")).apply()
        }
        if (SubwayOverlayService.isRunning) {
            try {
                context.startService(Intent(context, SubwayOverlayService::class.java).apply {
                    action = SubwayOverlayService.ACTION_SET_DESTINATION
                    putExtra(SubwayOverlayService.EXTRA_DESTINATION, name)
                })
            } catch (_: Exception) {}
        }
        statusText = if (name.isBlank()) "하차역 알림을 해제했습니다." else "'${name}역' 하차 및 환승 알림이 설정되었습니다."
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 상단 타이틀
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = "지하철 미니 전광판",
                fontSize = 24.sp,
                fontWeight = FontWeight.ExtraBold,
                color = Color(0xFF0F172A)
            )
            Text(
                text = "수도권 1~9호선 · 인천 1·2호선 실시간 추적 및 환승 알림",
                fontSize = 13.sp,
                color = Color(0xFF64748B)
            )
        }

        // 히어로 라이브 프리뷰 & 원터치 실행 카드
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF0F172A))
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(activeLineOption.colorHex))
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = if (selectedLine == "AUTO") "자동 감지" else activeLineOption.label,
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = if (destinationName.isNotEmpty()) "🎯 목적지: ${destinationName}역" else "목적지 미설정",
                        color = if (destinationName.isNotEmpty()) Color(0xFF7DD3FC) else Color(0xFF94A3B8),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }

                // 미니 팝업 미리보기
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Text("이전역", color = Color(0xFF64748B), fontSize = 13.sp)
                    Text("  ›  ", color = Color(0xFF475569), fontSize = 15.sp)
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF1E293B))
                            .padding(horizontal = 14.dp, vertical = 6.dp)
                    ) {
                        Text("현재역", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    }
                    Text("  ›  ", color = Color(0xFF38BDF8), fontSize = 15.sp)
                    Text("다음역", color = Color(0xFF7DD3FC), fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2563EB)),
                        onClick = {
                            if (!hasLocationPerm) {
                                statusText = "아래에서 먼저 위치 권한을 허용해 주세요."
                                return@Button
                            }
                            if (!Settings.canDrawOverlays(context)) {
                                statusText = "아래에서 먼저 팝업 권한을 허용해 주세요."
                                return@Button
                            }
                            ContextCompat.startForegroundService(
                                context,
                                Intent(context, SubwayOverlayService::class.java).apply {
                                    action = SubwayOverlayService.ACTION_START
                                }
                            )
                            statusText = "실시간 GPS 미니 전광판을 띄웠습니다."
                        }
                    ) {
                        Text("전광판 켜기", fontWeight = FontWeight.Bold)
                    }

                    FilledTonalButton(
                        shape = RoundedCornerShape(14.dp),
                        onClick = {
                            if (!hasLocationPerm || !Settings.canDrawOverlays(context)) {
                                statusText = "위치 권한과 팝업 권한을 먼저 허용해 주세요."
                                return@FilledTonalButton
                            }
                            val simLine = if (selectedLine == "AUTO") "1호선(경부)" else selectedLine
                            ContextCompat.startForegroundService(
                                context,
                                Intent(context, SubwayOverlayService::class.java).apply {
                                    action = SubwayOverlayService.ACTION_START_SIMULATION
                                    putExtra(SubwayOverlayService.EXTRA_LINE, simLine)
                                }
                            )
                            statusText = "$simLine 모의 주행 시작! 팝업을 좌우로 밀어보세요."
                        }
                    ) {
                        Text("테스트")
                    }

                    OutlinedButton(
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFCBD5E1)),
                        onClick = {
                            if (SubwayOverlayService.isRunning) {
                                context.startService(
                                    Intent(context, SubwayOverlayService::class.java).apply {
                                        action = SubwayOverlayService.ACTION_STOP
                                    }
                                )
                            }
                            statusText = "미니 전광판을 종료했습니다."
                        }
                    ) {
                        Text("끄기")
                    }
                }

                Text(
                    text = statusText,
                    fontSize = 12.sp,
                    color = Color(0xFF93C5FD)
                )
            }
        }

        // 권한 배지 (둘 다 허용되지 않았을 때만 강조)
        if (!hasLocationPerm || !hasOverlayPerm) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFFFFFBEB))
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("필수 권한 확인", fontWeight = FontWeight.Bold, color = Color(0xFF92400E))
                    Text(
                        "위치: ${if (hasLocationPerm) "허용됨 ✅" else "필요함 ⚠️"}  ·  다른 앱 위 팝업: ${if (hasOverlayPerm) "허용됨 ✅" else "필요함 ⚠️"}",
                        fontSize = 13.sp,
                        color = Color(0xFF78350F)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            val perms = buildList {
                                add(Manifest.permission.ACCESS_FINE_LOCATION)
                                add(Manifest.permission.ACCESS_COARSE_LOCATION)
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                    add(Manifest.permission.ACTIVITY_RECOGNITION)
                                }
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    add(Manifest.permission.POST_NOTIFICATIONS)
                                }
                            }.toTypedArray()
                            permLauncher.launch(perms)
                        }) { Text("위치·알림 허용") }
                        OutlinedButton(onClick = {
                            overlaySettingsLauncher.launch(
                                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                            )
                        }) { Text("팝업 허용") }
                    }
                }
            }
        }

        // 호선 선택 카드
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = Color.White)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("탑승 호선 선택", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(lineOptions) { item ->
                        FilterChip(
                            selected = selectedLine == item.key,
                            onClick = {
                                selectedLine = item.key
                                prefs.edit().putString("selected_line", item.key).apply()
                                if (SubwayOverlayService.isRunning) {
                                    context.startService(
                                        Intent(context, SubwayOverlayService::class.java).apply {
                                            action = SubwayOverlayService.ACTION_SET_LINE
                                            putExtra(SubwayOverlayService.EXTRA_LINE, item.key)
                                        }
                                    )
                                }
                                statusText = if (item.key == "AUTO") "자동 호선 감지 모드입니다." else "${item.label}으로 설정했습니다."
                            },
                            leadingIcon = {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .clip(CircleShape)
                                        .background(Color(item.colorHex))
                                )
                            },
                            label = { Text(item.label, fontSize = 13.sp) }
                        )
                    }
                }
            }
        }

        // 목적지(하차 & 환승) 알림 카드
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = Color.White)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("목적지 · 환승 알림", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text("환승역 1정거장 전/도착, 최종역 1정거장 전/도착 모두 알림", fontSize = 11.5.sp, color = Color(0xFF64748B))
                    }
                    if (destinationName.isNotEmpty()) {
                        TextButton(onClick = { selectDestination("") }) { Text("해제") }
                    }
                }

                if (destinationName.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFFEFF6FF))
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Text(
                            text = "🎯 현재 지정된 하차역: ${destinationName}역 (환승·도착 자동 알림)",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF1D4ED8)
                        )
                    }
                }

                // 즐겨찾기 / 최근 역 원터치 칩 (현재 지정된 역 강조)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(favoriteStations) { fav ->
                        FilterChip(
                            selected = fav == destinationName,
                            onClick = { selectDestination(fav) },
                            label = { Text("⭐ $fav", fontSize = 12.sp) }
                        )
                    }
                }

                OutlinedTextField(
                    value = destQuery,
                    onValueChange = { destQuery = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    label = { Text("내릴 역 검색 (예: 선유도, 금정, 강남)") }
                )

                searchResults.forEach { st ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { selectDestination(st.name) }
                            .padding(vertical = 8.dp, horizontal = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(st.name, fontWeight = FontWeight.SemiBold)
                        Text(st.shortLine, color = Color(0xFF64748B), fontSize = 13.sp)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("진동 알림", fontSize = 14.sp)
                    Switch(
                        checked = vibrateAlert,
                        onCheckedChange = {
                            vibrateAlert = it
                            prefs.edit().putBoolean("alert_vibrate", it).apply()
                        }
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("한국어 음성 안내 (TTS)", fontSize = 14.sp)
                    Switch(
                        checked = ttsAlert,
                        onCheckedChange = {
                            ttsAlert = it
                            prefs.edit().putBoolean("alert_tts", it).apply()
                        }
                    )
                }
            }
        }

        // 팝업 스타일 & 자동 실행 카드
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = Color.White)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("팝업 스타일 및 자동 실행", fontWeight = FontWeight.Bold, fontSize = 15.sp)

                Text("투명도 ${popupAlpha.roundToInt()}%", fontSize = 12.sp, color = Color(0xFF64748B))
                Slider(
                    value = popupAlpha,
                    onValueChange = {
                        popupAlpha = it
                        prefs.edit().putInt("popup_alpha", it.roundToInt()).apply()
                        if (SubwayOverlayService.isRunning) {
                            context.startService(Intent(context, SubwayOverlayService::class.java).apply {
                                action = SubwayOverlayService.ACTION_SET_STYLE
                            })
                        }
                    },
                    valueRange = 55f..100f
                )

                Text("글자 크기 ${String.format("%.0f%%", popupScale * 100)}", fontSize = 12.sp, color = Color(0xFF64748B))
                Slider(
                    value = popupScale,
                    onValueChange = {
                        popupScale = it
                        prefs.edit().putFloat("popup_scale", it).apply()
                        if (SubwayOverlayService.isRunning) {
                            context.startService(Intent(context, SubwayOverlayService::class.java).apply {
                                action = SubwayOverlayService.ACTION_SET_STYLE
                            })
                        }
                    },
                    valueRange = 0.85f..1.25f
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("지하철 탑승 감지 시 자동 팝업", fontSize = 14.sp)
                    Switch(
                        checked = autoLaunchEnabled,
                        onCheckedChange = { enabled ->
                            autoLaunchEnabled = enabled
                            prefs.edit().putBoolean("auto_launch_enabled", enabled).apply()
                            if (enabled && hasLocationPerm) {
                                registerActivityTransition(context)
                            }
                        }
                    )
                }
            }
        }
    }
}

private fun checkLocationPermission(context: Context): Boolean {
    return ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.ACCESS_FINE_LOCATION
    ) == PackageManager.PERMISSION_GRANTED
}

@SuppressLint("MissingPermission")
private fun registerActivityTransition(context: Context) {
    val transitions = listOf(
        ActivityTransition.Builder()
            .setActivityType(DetectedActivity.IN_VEHICLE)
            .setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_ENTER)
            .build()
    )
    val request = ActivityTransitionRequest(transitions)
    val intent = Intent(context, BoardingTransitionReceiver::class.java)
    val pendingIntent = PendingIntent.getBroadcast(
        context,
        2001,
        intent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
    )
    ActivityRecognition.getClient(context)
        .requestActivityTransitionUpdates(request, pendingIntent)
}
