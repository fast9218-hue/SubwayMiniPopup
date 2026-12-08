package com.example.subwayminipopup.service

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import com.example.subwayminipopup.data.AppPrefs
import com.example.subwayminipopup.data.DestinationAlertLevel
import com.example.subwayminipopup.data.LineFamily
import com.example.subwayminipopup.data.SubwayRouteState
import kotlin.math.abs

/**
 * 다른 앱 위에 떠 있는 미니 전광판.
 * XML 대신 코드로 만들어서 '글자 크기' 설정 하나로 모든 글자·버튼·폭이 함께 커집니다.
 *
 * 조작: 끌어서 이동 · 역 이름 줄을 좌우로 밀면 앞/뒤 역 미리보기 · 호선 배지를 누르면 호선 선택
 *       — 버튼으로 접기(작은 알약 모양) · 접힌 상태에서 누르면 펼치기
 */
@SuppressLint("ClickableViewAccessibility", "SetTextI18n")
class OverlayController(
    private val context: Context,
    private val prefs: AppPrefs,
    private val families: List<LineFamily>,
    private val listener: Listener,
) {
    interface Listener {
        fun onPickLine(key: String)
        fun onReverse()
        fun onClose()
        fun onToggleTts()
        fun onPreview(offset: Int)
        fun onPreviewReset()
    }

    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val density = context.resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private var root: LinearLayout? = null
    private lateinit var params: WindowManager.LayoutParams
    private var scale = 1f
    private val baseSp = HashMap<TextView, Float>()
    private val squareButtons = ArrayList<TextView>()

    private val rootBg = GradientDrawable()
    private val badgeBg = GradientDrawable()
    private val currentBg = GradientDrawable()
    private val trackBg = GradientDrawable()
    private val fillBg = GradientDrawable()

    private lateinit var tvBadge: TextView
    private lateinit var tvDot: TextView
    private lateinit var tvDirection: TextView
    private lateinit var btnTts: TextView
    private lateinit var btnReverse: TextView
    private lateinit var btnCollapse: TextView
    private lateinit var btnClose: TextView
    private lateinit var pickerScroll: HorizontalScrollView
    private lateinit var stationRow: LinearLayout
    private lateinit var tvPrev: TextView
    private lateinit var tvCurrent: TextView
    private lateinit var tvNext: TextView
    private lateinit var progressRow: LinearLayout
    private lateinit var progressFill: View
    private lateinit var progressRest: View
    private lateinit var tvDest: TextView
    private lateinit var tvTransfer: TextView
    private lateinit var tvStatus: TextView

    private var collapsed = prefs.popupCollapsed
    private var pickerOpen = false
    private var lastState: SubwayRouteState? = null
    private var lastTtsOn = false
    private var flashUntil = 0L

    val isShown: Boolean get() = root != null

    // ───────────────────────── 생성 ─────────────────────────

    fun show() {
        if (root != null) return
        val r = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = rootBg
            elevation = dp(14f)
        }
        rootBg.cornerRadius = dp(22f)
        rootBg.setColor(BG)
        rootBg.setStroke(dp(1f).toInt(), Color.parseColor("#33FFFFFF"))

        // ── 1행: 호선 배지 · 상태 점 · 방향 · 버튼들
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        tvBadge = text(13f, Color.WHITE, bold = true).apply {
            background = badgeBg
            contentDescription = "호선 선택"
            setOnClickListener { togglePicker() }
        }
        badgeBg.cornerRadius = dp(20f)
        tvDot = text(11f, GREEN).apply { this.text = "●" }
        tvDirection = text(13f, Color.parseColor("#CBD5E1")).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        btnTts = button("🔇", "음성 안내 켜기/끄기") { listener.onToggleTts() }
        btnReverse = button("⇄", "진행 방향 바꾸기") { listener.onReverse() }
        btnCollapse = button("—", "접기/펼치기") { setCollapsed(!collapsed) }
        btnClose = button("✕", "전광판 끄기") { listener.onClose() }
        header.addView(tvBadge)
        header.addView(tvDot, lp(marginStart = 6))
        header.addView(tvDirection, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(4f).toInt()
        })
        header.addView(btnTts)
        header.addView(btnReverse)
        header.addView(btnCollapse)
        header.addView(btnClose)
        r.addView(header, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // ── 호선 선택 (평소엔 숨김)
        pickerScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            visibility = View.GONE
        }
        val picker = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val chips = listOf(AppPrefs.AUTO to ("자동" to "#475569")) +
            families.map { it.key to (it.label to it.colorHex) }
        for ((key, pair) in chips) {
            val (label, color) = pair
            val chip = text(14f, Color.WHITE, bold = true).apply {
                this.text = label
                val bg = GradientDrawable().apply {
                    cornerRadius = dp(16f)
                    setColor(Color.parseColor(color))
                }
                background = bg
                setPadding(dp(12f).toInt(), dp(6f).toInt(), dp(12f).toInt(), dp(6f).toInt())
                setOnClickListener {
                    listener.onPickLine(key)
                    togglePicker(false)
                }
            }
            picker.addView(chip, lp(marginEnd = 6))
        }
        pickerScroll.addView(picker)
        r.addView(pickerScroll, lp(marginTop = 8))

        // ── 2행: 이전역 › [현재역] › 다음역
        stationRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        tvPrev = text(13f, Color.parseColor("#7C8798")).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        val arrow1 = text(16f, Color.parseColor("#475569")).apply { this.text = "›" }
        tvCurrent = text(20f, Color.WHITE, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            background = currentBg
        }
        currentBg.cornerRadius = dp(10f)
        currentBg.setColor(Color.parseColor("#243044"))
        currentBg.setStroke(dp(1.5f).toInt(), Color.parseColor("#40FFFFFF"))
        val arrow2 = text(16f, Color.parseColor("#38BDF8"), bold = true).apply { this.text = "›" }
        tvNext = text(15f, Color.parseColor("#7DD3FC"), bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        stationRow.addView(tvPrev, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.9f))
        stationRow.addView(arrow1, lp(marginStart = 3, marginEnd = 3))
        stationRow.addView(tvCurrent, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.5f))
        stationRow.addView(arrow2, lp(marginStart = 3, marginEnd = 3))
        stationRow.addView(tvNext, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.1f))
        tvPrev.gravity = Gravity.END
        tvCurrent.gravity = Gravity.CENTER
        r.addView(stationRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(9f).toInt()
        })

        // ── 진행 막대
        progressRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            background = trackBg
        }
        trackBg.cornerRadius = dp(4f)
        trackBg.setColor(Color.parseColor("#263042"))
        fillBg.cornerRadius = dp(4f)
        progressFill = View(context).apply { background = fillBg }
        progressRest = View(context)
        progressRow.addView(progressFill, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0f))
        progressRow.addView(progressRest, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 100f))
        r.addView(progressRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(6f).toInt()).apply {
            topMargin = dp(9f).toInt()
        })

        // ── 목적지 / 환승 / 상태
        tvDest = text(15f, Color.WHITE, bold = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        tvTransfer = text(13f, Color.parseColor("#7DD3FC")).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        tvStatus = text(12f, Color.parseColor("#94A3B8")).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        r.addView(tvDest, lp(marginTop = 7))
        r.addView(tvTransfer, lp(marginTop = 3))
        r.addView(tvStatus, lp(marginTop = 3))

        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.popupX
            y = prefs.popupY
        }
        r.setOnTouchListener(DragTouch())
        root = r
        applyStyle(addNow = false)
        wm.addView(r, params)
        setCollapsed(collapsed, persist = false)
        lastState?.let { render(it, lastTtsOn) }
    }

    fun remove() {
        handler.removeCallbacksAndMessages(null)
        root?.let { runCatching { wm.removeView(it) } }
        root = null
    }

    fun setVisible(visible: Boolean) {
        root?.visibility = if (visible) View.VISIBLE else View.GONE
    }

    /** 투명도·글자 크기 적용 (설정 화면에서 바꾸면 즉시 반영) */
    fun applyStyle(addNow: Boolean = true) {
        val r = root ?: return
        scale = prefs.popupScale
        r.alpha = prefs.popupAlpha / 100f
        for ((tv, sp) in baseSp) tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp * scale)
        val pad = dp(13f * scale.coerceAtMost(1.4f)).toInt()
        r.setPadding(pad, (pad * 0.75f).toInt(), pad, (pad * 0.75f).toInt())
        val side = dp(32f * scale).toInt()
        for (b in squareButtons) {
            b.layoutParams = LinearLayout.LayoutParams(side, side)
        }
        val chipPadH = dp(9f * scale).toInt()
        val chipPadV = dp(3f * scale).toInt()
        tvBadge.setPadding(chipPadH, chipPadV, chipPadH, chipPadV)
        tvCurrent.setPadding(dp(8f * scale).toInt(), dp(4f * scale).toInt(), dp(8f * scale).toInt(), dp(4f * scale).toInt())
        (progressRow.layoutParams as? LinearLayout.LayoutParams)?.height = dp(6f * scale.coerceAtMost(1.5f)).toInt()
        updateWidth()
        if (addNow) {
            clampPosition()
            runCatching { wm.updateViewLayout(r, params) }
        }
    }

    private fun updateWidth() {
        val screenW = context.resources.displayMetrics.widthPixels
        val target = if (collapsed) LinearLayout.LayoutParams.WRAP_CONTENT
        else (dp(300f) * scale).toInt().coerceAtMost(screenW - dp(12f).toInt())
        params.width = target
    }

    // ───────────────────────── 표시 ─────────────────────────

    fun render(s: SubwayRouteState, ttsOn: Boolean) {
        lastState = s
        lastTtsOn = ttsOn
        if (root == null) return
        val lineColor = parseColor(s.lineColorHex, Color.parseColor("#475569"))

        tvBadge.text = (if (s.shortLine.isEmpty()) "자동" else s.shortLine) + if (s.isLocked) " 🔒" else " ▾"
        badgeBg.setColor(lineColor)
        tvDot.setTextColor(
            when {
                s.isPreviewMode -> BLUE
                s.isEstimated -> PURPLE
                s.isSignalWeak || s.isOutOfRange -> AMBER
                else -> GREEN
            }
        )
        btnTts.text = if (ttsOn) "🔊" else "🔇"

        val cur = s.currentStation
        val remainText = s.remainingStops?.let { if (it > 0) " ›${it}역" else " 도착" } ?: ""
        tvDirection.text = if (collapsed) {
            (cur?.cleanName ?: "탐색 중") + (s.destinationName?.let { " → $it$remainText" } ?: "")
        } else {
            s.directionLabel + if (s.directionGuessed) " (추정)" else ""
        }

        tvPrev.text = s.prevStation?.name ?: "출발"
        tvCurrent.text = cur?.name ?: if (s.isOutOfRange) "역 밖" else "탐색 중"
        tvNext.text = s.nextStation?.name ?: when {
            cur == null -> ""
            s.directionLabel.contains("확인") -> "?"
            else -> "종점"
        }
        currentBg.setStroke(dp(1.5f).toInt(), if (s.isPreviewMode) BLUE else lineColor)

        val p = if (s.isPreviewMode) 0 else s.progressPercent
        (progressFill.layoutParams as LinearLayout.LayoutParams).weight = p.toFloat()
        (progressRest.layoutParams as LinearLayout.LayoutParams).weight = (100 - p).toFloat()
        fillBg.setColor(lineColor)
        progressRow.requestLayout()

        // 목적지 줄
        val dest = s.destinationName
        val alertColor = alertColor(s.alertLevel)
        if (dest != null && !s.isPreviewMode) {
            tvDest.visibility = View.VISIBLE
            tvDest.text = if (s.alertLevel == DestinationAlertLevel.NONE && s.remainingStops != null) {
                "🎯 ${dest}까지 ${s.remainingStops}역" +
                    (s.remainingMinutes?.let { " · ${it}분" } ?: "") +
                    (s.etaText?.let { " · $it" } ?: "") +
                    if (s.isEstimated) " (추정)" else ""
            } else s.statusMessage
            tvDest.setTextColor(alertColor ?: Color.WHITE)
        } else {
            tvDest.visibility = View.GONE
        }

        // 환승 줄
        val showTransfer = dest != null && !s.isPreviewMode && s.nextTransferStation != null &&
            s.alertLevel != DestinationAlertLevel.AT_TRANSFER
        if (showTransfer) {
            tvTransfer.visibility = View.VISIBLE
            val stops = s.stopsToTransfer ?: 0
            tvTransfer.text = "🔁 " + (if (stops > 0) "${stops}역 후 " else "") +
                "${s.nextTransferStation} → ${s.nextTransferLine ?: ""}" +
                (s.nextTransferBound?.let { " $it" } ?: "") +
                (s.fastTransferDoor?.let { "  🚪$it" } ?: "")
        } else if (s.alertLevel == DestinationAlertLevel.AT_TRANSFER && s.fastTransferDoor != null) {
            tvTransfer.visibility = View.VISIBLE
            tvTransfer.text = "🚪 빠른환승 ${s.fastTransferDoor}"
        } else {
            tvTransfer.visibility = View.GONE
        }

        // 상태 줄 (목적지 줄과 겹치지 않을 때만)
        val statusText = when {
            s.isPreviewMode -> s.statusMessage
            s.isOutOfRange -> s.statusMessage
            dest == null -> s.statusMessage
            s.isSignalWeak && !s.isEstimated -> "📡 지하 구간 · 신호 약함"
            s.isEstimated -> "📡 신호 끊김 · 시간 기준 추정 위치"
            else -> ""
        }
        tvStatus.text = statusText
        tvStatus.setTextColor(if (s.isPreviewMode) Color.parseColor("#93C5FD") else Color.parseColor("#94A3B8"))
        tvStatus.visibility = if (statusText.isEmpty()) View.GONE else View.VISIBLE

        applyCollapsedVisibility()
        if (System.currentTimeMillis() > flashUntil) rootBg.setColor(BG)
    }

    /** 알림 순간 배경을 깜빡여 눈에 띄게 */
    fun flash(level: DestinationAlertLevel) {
        val color = alertColor(level) ?: return
        val r = root ?: return
        if (collapsed) setCollapsed(false)
        val dim = Color.argb(0xF2, Color.red(color) / 3, Color.green(color) / 3, Color.blue(color) / 3)
        flashUntil = System.currentTimeMillis() + 2600
        handler.removeCallbacksAndMessages(FLASH_TOKEN)
        for (i in 0 until 6) {
            handler.postAtTime({ rootBg.setColor(if (i % 2 == 0) dim else BG); r.invalidate() }, FLASH_TOKEN,
                android.os.SystemClock.uptimeMillis() + i * 420L)
        }
        handler.postAtTime({ rootBg.setColor(BG); r.invalidate() }, FLASH_TOKEN, android.os.SystemClock.uptimeMillis() + 2600L)
    }

    private fun alertColor(level: DestinationAlertLevel): Int? = when (level) {
        DestinationAlertLevel.APPROACHING, DestinationAlertLevel.APPROACHING_TRANSFER -> AMBER
        DestinationAlertLevel.AT_TRANSFER -> Color.parseColor("#38BDF8")
        DestinationAlertLevel.ARRIVED -> GREEN
        DestinationAlertLevel.PASSED, DestinationAlertLevel.WRONG_DIRECTION -> Color.parseColor("#F87171")
        DestinationAlertLevel.NONE -> null
    }

    private fun setCollapsed(value: Boolean, persist: Boolean = true) {
        collapsed = value
        if (persist) prefs.popupCollapsed = value
        btnCollapse.text = if (collapsed) "+" else "—"
        if (collapsed) togglePicker(false)
        updateWidth()
        lastState?.let { render(it, lastTtsOn) } ?: applyCollapsedVisibility()
        root?.let { r ->
            clampPosition()
            runCatching { wm.updateViewLayout(r, params) }
        }
    }

    private fun applyCollapsedVisibility() {
        val full = !collapsed
        stationRow.visibility = if (full) View.VISIBLE else View.GONE
        progressRow.visibility = if (full) View.VISIBLE else View.GONE
        btnTts.visibility = if (full) View.VISIBLE else View.GONE
        btnReverse.visibility = if (full) View.VISIBLE else View.GONE
        tvDot.visibility = if (full) View.VISIBLE else View.GONE
        if (!full) {
            tvDest.visibility = View.GONE
            tvTransfer.visibility = View.GONE
            tvStatus.visibility = View.GONE
        }
    }

    private fun togglePicker(open: Boolean = !pickerOpen) {
        pickerOpen = open && !collapsed
        pickerScroll.visibility = if (pickerOpen) View.VISIBLE else View.GONE
    }

    // ───────────────────────── 터치: 이동 / 미리보기 ─────────────────────────

    private inner class DragTouch : View.OnTouchListener {
        private var downRawX = 0f
        private var downRawY = 0f
        private var startX = 0
        private var startY = 0
        private var mode = 0 // 0 미정, 1 이동, 2 미리보기 스와이프
        private var inStationRow = false

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = e.rawX; downRawY = e.rawY
                    startX = params.x; startY = params.y
                    mode = 0
                    inStationRow = !collapsed && e.y >= stationRow.top && e.y <= stationRow.bottom
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downRawX
                    val dy = e.rawY - downRawY
                    if (mode == 0 && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        mode = if (inStationRow && abs(dx) > abs(dy)) 2 else 1
                    }
                    if (mode == 1) {
                        params.x = startX + dx.toInt()
                        params.y = startY + dy.toInt()
                        runCatching { wm.updateViewLayout(v, params) }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    val dx = e.rawX - downRawX
                    when (mode) {
                        1 -> {
                            clampPosition()
                            runCatching { wm.updateViewLayout(v, params) }
                            prefs.popupX = params.x
                            prefs.popupY = params.y
                        }
                        2 -> if (abs(dx) > dp(40f)) listener.onPreview(if (dx < 0) 1 else -1)
                        else -> {
                            if (collapsed) setCollapsed(false)
                            else if (lastState?.isPreviewMode == true) listener.onPreviewReset()
                        }
                    }
                    mode = 0
                }
                MotionEvent.ACTION_CANCEL -> mode = 0
            }
            return true
        }
    }

    private fun clampPosition() {
        val r = root ?: return
        val dm = context.resources.displayMetrics
        val w = if (r.width > 0) r.width else (params.width.takeIf { it > 0 } ?: dp(200f).toInt())
        val h = if (r.height > 0) r.height else dp(120f).toInt()
        params.x = params.x.coerceIn(0, (dm.widthPixels - w).coerceAtLeast(0))
        params.y = params.y.coerceIn(0, (dm.heightPixels - h).coerceAtLeast(0))
    }

    // ───────────────────────── 헬퍼 ─────────────────────────

    private fun text(sp: Float, color: Int, bold: Boolean = false): TextView = TextView(context).apply {
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        includeFontPadding = false
        baseSp[this] = sp
    }

    private fun button(label: String, desc: String, onClick: () -> Unit): TextView =
        text(15f, Color.parseColor("#94A3B8"), bold = true).apply {
            text = label
            gravity = Gravity.CENTER
            contentDescription = desc
            setOnClickListener { onClick() }
            squareButtons.add(this)
        }

    private fun lp(marginStart: Int = 0, marginEnd: Int = 0, marginTop: Int = 0) =
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            this.marginStart = dp(marginStart.toFloat()).toInt()
            this.marginEnd = dp(marginEnd.toFloat()).toInt()
            topMargin = dp(marginTop.toFloat()).toInt()
        }

    private fun dp(v: Float): Float = v * density

    private fun parseColor(hex: String, fallback: Int): Int = try {
        Color.parseColor(hex)
    } catch (_: IllegalArgumentException) {
        fallback
    }

    companion object {
        private val BG = Color.parseColor("#F2101520")
        private val GREEN = Color.parseColor("#4ADE80")
        private val AMBER = Color.parseColor("#FBBF24")
        private val BLUE = Color.parseColor("#60A5FA")
        private val PURPLE = Color.parseColor("#C084FC")
        private val FLASH_TOKEN = Any()
    }
}
