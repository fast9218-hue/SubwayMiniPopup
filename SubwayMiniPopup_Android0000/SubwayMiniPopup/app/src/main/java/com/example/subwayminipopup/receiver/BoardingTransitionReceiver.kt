package com.example.subwayminipopup.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.example.subwayminipopup.service.SubwayOverlayService
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionResult
import com.google.android.gms.location.DetectedActivity

/**
 * 사용자의 차량/대중교통 탑승(IN_VEHICLE) 상태 전환을 감지하여
 * 미니 전광판 오버레이 서비스를 자동으로 시작하거나 안내합니다.
 */
class BoardingTransitionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (!ActivityTransitionResult.hasResult(intent)) return
        val result = ActivityTransitionResult.extractResult(intent) ?: return

        val prefs = context.getSharedPreferences("subway_prefs", Context.MODE_PRIVATE)
        val autoLaunchEnabled = prefs.getBoolean("auto_launch_enabled", true)
        if (!autoLaunchEnabled) return

        for (event in result.transitionEvents) {
            if (event.activityType == DetectedActivity.IN_VEHICLE &&
                event.transitionType == ActivityTransition.ACTIVITY_TRANSITION_ENTER
            ) {
                if (Settings.canDrawOverlays(context)) {
                    val serviceIntent = Intent(context, SubwayOverlayService::class.java).apply {
                        action = SubwayOverlayService.ACTION_START_AUTO
                    }
                    ContextCompat.startForegroundService(context, serviceIntent)
                }
            }
        }
    }
}
