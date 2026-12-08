package com.example.subwayminipopup.receiver

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.example.subwayminipopup.data.AppPrefs
import com.example.subwayminipopup.service.Notifier
import com.example.subwayminipopup.service.SubwayOverlayService
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionRequest
import com.google.android.gms.location.ActivityTransitionResult
import com.google.android.gms.location.DetectedActivity

/**
 * '대중교통/차량 탑승' 감지 → 전광판 켜기.
 * 안드로이드 11 이상은 백그라운드에서 위치 서비스를 직접 켤 수 없어서(원본은 여기서 실패)
 * 알림을 띄우고, 사용자가 누르면 앱이 전광판을 켭니다.
 */
class BoardingTransitionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!ActivityTransitionResult.hasResult(intent)) return
        val result = ActivityTransitionResult.extractResult(intent) ?: return
        if (!AppPrefs(context).autoLaunch || SubwayOverlayService.isRunning) return
        val entered = result.transitionEvents.any {
            it.activityType == DetectedActivity.IN_VEHICLE &&
                it.transitionType == ActivityTransition.ACTIVITY_TRANSITION_ENTER
        }
        if (!entered) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R &&
            SubwayOverlayService.hasLocationPermission(context) && Settings.canDrawOverlays(context)
        ) {
            try {
                SubwayOverlayService.send(context, SubwayOverlayService.ACTION_START_AUTO)
                return
            } catch (_: Exception) {
            }
        }
        Notifier.postBoardingPrompt(context)
    }
}

/** 재부팅·앱 업데이트 후 탑승 감지 다시 등록 (원본은 재부팅하면 감지가 꺼졌음) */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED ->
                if (AppPrefs(context).autoLaunch) BoardingDetector.register(context)
        }
    }
}

object BoardingDetector {
    private const val REQUEST_CODE = 2001

    fun hasPermission(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED

    private fun pendingIntent(ctx: Context): PendingIntent {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getBroadcast(ctx, REQUEST_CODE, Intent(ctx, BoardingTransitionReceiver::class.java), flags)
    }

    @SuppressLint("MissingPermission")
    fun register(ctx: Context) {
        if (!hasPermission(ctx)) return
        val req = ActivityTransitionRequest(
            listOf(
                ActivityTransition.Builder()
                    .setActivityType(DetectedActivity.IN_VEHICLE)
                    .setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_ENTER)
                    .build()
            )
        )
        try {
            ActivityRecognition.getClient(ctx).requestActivityTransitionUpdates(req, pendingIntent(ctx))
        } catch (_: Exception) {
        }
    }

    @SuppressLint("MissingPermission")
    fun unregister(ctx: Context) {
        try {
            ActivityRecognition.getClient(ctx).removeActivityTransitionUpdates(pendingIntent(ctx))
        } catch (_: Exception) {
        }
    }
}
