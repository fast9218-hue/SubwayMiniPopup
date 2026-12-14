package com.example.subwayminipopup.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.media.AudioAttributes
import android.media.RingtoneManager
import androidx.core.app.NotificationCompat
import com.example.subwayminipopup.MainActivity
import com.example.subwayminipopup.R
import com.example.subwayminipopup.data.SubwayRouteState

/**
 * 알림 채널/알림 생성.
 * - 실시간 전광판: 잠금화면·AOD에서도 보이는 진행 중 알림 (원본 채널 ID 유지)
 * - 하차/환승 알림: 상단 팝업(헤드업) + 잠금화면 표시 → 화면이 꺼져 있어도 놓치지 않음
 * - 강력 알람: 확인을 누를 때까지 알람음 반복 (졸다가 지나치는 것 방지)
 */
object Notifier {
    const val CH_LIVE = "subway_live_lockscreen_v2"
    const val CH_ALERT = "subway_alert_v2"
    const val CH_ALARM = "subway_alarm_v2"
    const val CH_BOARDING = "subway_boarding_v2"

    const val ID_LIVE = 1001
    const val ID_ALERT = 1002
    const val ID_BOARDING = 1003
    const val ID_RESTART = 1004

    fun ensureChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        val live = NotificationChannel(CH_LIVE, "실시간 전광판 (잠금화면/AOD)", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "현재역·다음역·목적지까지 남은 역을 잠금화면에 계속 표시합니다."
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        val alert = NotificationChannel(CH_ALERT, "하차·환승 알림", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "목적지·환승역 도착 전에 화면 상단과 잠금화면으로 알려줍니다."
            enableVibration(false) // 진동은 설정에 따라 앱이 직접 울림
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        val alarm = NotificationChannel(CH_ALARM, "강력 하차 알람 (확인할 때까지 울림)", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "잠들어도 깨울 수 있도록 알람 소리로 반복해서 울립니다."
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM), attrs)
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 700, 300, 700, 300, 700)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        val boarding = NotificationChannel(CH_BOARDING, "탑승 감지", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "대중교통 탑승이 감지되면 전광판을 켤지 물어봅니다."
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        nm.createNotificationChannels(listOf(live, alert, alarm, boarding))
    }

