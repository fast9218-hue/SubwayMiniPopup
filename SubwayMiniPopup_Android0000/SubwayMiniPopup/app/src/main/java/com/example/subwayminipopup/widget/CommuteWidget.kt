package com.example.subwayminipopup.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.example.subwayminipopup.MainActivity
import com.example.subwayminipopup.R
import com.example.subwayminipopup.bus.BusRide
import com.example.subwayminipopup.data.AppPrefs
import com.example.subwayminipopup.data.SubwayRouteState

/**
 * 바탕화면 위젯: 🏢 출근 / 🏠 퇴근 / 끄기.
 * 버튼은 앱 화면을 잠깐 거쳐서 켭니다 (위치를 쓰는 안내는 앱 화면에서 시작해야 해서).
 * 전광판이 켜져 있으면 지금 역·목적지를 윗줄에 보여줍니다.
 */
class CommuteWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        update(context, lastStatus)
    }

    companion object {
        @Volatile
        private var lastStatus: String? = null

        /** 전광판 상태 → 위젯 윗줄 (바뀔 때만 다시 그림) */
        fun pushState(context: Context, s: SubwayRouteState?, running: Boolean) {
            val text = if (!running) null else statusText(s)
            if (text == lastStatus) return
            lastStatus = text
            update(context, text)
        }

        fun refresh(context: Context) = update(context, lastStatus)

        private fun statusText(s: SubwayRouteState?): String {
            val cur = s?.currentStation?.name ?: return "🚇 켜짐 · 위치 찾는 중"
            val dest = s.destinationName
            val icon = if (s.isBus) "🚌${s.shortLine}" else "🚇"
            return when {
                s.isBus && s.busWaiting -> "$icon $cur 에서 기다리는 중"
                dest == null -> "$icon 지금 $cur"
                s.remainingStops == null -> "$icon $cur → 🎯 $dest"
                else -> "$icon $cur → 🎯 $dest ${s.remainingStops}${s.stopUnit}" + (s.etaText?.let { " · $it 도착" } ?: "")
            }
        }

        private fun update(context: Context, status: String?) {
            val mgr = AppWidgetManager.getInstance(context) ?: return
            val ids = runCatching { mgr.getAppWidgetIds(ComponentName(context, CommuteWidget::class.java)) }.getOrNull()
            if (ids == null || ids.isEmpty()) return
            val prefs = AppPrefs(context)
            val home = prefs.homeStation
            val work = prefs.workStation
            // 내가 정한 길 > 버스 > 지하철 순
            val busWork = com.example.subwayminipopup.ui.TripStore.commute(prefs, true)?.let { "🧭${it.name}" }
                ?: BusRide.fromJsonString(prefs.busCommuteWork)?.let { "🚌${it.route.name} ${it.alight.name}" }
            val busHome = com.example.subwayminipopup.ui.TripStore.commute(prefs, false)?.let { "🧭${it.name}" }
                ?: BusRide.fromJsonString(prefs.busCommuteHome)?.let { "🚌${it.route.name} ${it.alight.name}" }
            val v = RemoteViews(context.packageName, R.layout.widget_commute)
            v.setTextViewText(
                R.id.widget_status,
                status ?: if ((home == null || work == null) && busWork == null && busHome == null) "누르면 앱에서 집·회사 역을 정해요" else "출근·퇴근을 누르면 바로 켜져요",
            )
            v.setTextViewText(R.id.widget_work, "🏢 출근" + (busWork?.let { "\n$it" } ?: work?.let { "\n$it" } ?: ""))
            v.setTextViewText(R.id.widget_home, "🏠 퇴근" + (busHome?.let { "\n$it" } ?: home?.let { "\n$it" } ?: ""))
            v.setOnClickPendingIntent(R.id.widget_work, activity(context, MainActivity.ACTION_QUICK_WORK, 11))
            v.setOnClickPendingIntent(R.id.widget_home, activity(context, MainActivity.ACTION_QUICK_HOME, 12))
            v.setOnClickPendingIntent(R.id.widget_stop, activity(context, MainActivity.ACTION_QUICK_STOP, 13))
            v.setOnClickPendingIntent(R.id.widget_status, activity(context, Intent.ACTION_MAIN, 14))
            runCatching { mgr.updateAppWidget(ids, v) }
        }

        private fun activity(context: Context, action: String, code: Int): PendingIntent =
            PendingIntent.getActivity(
                context, code,
                Intent(context, MainActivity::class.java).setAction(action)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
    }
}
