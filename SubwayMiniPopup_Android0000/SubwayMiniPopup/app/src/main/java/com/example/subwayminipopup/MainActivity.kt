package com.example.subwayminipopup

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.example.subwayminipopup.bus.BusRide
import com.example.subwayminipopup.data.AppPrefs
import com.example.subwayminipopup.data.CrashLog
import com.example.subwayminipopup.data.Commute
import com.example.subwayminipopup.service.Notifier
import com.example.subwayminipopup.service.SubwayOverlayService
import com.example.subwayminipopup.ui.AppRoot
import com.example.subwayminipopup.ui.SubwayPalette
import com.example.subwayminipopup.ui.SubwayTheme
import com.example.subwayminipopup.ui.startBusRide
import com.example.subwayminipopup.widget.CommuteWidget

class MainActivity : ComponentActivity() {

    companion object {
        /** 바로가기·탑승 감지 알림에서 "켜기" */
        const val ACTION_QUICK_START = "com.example.subwayminipopup.action.QUICK_START"
        const val ACTION_QUICK_STOP = "com.example.subwayminipopup.action.QUICK_STOP"
        /** 출근(회사역으로) / 퇴근(집역으로) / 자동(위치·시간으로 고름) */
        const val ACTION_QUICK_WORK = "com.example.subwayminipopup.action.QUICK_WORK"
        const val ACTION_QUICK_HOME = "com.example.subwayminipopup.action.QUICK_HOME"
        const val ACTION_QUICK_COMMUTE = "com.example.subwayminipopup.action.QUICK_COMMUTE"
        /** 휴대폰이 멈춘 전광판 다시 켜기 (버스 타던 중이면 버스로) */
        const val ACTION_QUICK_RESUME = "com.example.subwayminipopup.action.QUICK_RESUME"
    }

