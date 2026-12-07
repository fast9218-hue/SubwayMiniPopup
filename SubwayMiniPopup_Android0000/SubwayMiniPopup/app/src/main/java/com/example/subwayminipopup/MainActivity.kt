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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.subwayminipopup.data.StationRepository
import com.example.subwayminipopup.receiver.BoardingTransitionReceiver
import com.example.subwayminipopup.service.SubwayOverlayService
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionRequest
import com.google.android.gms.location.DetectedActivity
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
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
    var vibrateAlert by remember { mutableStateOf(prefs.getBoolean("alert_vibrate", true)) }
    var ttsAlert by remember { mutableStateOf(prefs.getBoolean("alert_tts", false)) }

    var popupAlpha by remember { mutableStateOf(prefs.getInt("popup_alpha", 92).toFloat()) }
    var popupScale by remember { mutableStateOf(prefs.getFloat("popup_scale", 1.0f)) }

    var statusText by remember { mutableStateOf("권한을 허용한 뒤 미니 팝업을 실행해보세요.") }

    val lineOptions = remember {
        listOf(
            "AUTO" to "자동 감지",
            "1호선" to "1호선",
            "2호선" to "2호선",
            "3호선" to "3호선",
            "4호선" to "4호선",
            "5호선" to "5호선",
            "6호선" to "6호선",
            "7호선" to "7호선",
            "8호선" to "8호선",
            "9호선" to "9호선",
            "인천1호선" to "인천1호선",
            "인천2호선" to "인천2호선"
        )
    }

    val searchResults = remember(destQuery, selectedLine) {
        if (destQuery.isBlank()) emptyList()
        else repository.searchStations(destQuery, selectedLine).take(6)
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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = "지하철 미니 전광판",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = "1~9호선 · 인천1·2호선 지원 · 역 좌우 스와이프 미리보기 · 하차역 진동/음성 알림",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // 1. 필수 권한
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("1. 필수 권한 설정", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text("• 위치 권한: ${if (hasLocationPerm) "허용됨 ✅" else "필요함 ⚠️"}  |  팝업 권한: ${if (hasOverlayPerm) "허용됨 ✅" else "필요함 ⚠️"}")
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
                    }) {
                        Text("위치·알림 권한 요청")
                    }
                    OutlinedButton(onClick = {
                        val intent = Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:${context.packageName}")
                        )
                        overlaySettingsLauncher.launch(intent)
                    }) {
                        Text("팝업 권한 설정")
                    }
                }
            }
        }

        // 2. 탑승 호선 선택
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("2. 탑승 호선 선택", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(lineOptions) { (key, label) ->
                        FilterChip(
                            selected = selectedLine == key,
                            onClick = {
                                selectedLine = key
                                prefs.edit().putString("selected_line", key).apply()
                                val intent = Intent(context, SubwayOverlayService::class.java).apply {
                                    action = SubwayOverlayService.ACTION_SET_LINE
                                    putExtra(SubwayOverlayService.EXTRA_LINE, key)
                                }
                                context.startService(intent)
                                statusText = if (key == "AUTO") "자동 호선 감지로 전환했습니다." else "${label}으로 고정했습니다."
                            },
                            label = { Text(label) }
                        )
                    }
                }
            }
        }

        // 3. 하차역(목적지) 알림 설정
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("3. 내릴 역(하차) 알림", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    if (destinationName.isNotEmpty()) {
                        TextButton(onClick = {
                            destinationName = ""
                            prefs.edit().remove("destination_station").apply()
                            context.startService(Intent(context, SubwayOverlayService::class.java).apply {
                                action = SubwayOverlayService.ACTION_SET_DESTINATION
                                putExtra(SubwayOverlayService.EXTRA_DESTINATION, "")
                            })
                        }) {
                            Text("해제")
                        }
                    }
                }

                if (destinationName.isNotEmpty()) {
                    Text(
                        text = "설정된 하차역: 🎯 ${destinationName}역 (1정거장 전부터 알림)",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                OutlinedTextField(
                    value = destQuery,
                    onValueChange = { destQuery = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("내릴 역 이름 검색 (예: 금정, 강남, 여의도)") }
                )

                searchResults.forEach { st ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                destinationName = st.name
                                destQuery = ""
                                prefs.edit().putString("destination_station", st.name).apply()
                                context.startService(Intent(context, SubwayOverlayService::class.java).apply {
                                    action = SubwayOverlayService.ACTION_SET_DESTINATION
                                    putExtra(SubwayOverlayService.EXTRA_DESTINATION, st.name)
                                })
                                statusText = "하차역 알림을 '${st.name}역'으로 설정했습니다."
                            }
                            .padding(vertical = 8.dp, horizontal = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(st.name, fontWeight = FontWeight.Medium)
                        Text(st.shortLine, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("도착/1정거장 전 진동 알림", style = MaterialTheme.typography.bodyMedium)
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
                    Text("한국어 음성 안내 (TTS)", style = MaterialTheme.typography.bodyMedium)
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

        // 4. 팝업 스타일 & 자동 실행
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("4. 팝업 디자인 및 자동 실행", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

                Text("투명도: ${popupAlpha.roundToInt()}%", style = MaterialTheme.typography.bodySmall)
                Slider(
                    value = popupAlpha,
                    onValueChange = {
                        popupAlpha = it
                        prefs.edit().putInt("popup_alpha", it.roundToInt()).apply()
                        context.startService(Intent(context, SubwayOverlayService::class.java).apply {
                            action = SubwayOverlayService.ACTION_SET_STYLE
                        })
                    },
                    valueRange = 55f..100f
                )

                Text("글자 크기: ${String.format("%.0f%%", popupScale * 100)}", style = MaterialTheme.typography.bodySmall)
                Slider(
                    value = popupScale,
                    onValueChange = {
                        popupScale = it
                        prefs.edit().putFloat("popup_scale", it).apply()
                        context.startService(Intent(context, SubwayOverlayService::class.java).apply {
                            action = SubwayOverlayService.ACTION_SET_STYLE
                        })
                    },
                    valueRange = 0.85f..1.25f
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("지하철 탑승 감지 시 자동 팝업", style = MaterialTheme.typography.bodyMedium)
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

        // 5. 실행 및 제어
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("5. 미니 팝업 제어", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

                Button(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        if (!hasLocationPerm) {
                            statusText = "먼저 '위치·알림 권한 요청'에서 위치 권한을 허용해주세요."
                            return@Button
                        }
                        if (!Settings.canDrawOverlays(context)) {
                            statusText = "먼저 '팝업 권한 설정'에서 다른 앱 위에 표시를 허용해주세요."
                            return@Button
                        }
                        val intent = Intent(context, SubwayOverlayService::class.java).apply {
                            action = SubwayOverlayService.ACTION_START
                        }
                        ContextCompat.startForegroundService(context, intent)
                        statusText = "실시간 GPS 미니 전광판이 실행되었습니다."
                    }
                ) {
                    Text("실시간 GPS 미니 팝업 띄우기")
                }

                FilledTonalButton(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        if (!hasLocationPerm) {
                            statusText = "먼저 '위치·알림 권한 요청'에서 위치 권한을 허용해주세요."
                            return@FilledTonalButton
                        }
                        if (!Settings.canDrawOverlays(context)) {
                            statusText = "먼저 '팝업 권한 설정'에서 다른 앱 위에 표시를 허용해주세요."
                            return@FilledTonalButton
                        }
                        val simLine = if (selectedLine == "AUTO") "1호선(경부)" else selectedLine
                        val intent = Intent(context, SubwayOverlayService::class.java).apply {
                            action = SubwayOverlayService.ACTION_START_SIMULATION
                            putExtra(SubwayOverlayService.EXTRA_LINE, simLine)
                        }
                        ContextCompat.startForegroundService(context, intent)
                        statusText = "$simLine 모의 주행 중! 역 이름을 좌우로 밀어 앞뒤 역을 확인해보세요."
                    }
                ) {
                    Text("모의 주행 테스트 (기능 체험)")
                }

                OutlinedButton(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        val intent = Intent(context, SubwayOverlayService::class.java).apply {
                            action = SubwayOverlayService.ACTION_STOP
                        }
                        context.startService(intent)
                        statusText = "미니 팝업을 종료했습니다."
                    }
                ) {
                    Text("미니 팝업 끄기")
                }

                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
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