    fun openAppIntent(ctx: Context, action: String? = null, requestCode: Int = 0): PendingIntent {
        val i = Intent(ctx, MainActivity::class.java).apply {
            this.action = action
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        return PendingIntent.getActivity(ctx, requestCode, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun serviceIntent(ctx: Context, action: String, requestCode: Int): PendingIntent {
        val i = Intent(ctx, SubwayOverlayService::class.java).setAction(action)
        return PendingIntent.getService(ctx, requestCode, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    fun buildLive(ctx: Context, s: SubwayRouteState?, screenLocked: Boolean, simulating: Boolean): Notification {
        val cur = s?.currentStation
        val next = s?.nextStation
        val tag = s?.shortLine?.takeIf { it.isNotEmpty() }?.let { if (s.isBus) "[🚌$it] " else "[$it] " } ?: ""
        val title = when {
            s == null -> "지하철 위치 추적 준비 중…"
            cur != null && next != null -> "$tag${cur.name} ▸ ${next.name}"
            cur != null -> tag + s.placeName(cur.name)
            else -> "지하철 다음역"
        }
        val lines = ArrayList<String>()
        if (s != null) {
            val dest = s.destinationName
            if (dest != null && s.remainingStops != null && s.alertLevel == com.example.subwayminipopup.data.DestinationAlertLevel.NONE) {
                lines.add(
                    "🎯 ${dest}까지 ${s.remainingStops}${s.stopUnit}" +
                        (s.remainingMinutes?.let { " · 약 ${it}분" } ?: "") +
                        (s.etaText?.let { " · $it 도착" } ?: "")
                )
            } else if (s.statusMessage.isNotEmpty()) {
                lines.add(s.statusMessage)
            }
            if (s.isBus && s.busWaiting && s.statusMessage.isNotEmpty() && lines.firstOrNull() != s.statusMessage) lines.add(0, s.statusMessage)
            if (s.nextTransferStation != null && (s.stopsToTransfer ?: 0) > 0) {
                lines.add(
                    "🔁 ${s.stopsToTransfer}역 후 ${s.nextTransferStation} → ${s.nextTransferLine ?: ""}" +
                        (s.nextTransferBound?.let { " $it" } ?: "") +
                        (s.fastTransferDoor?.let { " · 빠른환승 $it" } ?: "")
                )
            }
            s.quickExit?.let { lines.add("🚪 빠른 하차 " + it.replace("\n", " · ")) }
            s.lastTrainNote?.let { lines.add(it) }
            if (s.directionLabel.isNotEmpty()) lines.add(s.directionLabel + if (s.directionGuessed) " (추정)" else "")
        }
        val text = lines.firstOrNull() ?: "역 근처에서 자동으로 추적을 시작합니다."
        val color = runCatching { Color.parseColor(s?.lineColorHex ?: "#3B82F6") }.getOrDefault(Color.parseColor("#3B82F6"))

        val b = NotificationCompat.Builder(ctx, CH_LIVE)
            .setSmallIcon(R.drawable.ic_stat_subway)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(lines.joinToString("\n").ifEmpty { text }))
            .setSubText(
                if (simulating) "모의 주행" else if (LiveStore.popupClosed) "전광판 닫힘 · 안내 중"
                else if (screenLocked) "잠금화면 모드" else "실시간",
            )
            .setColor(color)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openAppIntent(ctx))
            .addAction(0, "전광판 보이기", serviceIntent(ctx, SubwayOverlayService.ACTION_SHOW_POPUP, 13))
            .addAction(0, "⇄ 방향", serviceIntent(ctx, SubwayOverlayService.ACTION_REVERSE, 11))
            .addAction(0, "종료", serviceIntent(ctx, SubwayOverlayService.ACTION_STOP, 12))
        if (s != null && next != null && !s.isPreviewMode) b.setProgress(100, s.progressPercent.coerceIn(1, 99), false)
        return b.build()
    }

    fun postAlert(ctx: Context, title: String, text: String, strong: Boolean, colorHex: String?) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        val color = runCatching { Color.parseColor(colorHex ?: "#F59E0B") }.getOrDefault(Color.parseColor("#F59E0B"))
        val b = NotificationCompat.Builder(ctx, if (strong) CH_ALARM else CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat_subway)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setColor(color)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(if (strong) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_NAVIGATION)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setTimeoutAfter(if (strong) 120_000L else 90_000L)
            .setContentIntent(openAppIntent(ctx, requestCode = 21))
            .addAction(0, if (strong) "알람 끄기" else "확인", serviceIntent(ctx, SubwayOverlayService.ACTION_DISMISS_ALERT, 22))
        val n = b.build()
        if (strong) n.flags = n.flags or Notification.FLAG_INSISTENT
        try {
            nm.notify(ID_ALERT, n)
        } catch (_: SecurityException) {
            // 알림 권한 없음 → 진동/음성/팝업으로만 알림
        }
    }

    fun cancelAlert(ctx: Context) {
        ctx.getSystemService(NotificationManager::class.java)?.cancel(ID_ALERT)
    }

    fun postBoardingPrompt(ctx: Context) {
        ensureChannels(ctx)
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        val open = openAppIntent(ctx, MainActivity.ACTION_QUICK_START, 31)
        val n = NotificationCompat.Builder(ctx, CH_BOARDING)
            .setSmallIcon(R.drawable.ic_stat_subway)
            .setContentTitle("🚇 대중교통 탑승이 감지됐어요")
            .setContentText("탭하면 지하철 다음역 전광판을 켭니다")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .setAutoCancel(true)
            .setTimeoutAfter(10 * 60_000L)
            .setContentIntent(open)
            .addAction(0, "전광판 켜기", open)
            .build()
        try {
            nm.notify(ID_BOARDING, n)
        } catch (_: SecurityException) {
        }
    }

    /** 휴대폰이 앱을 멈춰서 전광판이 꺼졌을 때: 눌러서 다시 켜기 */
    fun postRestartPrompt(ctx: Context) {
        ensureChannels(ctx)
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        val open = openAppIntent(ctx, MainActivity.ACTION_QUICK_RESUME, 32)
        val n = NotificationCompat.Builder(ctx, CH_BOARDING)
            .setSmallIcon(R.drawable.ic_stat_subway)
            .setContentTitle("전광판이 꺼졌어요")
            .setContentText("휴대폰이 앱을 잠시 멈췄어요 · 눌러서 다시 켜기")
            .setStyle(
                NotificationCompat.BigTextStyle().bigText(
                    "휴대폰이 배터리를 아끼려고 앱을 멈췄어요. 눌러서 다시 켜세요.\n" +
                        "자주 꺼지면 앱 첫 화면의 '저절로 꺼지지 않게' 안내를 따라 해 주세요."
                )
            )
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setTimeoutAfter(30 * 60_000L)
            .setContentIntent(open)
            .addAction(0, "다시 켜기", open)
            .build()
        try {
            nm.notify(ID_RESTART, n)
        } catch (_: SecurityException) {
        }
    }

    fun cancelBoarding(ctx: Context) {
        ctx.getSystemService(NotificationManager::class.java)?.cancel(ID_BOARDING)
    }
}
