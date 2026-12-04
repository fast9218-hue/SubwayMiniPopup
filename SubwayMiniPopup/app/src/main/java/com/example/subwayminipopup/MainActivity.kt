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
import androidx.compose.foundation.layout.*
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
import com.example.subwayminipopup.receiver.BoardingTransitionReceiver
import com.example.subwayminipopup.service.SubwayOverlayService
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionRequest
import com.google.android.gms.location.DetectedActivity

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

    var hasLocationPerm by remember { mutableStateOf(checkLocationPermission(context)) }
    var hasOverlayPerm by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var autoLaunchEnabled by remember { mutableStateOf(prefs.getBoolean("auto_launch_enabled", true)) }
    var statusText by remember { mutableStateOf("권한을 허용한 뒤 미니 팝업을 실행해보세요.") }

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
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = "지하철 미니 전광판",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = "지하철 탑승 중 현재역 → 다음역 구간을 다른 앱 위에도 작은 팝업으로 띄워줍니다.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // 권한 상태 카드
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("1. 필수 권한 설정", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text("• 위치 권한: ${if (hasLocationPerm) "허용됨 ✅" else "필요함 ⚠️"}")
                Text("• 다른 앱 위에 표시: ${if (hasOverlayPerm) "허용됨 ✅" else "필요함 ⚠️"}")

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

        // 자동 감지 스위치
        Card(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("2. 탑승 시 자동 팝업", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        "차량/지하철 탑승이 감지되면 미니 전광판을 자동으로 띄웁니다.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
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

        // 실행 및 테스트 버튼
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("3. 미니 팝업 제어", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

                Button(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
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
                        if (!Settings.canDrawOverlays(context)) {
                            statusText = "먼저 '팝업 권한 설정'에서 다른 앱 위에 표시를 허용해주세요."
                            return@FilledTonalButton
                        }
                        val intent = Intent(context, SubwayOverlayService::class.java).apply {
                            action = SubwayOverlayService.ACTION_START_SIMULATION
                        }
                        ContextCompat.startForegroundService(context, intent)
                        statusText = "인천1호선 모의 주행 테스트 중입니다. 홈 화면으로 나가 팝업을 드래그해보세요!"
                    }
                ) {
                    Text("모의 주행 테스트 (집에서도 팝업 확인)")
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