    private var pendingAction: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(this)
        val prefs = AppPrefs(this)
        applySystemBars(prefs.themeMode == AppPrefs.THEME_LIGHT)
        if (savedInstanceState == null) pendingAction = intent?.action
        setContent {
            var fontScale by remember { mutableFloatStateOf(prefs.appFontScale) }
            var themeMode by remember { mutableIntStateOf(prefs.themeMode) }
            val systemDark = isSystemInDarkTheme()
            val light = when (themeMode) {
                AppPrefs.THEME_LIGHT -> true
                AppPrefs.THEME_SYSTEM -> !systemDark
                else -> false
            }
            // 색은 화면 전체가 함께 읽는 값이라 그리기 전에 맞춰 둠
            if (SubwayPalette.light != light) SubwayPalette.light = light
            LaunchedEffect(light) { applySystemBars(light) }
            SubwayTheme(fontScale, light) {
                AppRoot(
                    fontScale = fontScale,
                    onFontScaleChange = { fontScale = it },
                    themeMode = themeMode,
                    onThemeModeChange = {
                        themeMode = it
                        prefs.themeMode = it
                    },
                )
            }
        }
    }

    /** 상태 표시줄 아이콘 색: 밝은 화면이면 어두운 아이콘 */
    private fun applySystemBars(light: Boolean) {
        val t = android.graphics.Color.TRANSPARENT
        if (light) {
            enableEdgeToEdge(statusBarStyle = SystemBarStyle.light(t, t), navigationBarStyle = SystemBarStyle.light(t, t))
        } else {
            enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(t), navigationBarStyle = SystemBarStyle.dark(t))
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingAction = intent.action
    }

    override fun onResume() {
        super.onResume()
        runQuickAction()
        // 앱을 열면 숨어 있던 팝업도 다시 보이게
        if (SubwayOverlayService.isRunning) SubwayOverlayService.send(this, SubwayOverlayService.ACTION_ENSURE_POPUP)
    }

    override fun onStop() {
        super.onStop()
        // 집·회사 역을 바꿨을 수 있으니 위젯 글자도 새로
        CommuteWidget.refresh(this)
    }

    private fun runQuickAction() {
        val action = pendingAction ?: return
        pendingAction = null
        when (action) {
            ACTION_QUICK_START -> {
                Notifier.cancelBoarding(this)
                if (SubwayOverlayService.hasLocationPermission(this)) {
                    SubwayOverlayService.send(this, SubwayOverlayService.ACTION_START)
                    Toast.makeText(this, "지하철 다음역 전광판을 켰어요", Toast.LENGTH_SHORT).show()
                    // 팝업이 뜨면 하던 화면으로 바로 돌아가기
                    if (Settings.canDrawOverlays(this)) moveTaskToBack(true)
                } else {
                    Toast.makeText(this, "위치 권한을 먼저 허용해 주세요", Toast.LENGTH_LONG).show()
                }
            }
            ACTION_QUICK_RESUME -> {
                Notifier.cancelBoarding(this)
                getSystemService(android.app.NotificationManager::class.java)?.cancel(Notifier.ID_RESTART)
                val prefs = AppPrefs(this)
                val ride = BusRide.fromJsonString(prefs.busRide)
                val ok = if (prefs.activeTrip != null && SubwayOverlayService.hasLocationPermission(this)) {
                    // 내가 정한 길 안내 중이었으면 하던 구간부터 이어서
                    SubwayOverlayService.send(this, SubwayOverlayService.ACTION_START_TRIP)
                    Toast.makeText(this, "길 안내를 다시 켰어요", Toast.LENGTH_SHORT).show()
                    true
                } else if (ride != null) startBusRide(this, prefs, ride)
                else if (SubwayOverlayService.hasLocationPermission(this)) {
                    SubwayOverlayService.send(this, SubwayOverlayService.ACTION_START)
                    Toast.makeText(this, "전광판을 다시 켰어요", Toast.LENGTH_SHORT).show()
                    true
                } else false
                if (ok && Settings.canDrawOverlays(this)) moveTaskToBack(true)
            }
            ACTION_QUICK_STOP -> {
                SubwayOverlayService.send(this, SubwayOverlayService.ACTION_STOP)
                Toast.makeText(this, "전광판을 껐어요", Toast.LENGTH_SHORT).show()
                moveTaskToBack(true)
            }
            ACTION_QUICK_WORK, ACTION_QUICK_HOME, ACTION_QUICK_COMMUTE -> startCommute(action)
        }
    }

    /** 출근/퇴근 한 번에: 목적지 정하고 전광판 켜기 */
    private fun startCommute(action: String) {
        val prefs = AppPrefs(this)
        val home = prefs.homeStation
        val work = prefs.workStation
        val target = when (action) {
            ACTION_QUICK_WORK -> Commute.Target.WORK
            ACTION_QUICK_HOME -> Commute.Target.HOME
            else -> Commute.byTime(System.currentTimeMillis())
        }
        // 내가 정한 길(버스·지하철 이어서)을 출퇴근으로 정해 두었으면 그 길로
        val myTrip = com.example.subwayminipopup.ui.TripStore.commute(prefs, target == Commute.Target.WORK)
        if (myTrip != null) {
            Notifier.cancelBoarding(this)
            if (com.example.subwayminipopup.ui.startMyTrip(this, prefs, myTrip) && Settings.canDrawOverlays(this)) moveTaskToBack(true)
            return
        }
        // 버스로 출퇴근을 저장해 두었으면 버스 안내로
        val busRide = BusRide.fromJsonString(if (target == Commute.Target.WORK) prefs.busCommuteWork else prefs.busCommuteHome)
        if (busRide != null) {
            Notifier.cancelBoarding(this)
            if (startBusRide(this, prefs, busRide) && Settings.canDrawOverlays(this)) moveTaskToBack(true)
            return
        }
        val dest = Commute.destinationFor(target, home, work)
        if (dest == null) {
            Toast.makeText(this, "첫 화면 ‘출퇴근’ 칸에서 집·회사 역을 먼저 정해 주세요", Toast.LENGTH_LONG).show()
            return
        }
        if (!SubwayOverlayService.hasLocationPermission(this)) {
            Toast.makeText(this, "위치 권한을 먼저 허용해 주세요", Toast.LENGTH_LONG).show()
            return
        }
        prefs.destination = dest
        prefs.pushRecent(dest)
        Notifier.cancelBoarding(this)
        if (SubwayOverlayService.isRunning) SubwayOverlayService.send(this, SubwayOverlayService.ACTION_SET_DESTINATION, dest)
        SubwayOverlayService.send(
            this,
            if (action == ACTION_QUICK_COMMUTE) SubwayOverlayService.ACTION_START_COMMUTE else SubwayOverlayService.ACTION_START,
        )
        Toast.makeText(this, "${target.icon} ${target.label}: ${dest}역까지 안내할게요", Toast.LENGTH_SHORT).show()
        if (Settings.canDrawOverlays(this)) moveTaskToBack(true)
    }
}
