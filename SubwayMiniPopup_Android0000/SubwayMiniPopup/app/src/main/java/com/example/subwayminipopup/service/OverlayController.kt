package com.example.subwayminipopup.service

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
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
import com.example.subwayminipopup.data.StationRepository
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

    private val rootBg = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, BG_COLORS)
    private val badgeBg = GradientDrawable()
    private val currentBg = GradientDrawable()
    private val destBg = GradientDrawable()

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
    private lateinit var rail: RailView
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
        rootBg.cornerRadius = dp(24f)
        rootBg.setStroke(dp(1f).toInt(), Color.parseColor("#1FFFFFFF"))

        // ── 1행: 호선 배지 · 상태 점 · 방향 · 버튼들
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        tvBadge = text(14f, Color.WHITE, bold = true).apply {
            background = badgeBg
            contentDescription = "호선 선택"
            setOnClickListener { togglePicker() }
        }
        badgeBg.cornerRadius = dp(20f)
        tvDot = text(10f, GREEN).apply { this.text = "●" }
        tvDirection = text(14f, Color.parseColor("#CBD5E1")).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        btnTts = button("🔇", "음성 안내 켜기/끄기") { listener.onToggleTts() }
        btnReverse = button("⇄", "진행 방향 바꾸기") { listener.onReverse() }
        btnCollapse = button("—", "접기/펼치기") { setCollapsed(!collapsed) }
        btnClose = button("✕", "전광판 닫기 (안내는 계속)") { listener.onClose() }
        header.addView(tvBadge)
        header.addView(tvDot, lp(marginStart = 8))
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
        val chips = listOf(AppPrefs.AUTO to ("자동" to "#3A4660")) +
            families.map { it.key to (it.label to it.colorHex) }
        for ((key, pair) in chips) {
            val (label, color) = pair
            val chip = text(14f, Color.WHITE, bold = true).apply {
                this.text = label
                val bg = GradientDrawable().apply {
                    cornerRadius = dp(18f)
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
        tvPrev = text(14f, Color.parseColor("#7C8798")).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        val arrow1 = text(16f, Color.parseColor("#475569")).apply { this.text = "›" }
        tvCurrent = text(22f, Color.WHITE, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            background = currentBg
        }
        currentBg.cornerRadius = dp(12f)
        currentBg.setColor(Color.parseColor("#243044"))
        currentBg.setStroke(dp(1.5f).toInt(), Color.parseColor("#40FFFFFF"))
        val arrow2 = text(16f, Color.parseColor("#38BDF8"), bold = true).apply { this.text = "›" }
        tvNext = text(16f, Color.parseColor("#7DD3FC"), bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        stationRow.addView(tvPrev, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.9f))
        stationRow.addView(arrow1, lp(marginStart = 3, marginEnd = 3))
        stationRow.addView(tvCurrent, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.5f))
        stationRow.addView(arrow2, lp(marginStart = 3, marginEnd = 3))
        stationRow.addView(tvNext, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.1f))
        tvPrev.gravity = Gravity.END
        tvCurrent.gravity = Gravity.CENTER
        r.addView(stationRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(11f).toInt()
        })

        // ── 진행 선: 노선 색으로 채워지고 흰 점이 지금 위치
        rail = RailView(context)
        r.addView(rail, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(14f).toInt()).apply {
            topMargin = dp(9f).toInt()
        })

        // ── 목적지 / 환승 / 상태
        tvDest = text(16f, Color.WHITE, bold = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        destBg.cornerRadius = dp(12f)
        tvTransfer = text(14f, Color.parseColor("#7DD3FC")).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        tvStatus = text(13f, Color.parseColor("#94A3B8")).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        r.addView(tvDest, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8f).toInt()
        })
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

    /** 화면에 실제로 붙어 있는지 (휴대폰이 팝업 창을 떼어 버린 경우 false) */
    val isAttached: Boolean get() = root?.isAttachedToWindow == true

    fun setVisible(visible: Boolean) {
        val r = root ?: return
        val v = if (visible) View.VISIBLE else View.GONE
        if (r.visibility != v) r.visibility = v
    }

    /** 숨었거나 화면 가장자리에 걸린 팝업을 다시 보이게. [expand]면 접힌 것도 펼침 */
    fun reveal(expand: Boolean) {
        val r = root ?: return
        r.visibility = View.VISIBLE
        if (expand && collapsed) setCollapsed(false)
        clampPosition()
        runCatching { wm.updateViewLayout(r, params) }
    }

    /** 투명도·글자 크기 적용 (설정 화면에서 바꾸면 즉시 반영) */
    fun applyStyle(addNow: Boolean = true) {
        val r = root ?: return
        scale = prefs.popupScale
        r.alpha = prefs.popupAlpha / 100f
        for ((tv, sp) in baseSp) tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp * scale)
        // 역 이름이 길면 '…'로 자르지 않고 칸에 맞게 글씨를 줄임 (예: 신대방삼거리, 동대문역사문화공원)
        val spPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 1f, context.resources.displayMetrics)
        for (tv in listOf(tvPrev, tvCurrent, tvNext)) {
            val maxPx = ((baseSp[tv] ?: 15f) * scale * spPx).toInt()
            val minPx = (maxPx * 0.55f).toInt().coerceAtLeast(1)
            if (maxPx > minPx) {
                runCatching { tv.setAutoSizeTextTypeUniformWithConfiguration(minPx, maxPx, 1, TypedValue.COMPLEX_UNIT_PX) }
            }
        }
        val pad = dp(14f * scale.coerceAtMost(1.4f)).toInt()
        r.setPadding(pad, (pad * 0.85f).toInt(), pad, (pad * 0.9f).toInt())
        val side = dp(32f * scale).toInt()
        for (b in squareButtons) {
            b.layoutParams = LinearLayout.LayoutParams(side, side).apply { marginStart = dp(5f * scale.coerceAtMost(1.4f)).toInt() }
        }
        val chipPadH = dp(9f * scale).toInt()
        val chipPadV = dp(3f * scale).toInt()
        tvBadge.setPadding(chipPadH, chipPadV, chipPadH, chipPadV)
        tvCurrent.setPadding(dp(8f * scale).toInt(), dp(5f * scale).toInt(), dp(8f * scale).toInt(), dp(5f * scale).toInt())
        (rail.layoutParams as? LinearLayout.LayoutParams)?.height = dp(14f * scale.coerceAtMost(1.6f)).toInt()
        applyHeaderStyle()
        updateWidth()
        if (addNow) {
            clampPosition()
            runCatching { wm.updateViewLayout(r, params) }
        }
    }

    private fun updateWidth() {
        val screenW = context.resources.displayMetrics.widthPixels
        if (collapsed && collapsedWidthPx > 0) {
            params.width = collapsedWidthPx.coerceAtMost(screenW - dp(12f).toInt())
            return
        }
        val base = if (collapsed) 240f else 300f
        val target = (dp(base) * scale).toInt().coerceAtMost(screenW - dp(12f).toInt())
        params.width = target
    }

    /** 접은 창 폭: 글자에 맞춰 넓힘 */
    private var collapsedWidthPx = 0

    /**
     * 접은 창 1행 "현재역 › 다음역"을 자르지 않고 다 보여줌.
     * 한 줄에 들어가면 창을 그만큼 넓히고, 화면 폭을 넘으면 두 줄(현재역 / › 다음역)로 나눔.
     */
    private fun fitCollapsedHeader(cur: String, next: String) {
        val r = root ?: return
        val screenW = context.resources.displayMetrics.widthPixels
        val maxW = screenW - dp(12f).toInt()
        val minW = (dp(200f) * scale).toInt().coerceAtMost(maxW)
        val side = dp(32f * scale).toInt() + dp(5f * scale.coerceAtMost(1.4f)).toInt()
        val badgeW = tvBadge.paint.measureText(tvBadge.text.toString()) + tvBadge.paddingLeft + tvBadge.paddingRight
        val fixed = r.paddingLeft + r.paddingRight + badgeW + dp(4f) + side * 2 + dp(10f)
        val paint = tvDirection.paint
        val one = if (next.isEmpty()) cur else "$cur › $next"
        val oneW = paint.measureText(one)
        val width: Float
        if (next.isEmpty() || fixed + oneW <= maxW) {
            tvDirection.maxLines = 1
            tvDirection.text = one
            width = fixed + oneW
        } else {
            val second = "› $next"
            tvDirection.maxLines = 2
            tvDirection.text = "$cur\n$second"
            width = fixed + maxOf(paint.measureText(cur), paint.measureText(second))
        }
        collapsedWidthPx = width.toInt().coerceIn(minW, maxW)
    }

    // ───────────────────────── 표시 ─────────────────────────

    fun render(s: SubwayRouteState, ttsOn: Boolean) {
        lastState = s
        lastTtsOn = ttsOn
        if (root == null) return
        val lineColor = parseColor(s.lineColorHex, Color.parseColor("#475569"))

        val badgeName = when {
            s.isBus -> "🚌 ${s.shortLine}"
            s.shortLine.isEmpty() -> "자동"
            collapsed -> StationRepository.familyShortLabel(s.shortLine)
            else -> s.shortLine
        }
        tvBadge.text = badgeName + when {
            s.isBus -> ""
            s.isLocked -> " 🔒"
            collapsed -> ""
            else -> " ▾"
        }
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
        val curName = cur?.name ?: if (s.isOutOfRange) (if (s.isBus) "노선 밖" else "역 밖") else "탐색 중"
        val nextName = s.nextStation?.name ?: when {
            cur == null -> ""
            s.directionLabel.contains("확인") -> "?"
            else -> "종점"
        }
        if (collapsed) {
            applyHeaderStyle()
            fitCollapsedHeader(curName, nextName)
            val before = params.width
            updateWidth()
            if (params.width != before) {
                clampPosition()
                root?.let { v -> runCatching { wm.updateViewLayout(v, params) } }
            }
        } else {
            tvDirection.maxLines = 1
            tvDirection.text = s.directionLabel + if (s.directionGuessed) " (추정)" else ""
        }

        tvPrev.text = s.prevStation?.name ?: "출발"
        tvCurrent.text = curName
        tvNext.text = nextName
        val pillColor = if (s.isPreviewMode) BLUE else lineColor
        currentBg.setStroke(dp(1.5f).toInt(), pillColor)
        currentBg.setColor(withAlpha(pillColor, 0x3A))

        val p = if (s.isPreviewMode) 0 else s.progressPercent
        rail.set(p / 100f, lineColor)

        // 목적지 줄
        val dest = s.destinationName
        val alertColor = alertColor(s.alertLevel)
        if (dest != null && !s.isPreviewMode) {
            tvDest.visibility = View.VISIBLE
            tvDest.text = if (collapsed && s.alertLevel == DestinationAlertLevel.NONE && s.remainingStops != null) {
                "🎯 $dest ${s.remainingStops}${s.stopUnit}" +
                    (s.etaText?.let { " · $it 도착" } ?: "") +
                    if (s.isEstimated) " (추정)" else ""
            } else if (s.alertLevel == DestinationAlertLevel.NONE && s.remainingStops != null) {
                "🎯 ${dest}까지 ${s.remainingStops}${s.stopUnit}" +
                    (s.remainingMinutes?.let { " · ${it}분" } ?: "") +
                    (s.etaText?.let { " · $it" } ?: "") +
                    if (s.isEstimated) " (추정)" else ""
            } else s.statusMessage
            tvDest.setTextColor(alertColor ?: Color.WHITE)
            if (alertColor != null) {
                destBg.setColor(withAlpha(alertColor, 0x2E))
                tvDest.background = destBg
                val h = dp(11f * scale.coerceAtMost(1.4f)).toInt()
                val v = dp(8f * scale.coerceAtMost(1.4f)).toInt()
                tvDest.setPadding(h, v, h, v)
            } else {
                tvDest.background = null
                tvDest.setPadding(0, 0, 0, 0)
            }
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
        } else if (dest != null && !s.isPreviewMode && s.quickExit != null) {
            // 목적지가 가까우면 빠른 하차 문
            tvTransfer.visibility = View.VISIBLE
            tvTransfer.text = "🚪 빠른 하차  " + s.quickExit.replace("\n", "  ")
        } else {
            tvTransfer.visibility = View.GONE
        }

        // 상태 줄 (목적지 줄과 겹치지 않을 때만)
        val statusText = when {
            s.isPreviewMode -> s.statusMessage
            s.isBus -> if (s.alertLevel == DestinationAlertLevel.NONE || dest == null) s.statusMessage else ""
            s.isOutOfRange -> s.statusMessage
            dest == null -> s.statusMessage
            s.lastTrainNote != null -> s.lastTrainNote
            s.isMotionCounted -> "🧭 지하 구간 · 정차 횟수로 위치를 세는 중"
            s.isSignalWeak && !s.isEstimated -> "📡 지하 구간 · 신호 약함"
            s.isEstimated -> "📡 신호 끊김 · 시간 기준 추정 위치"
            else -> ""
        }
        tvStatus.text = statusText
        tvStatus.setTextColor(
            when {
                s.isPreviewMode -> Color.parseColor("#93C5FD")
                s.lastTrainNote != null && s.lastTrainUrgent -> Color.parseColor("#FCA5A5")
                s.lastTrainNote != null -> Color.parseColor("#FCD34D")
                else -> Color.parseColor("#94A3B8")
            }
        )
        tvStatus.visibility = if (statusText.isEmpty()) View.GONE else View.VISIBLE

        applyCollapsedVisibility()
        if (System.currentTimeMillis() > flashUntil) rootBg.colors = BG_COLORS
    }

    /** 알림 순간 배경을 깜빡여 눈에 띄게 */
    fun flash(level: DestinationAlertLevel) {
        val color = alertColor(level) ?: return
        val r = root ?: return
        val dim = Color.argb(0xF2, Color.red(color) / 3, Color.green(color) / 3, Color.blue(color) / 3)
        flashUntil = System.currentTimeMillis() + 2600
        handler.removeCallbacksAndMessages(FLASH_TOKEN)
        for (i in 0 until 6) {
            handler.postAtTime({ if (i % 2 == 0) rootBg.setColor(dim) else rootBg.colors = BG_COLORS; r.invalidate() }, FLASH_TOKEN,
                android.os.SystemClock.uptimeMillis() + i * 420L)
        }
        handler.postAtTime({ rootBg.colors = BG_COLORS; r.invalidate() }, FLASH_TOKEN, android.os.SystemClock.uptimeMillis() + 2600L)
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

    /**
     * 최소창: 1행 "현재역 › 다음역", 2행 진행 막대, 3행 목적지 도착 줄(목적지가 있을 때)
     * 펼친 창: 전체 표시
     */
    private fun applyCollapsedVisibility() {
        val full = !collapsed
        stationRow.visibility = if (full) View.VISIBLE else View.GONE
        rail.visibility = View.VISIBLE
        btnTts.visibility = if (full) View.VISIBLE else View.GONE
        btnReverse.visibility = if (full) View.VISIBLE else View.GONE
        tvDot.visibility = if (full) View.VISIBLE else View.GONE
        if (!full) {
            tvTransfer.visibility = View.GONE
            tvStatus.visibility = View.GONE
        }
        applyHeaderStyle()
    }

    /** 최소창에서는 1행 역 이름을 크고 굵게 */
    private fun applyHeaderStyle() {
        if (collapsed) {
            tvDirection.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f * scale)
            tvDirection.typeface = Typeface.DEFAULT_BOLD
            tvDirection.setTextColor(Color.WHITE)
        } else {
            tvDirection.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f * scale)
            tvDirection.typeface = Typeface.DEFAULT
            tvDirection.setTextColor(Color.parseColor("#CBD5E1"))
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
        text(15f, Color.parseColor("#CBD5E1"), bold = true).apply {
            text = label
            gravity = Gravity.CENTER
            contentDescription = desc
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#17FFFFFF"))
            }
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

    private fun withAlpha(color: Int, alpha: Int): Int = (color and 0x00FFFFFF) or (alpha shl 24)

    /** 진행 선: 회색 선 위로 노선 색이 차오르고, 흰 점(노선 색 테두리)이 지금 위치 */
    private inner class RailView(ctx: Context) : View(ctx) {
        private var progress = 0f
        private var color = Color.parseColor("#475569")
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        fun set(p: Float, c: Int) {
            val np = p.coerceIn(0f, 1f)
            if (np != progress || c != color) {
                progress = np
                color = c
                invalidate()
            }
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val y = h / 2
            val r = h / 2
            val x0 = r
            val x1 = w - r
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeWidth = h * 0.3f
            paint.color = TRACK
            canvas.drawLine(x0, y, x1, y, paint)
            val px = x0 + (x1 - x0) * progress
            paint.color = color
            if (px > x0) canvas.drawLine(x0, y, px, y, paint)
            paint.style = Paint.Style.FILL
            paint.color = withAlpha(color, 0x73)
            canvas.drawCircle(px, y, r, paint)
            paint.color = Color.WHITE
            canvas.drawCircle(px, y, r * 0.55f, paint)
        }
    }

    private fun parseColor(hex: String, fallback: Int): Int = try {
        Color.parseColor(hex)
    } catch (_: IllegalArgumentException) {
        fallback
    }

    companion object {
        private val BG_COLORS = intArrayOf(Color.parseColor("#F5161E33"), Color.parseColor("#F50C1220"))
        private val TRACK = Color.parseColor("#2A3550")
        private val GREEN = Color.parseColor("#4ADE80")
        private val AMBER = Color.parseColor("#FBBF24")
        private val BLUE = Color.parseColor("#60A5FA")
        private val PURPLE = Color.parseColor("#C084FC")
        private val FLASH_TOKEN = Any()
    }
}
