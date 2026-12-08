package com.example.subwayminipopup

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.example.subwayminipopup.data.AppPrefs
import com.example.subwayminipopup.service.Notifier
import com.example.subwayminipopup.service.SubwayOverlayService
import com.example.subwayminipopup.ui.HomeScreen
import com.example.subwayminipopup.ui.SubwayTheme

class MainActivity : ComponentActivity() {

    companion object {
        /** 바로가기·탑승 감지 알림에서 "켜기" */
        const val ACTION_QUICK_START = "com.example.subwayminipopup.action.QUICK_START"
        const val ACTION_QUICK_STOP = "com.example.subwayminipopup.action.QUICK_STOP"
    }

    private var pendingAction: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        if (savedInstanceState == null) pendingAction = intent?.action
        val prefs = AppPrefs(this)
        setContent {
            var fontScale by remember { mutableFloatStateOf(prefs.appFontScale) }
            SubwayTheme(fontScale) {
                HomeScreen(fontScale = fontScale, onFontScaleChange = { fontScale = it })
            }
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

    private fun runQuickAction() {
        val action = pendingAction ?: return
        pendingAction = null
        when (action) {
            ACTION_QUICK_START -> {
                Notifier.cancelBoarding(this)
                if (SubwayOverlayService.hasLocationPermission(this)) {
                    SubwayOverlayService.send(this, SubwayOverlayService.ACTION_START)
                    Toast.makeText(this, "지하철 미니 전광판을 켰어요", Toast.LENGTH_SHORT).show()
                    // 팝업이 뜨면 하던 화면으로 바로 돌아가기
                    if (Settings.canDrawOverlays(this)) moveTaskToBack(true)
                } else {
                    Toast.makeText(this, "위치 권한을 먼저 허용해 주세요", Toast.LENGTH_LONG).show()
                }
            }
            ACTION_QUICK_STOP -> {
                SubwayOverlayService.send(this, SubwayOverlayService.ACTION_STOP)
                Toast.makeText(this, "전광판을 껐어요", Toast.LENGTH_SHORT).show()
                moveTaskToBack(true)
            }
        }
    }
}
