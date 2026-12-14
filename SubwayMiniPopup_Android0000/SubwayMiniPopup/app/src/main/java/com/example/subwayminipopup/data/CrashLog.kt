package com.example.subwayminipopup.data

import android.content.Context
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 앱이 오류로 멈추면 마지막 오류 내용을 저장해 두었다가 첫 화면에 보여줌.
 * (전광판이 '저절로 사라지는' 원인이 오류인지, 휴대폰이 꺼 버린 것인지 구분하려고)
 */
object CrashLog {
    private const val PREF = "crash_log"
    private const val KEY = "last"

    @Volatile
    private var installed = false

    fun install(ctx: Context) {
        if (installed) return
        installed = true
        val app = ctx.applicationContext
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val sw = StringWriter()
                e.printStackTrace(PrintWriter(sw))
                val ver = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull() ?: "?"
                val time = SimpleDateFormat("MM-dd HH:mm", Locale.KOREA).format(Date())
                val text = "$time · 버전 $ver · ${t.name}\n$sw"
                // 앱이 곧 꺼지니 바로 저장(commit)
                app.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY, text.take(6_000)).commit()
            }
            prev?.uncaughtException(t, e)
        }
    }

    fun last(ctx: Context): String? =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY, null)?.takeIf { it.isNotBlank() }

    fun clear(ctx: Context) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().remove(KEY).apply()
    }
}
