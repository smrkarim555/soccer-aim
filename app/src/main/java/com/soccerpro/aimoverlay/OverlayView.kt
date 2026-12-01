package com.soccerpro.aimoverlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

class OverlayView(context: Context) : View(context) {

    var pitch: RectF = RectF(180f, 120f, 1100f, 620f)
    var mode: String = "aim" // "aim" | "pitch" | "place_ball"
    var passThrough: Boolean = false
    var solverOn: Boolean = true
    var goalRight: Boolean = true
    var pullFar: Boolean = true
    var powerScale: Float = 1.0f

    var strikerPt: PointF? = null
    var hoverPt: PointF? = null
    var dragDist: Float = 0f
    var ballPt: PointF? = null
    var otherDiscs: List<DiscEntity> = emptyList()
    var solutions: List<GoalSolution> = emptyList()
    var solIdx: Int = 0
    var solverMsg: String = ""

    var onRequestScanForTap: ((PointF) -> Unit)? = null
    var onPitchSaved: ((RectF) -> Unit)? = null
    var onStatusUpdate: ((String) -> Unit)? = null

    private var dragOrigin: PointF? = null
    private var dragHandle: String? = null
    private var lastTouchPt: PointF? = null

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 28f
        isFakeBoldText = true
    }

    private fun drawGlowLine(
        canvas: Canvas,
        a: PointF,
        b: PointF,
        color: Int,
        width: Float,
        dashed: Boolean = false
    ) {
        strokePaint.pathEffect = if (dashed) DashPathEffect(floatArrayOf(16f, 12f), 0f) else null
        strokePaint.color = Color.argb(150, 0, 0, 0)
        strokePaint.strokeWidth = width + 5f
        canvas.drawLine(a.x, a.y, b.x, b.y, strokePaint)

        strokePaint.color = color
        strokePaint.strokeWidth = width
        canvas.drawLine(a.x, a.y, b.x, b.y, strokePaint)
        strokePaint.pathEffect = null
    }

    private fun drawArrowTip(canvas: Canvas, a: PointF, b: PointF, color: Int, size: Float = 22f) {
        val ang = atan2((b.y - a.y).toDouble(), (b.x - a.x).toDouble())
        val p1 = PointF((b.x - size * cos(ang - 0.42)).toFloat(), (b.y - size * sin(ang - 0.42)).toFloat())
        val p2 = PointF((b.x - size * cos(ang + 0.42)).toFloat(), (b.y - size * sin(ang + 0.42)).toFloat())
        drawGlowLine(canvas, b, p1, color, 4.5f)
        drawGlowLine(canvas, b, p2, color, 4.5f)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val gy0 = pitch.top + pitch.height() * 0.36f
        val gy1 = pitch.top + pitch.height() * 0.64f

        if (mode == "pitch") {
            canvas.drawColor(Color.argb(75, 0, 0, 0))
            strokePaint.pathEffect = DashPathEffect(floatArrayOf(18f, 12f), 0f)
            strokePaint.color = Color.argb(240, 56, 189, 248)
            strokePaint.strokeWidth = 5f
            canvas.drawRect(pitch, strokePaint)
            strokePaint.pathEffect = null

            val rIn = SoccerSolver.strikerRadius(pitch.width())
            strokePaint.pathEffect = DashPathEffect(floatArrayOf(8f, 8f), 0f)
            strokePaint.color = Color.argb(200, 16, 185, 129)
            strokePaint.strokeWidth = 3f
            canvas.drawRect(
                pitch.left + rIn,
                pitch.top + rIn,
                pitch.right - rIn,
                pitch.bottom - rIn,
                strokePaint
            )
            strokePaint.pathEffect = null

            val corners = listOf(
                PointF(pitch.left, pitch.top),
                PointF(pitch.right, pitch.top),
                PointF(pitch.left, pitch.bottom),
                PointF(pitch.right, pitch.bottom)
            )
            for (pt in corners) {
                fillPaint.color = Color.rgb(16, 185, 129)
                canvas.drawCircle(pt.x, pt.y, 18f, fillPaint)
                strokePaint.color = Color.WHITE
                strokePaint.strokeWidth = 3f
                canvas.drawCircle(pt.x, pt.y, 18f, strokePaint)
            }

            val edges = listOf(
                PointF(pitch.centerX(), pitch.top),
                PointF(pitch.centerX(), pitch.bottom),
                PointF(pitch.left, pitch.centerY()),
                PointF(pitch.right, pitch.centerY())
            )
            for (pt in edges) {
                fillPaint.color = Color.rgb(56, 189, 248)
                canvas.drawRoundRect(pt.x - 14f, pt.y - 14f, pt.x + 14f, pt.y + 14f, 6f, 6f, fillPaint)
                strokePaint.color = Color.WHITE
                strokePaint.strokeWidth = 2.5f
                canvas.drawRoundRect(pt.x - 14f, pt.y - 14f, pt.x + 14f, pt.y + 14f, 6f, 6f, strokePaint)
            }

            fillPaint.color = Color.argb(225, 15, 23, 42)
            val hud = RectF(pitch.left + 16f, pitch.top + 16f, min(pitch.right - 16f, pitch.left + 740f), pitch.top + 102f)
            canvas.drawRoundRect(hud, 14f, 14f, fillPaint)
            textPaint.color = Color.rgb(56, 189, 248)
            textPaint.textSize = 28f
            canvas.drawText("Drag corners/edges to fit pitch walls, then tap Save", hud.left + 18f, hud.top + 54f, textPaint)
            return
        }

        if (!passThrough) {
            canvas.drawColor(Color.argb(8, 0, 0, 0))
        }

        // Subtle pitch outline
        strokePaint.pathEffect = DashPathEffect(floatArrayOf(8f, 10f), 0f)
        strokePaint.color = Color.argb(95, 56, 189, 248)
        strokePaint.strokeWidth = 2.5f
        canvas.drawRect(pitch, strokePaint)
        strokePaint.pathEffect = null

        // Goal bars
        for (isRight in listOf(false, true)) {
            val gx = if (isRight) pitch.right else pitch.left
            val isTarget = solverOn && (isRight == goalRight)
            strokePaint.color = when {
                solverOn && !isTarget -> Color.argb(150, 239, 68, 68)
                isTarget -> Color.argb(235, 34, 197, 94)
                else -> Color.argb(175, 16, 185, 129)
            }
            strokePaint.strokeWidth = if (isTarget) 9f else 4.5f
            canvas.drawLine(gx, gy0, gx, gy1, strokePaint)
        }

        // Safe goal guide lines when ball is known
        val bPt = ballPt
        if (bPt != null) {
            val opts = SoccerSolver.computeSafeGoalOptions(bPt, pitch, otherDiscs.map { it.pt }, goalRight)
            val sRad = SoccerSolver.strikerRadius(pitch.width())
            val bRad = SoccerSolver.ballRadius(pitch.width())
            val dAim = sRad + bRad
            for (opt in opts) {
                val col = when {
                    !opt.clear -> Color.argb(110, 251, 191, 36)
                    opt.kind == "direct" -> Color.argb(185, 52, 211, 153)
                    opt.kind == "top" -> Color.argb(160, 56, 189, 248)
                    else -> Color.argb(160, 250, 204, 21)
                }
                strokePaint.pathEffect = DashPathEffect(floatArrayOf(8f, 10f), 0f)
                strokePaint.color = col
                strokePaint.strokeWidth = if (opt.kind == "direct") 3.2f else 2.5f
                for ((sa, sb) in opt.segments) {
                    canvas.drawLine(sa.x, sa.y, sb.x, sb.y, strokePaint)
                }
                strokePaint.pathEffect = null
                if (opt.clear && opt.segments.isNotEmpty()) {
                    val a0 = opt.segments[0].first
                    val b0 = opt.segments[0].second
                    val glen = hypot((b0.x - a0.x).toDouble(), (b0.y - a0.y).toDouble())
                    if (glen > 1e-3) {
                        val ghost = PointF((bPt.x - (b0.x - a0.x) / glen * dAim).toFloat(), (bPt.y - (b0.y - a0.y) / glen * dAim).toFloat())
                        fillPaint.color = Color.argb(35, Color.red(col), Color.green(col), Color.blue(col))
                        canvas.drawCircle(ghost.x, ghost.y, sRad * 0.42f, fillPaint)
                        strokePaint.color = col
                        strokePaint.strokeWidth = 2.5f
                        canvas.drawCircle(ghost.x, ghost.y, sRad * 0.42f, strokePaint)
                    }
                }
            }

            // Ball lock circle
            strokePaint.pathEffect = DashPathEffect(floatArrayOf(10f, 8f), 0f)
            strokePaint.color = Color.argb(235, 250, 204, 21)
            strokePaint.strokeWidth = 4f
            canvas.drawCircle(bPt.x, bPt.y, bRad + 5f, strokePaint)
            strokePaint.pathEffect = null
        }

        // Goal Solver solution overlay
        val sPt = strikerPt
        val activeSol = if (solverOn && solutions.isNotEmpty() && sPt != null && bPt != null) {
            solutions[solIdx % solutions.size]
        } else null

        if (activeSol != null && sPt != null && bPt != null) {
            val cyan = Color.argb(250, 34, 211, 238)
            val green = Color.argb(255, 34, 197, 94)
            val orange = Color.argb(255, 251, 146, 60)
            val sRad = SoccerSolver.strikerRadius(pitch.width())
            val bRad = SoccerSolver.ballRadius(pitch.width())
            val ring = max(80f, pitch.width() * 0.098f)

            strokePaint.pathEffect = DashPathEffect(floatArrayOf(12f, 10f), 0f)
            strokePaint.color = Color.argb(60, 255, 255, 255)
            strokePaint.strokeWidth = 2f
            canvas.drawCircle(sPt.x, sPt.y, ring, strokePaint)
            strokePaint.pathEffect = null

            val pts = activeSol.path
            for (i in 0 until pts.size - 1) {
                drawGlowLine(canvas, pts[i], pts[i + 1], green, if (i == 0) 6.5f else 5f)
            }
            if (pts.size >= 2) drawArrowTip(canvas, pts[pts.size - 2], pts.last(), green)

            // Bounce numbers
            for (i in 1 until pts.size - 1) {
                fillPaint.color = Color.argb(235, 15, 23, 42)
                canvas.drawCircle(pts[i].x, pts[i].y, 16f, fillPaint)
                strokePaint.color = Color.WHITE
                strokePaint.strokeWidth = 2.5f
                canvas.drawCircle(pts[i].x, pts[i].y, 16f, strokePaint)
                textPaint.color = Color.WHITE
                textPaint.textSize = 22f
                canvas.drawText(i.toString(), pts[i].x - 7f, pts[i].y + 8f, textPaint)
            }

            // Goal badge
            val gp = pts.last()
            fillPaint.color = Color.argb(85, 34, 197, 94)
            canvas.drawCircle(gp.x, gp.y, bRad + 8f, fillPaint)

            // Ghost ball & striker->contact line
            drawGlowLine(canvas, sPt, activeSol.contact, cyan, 5.5f)
            drawArrowTip(canvas, sPt, activeSol.contact, cyan)
            fillPaint.color = Color.argb(45, 34, 211, 238)
            canvas.drawCircle(activeSol.contact.x, activeSol.contact.y, sRad, fillPaint)
            strokePaint.pathEffect = DashPathEffect(floatArrayOf(10f, 8f), 0f)
            strokePaint.color = cyan
            strokePaint.strokeWidth = 3f
            canvas.drawCircle(activeSol.contact.x, activeSol.contact.y, sRad, strokePaint)
            strokePaint.pathEffect = null

            // Orange PULL HERE marker
            val pull = activeSol.pullPt
            strokePaint.pathEffect = DashPathEffect(floatArrayOf(10f, 8f), 0f)
            strokePaint.color = orange
            strokePaint.strokeWidth = 3.5f
            canvas.drawLine(sPt.x, sPt.y, pull.x, pull.y, strokePaint)
            strokePaint.pathEffect = null

            fillPaint.color = Color.argb(100, 251, 146, 60)
            canvas.drawCircle(pull.x, pull.y, 20f, fillPaint)
            strokePaint.color = orange
            strokePaint.strokeWidth = 4.5f
            canvas.drawCircle(pull.x, pull.y, 20f, strokePaint)
            canvas.drawLine(pull.x - 28f, pull.y, pull.x + 28f, pull.y, strokePaint)
            canvas.drawLine(pull.x, pull.y - 28f, pull.x, pull.y + 28f, strokePaint)
            textPaint.color = Color.rgb(255, 237, 213)
            textPaint.textSize = 24f
            canvas.drawText("PULL HERE", pull.x + 26f, pull.y - 16f, textPaint)
        }

        // Live Multi-body drag simulation
        val endPt = hoverPt
        if (sPt != null && endPt != null) {
            val pitchDiag = hypot(pitch.width().toDouble(), pitch.height().toDouble())
            val maxDrag = max(80.0, pitch.width() * 0.098)
            val curDrag = if (dragDist > 0f) dragDist.toDouble() else hypot((endPt.x - sPt.x).toDouble(), (endPt.y - sPt.y).toDouble())
            val powerPct = min(1.0, max(0.05, curDrag / maxDrag))
            val travelLimit = SoccerSolver.powerToTravel(curDrag, pitchDiag, maxDrag) * powerScale

            val simPaths = SoccerSolver.simulateMultiBodyShot(sPt, endPt, pitch, travelLimit, otherDiscs, bPt)
            val strikerCol = Color.argb(250, 34, 211, 238)
            val greenCol = Color.argb(255, 34, 197, 94)
            val oppCol = Color.argb(250, 239, 68, 68)

            for (path in simPaths) {
                val col = when (path.kind) {
                    "self" -> strikerCol
                    "ball" -> greenCol
                    else -> oppCol
                }
                val wLine = if (path.kind == "ball") 6.5f else if (path.kind == "self") 5f else 4.2f
                val dashed = path.kind == "self" && simPaths.size > 1
                for (i in 0 until path.points.size - 1) {
                    drawGlowLine(canvas, path.points[i], path.points[i + 1], col, if (i == 0) wLine else max(3.5f, wLine - 1.2f), dashed)
                }
                if (path.points.size >= 2) drawArrowTip(canvas, path.points[path.points.size - 2], path.points.last(), col)
                val endM = path.points.last()
                fillPaint.color = Color.argb(60, Color.red(col), Color.green(col), Color.blue(col))
                canvas.drawCircle(endM.x, endM.y, path.radius, fillPaint)
                strokePaint.color = col
                strokePaint.strokeWidth = 3.5f
                canvas.drawCircle(endM.x, endM.y, path.radius, strokePaint)

                if (path.kind == "ball" && path.scoredGoal) {
                    fillPaint.color = Color.argb(235, 5, 150, 105)
                    val badge = RectF(endM.x - 95f, endM.y - path.radius - 44f, endM.x + 95f, endM.y - path.radius - 8f)
                    canvas.drawRoundRect(badge, 12f, 12f, fillPaint)
                    textPaint.color = Color.WHITE
                    textPaint.textSize = 24f
                    canvas.drawText("SURE GOAL!", badge.left + 20f, badge.bottom - 10f, textPaint)
                }
            }

            // Power pill
            val pctI = (powerPct * 100).roundToInt()
            fillPaint.color = Color.argb(220, 15, 23, 42)
            val pBox = RectF(sPt.x - 52f, sPt.y - maxDrag.toFloat() * 0.42f - 44f, sPt.x + 52f, sPt.y - maxDrag.toFloat() * 0.42f - 8f)
            canvas.drawRoundRect(pBox, 10f, 10f, fillPaint)
            textPaint.color = if (pctI < 55) Color.rgb(34, 197, 94) else if (pctI < 85) Color.rgb(250, 204, 21) else Color.rgb(248, 113, 113)
            textPaint.textSize = 24f
            canvas.drawText("$pctI%", pBox.left + 26f, pBox.bottom - 10f, textPaint)
        } else if (sPt != null) {
            val sRad = SoccerSolver.strikerRadius(pitch.width())
            fillPaint.color = Color.argb(45, 34, 211, 238)
            canvas.drawCircle(sPt.x, sPt.y, sRad, fillPaint)
            strokePaint.color = Color.argb(235, 34, 211, 238)
            strokePaint.strokeWidth = 4f
            canvas.drawCircle(sPt.x, sPt.y, sRad, strokePaint)
        }

        if (mode == "place_ball") {
            fillPaint.color = Color.argb(225, 15, 23, 42)
            val banner = RectF(pitch.left + 20f, pitch.top + 16f, pitch.left + 440f, pitch.top + 66f)
            canvas.drawRoundRect(banner, 12f, 12f, fillPaint)
            textPaint.color = Color.rgb(250, 204, 21)
            textPaint.textSize = 26f
            canvas.drawText("Tap on the football to lock it", banner.left + 18f, banner.top + 35f, textPaint)
        } else if (solverMsg.isNotEmpty() && sPt != null) {
            fillPaint.color = Color.argb(225, 15, 23, 42)
            val banner = RectF(pitch.left + 20f, pitch.top + 16f, min(pitch.right - 20f, pitch.left + 640f), pitch.top + 66f)
            canvas.drawRoundRect(banner, 12f, 12f, fillPaint)
            textPaint.color = Color.rgb(251, 191, 36)
            textPaint.textSize = 24f
            canvas.drawText(solverMsg, banner.left + 18f, banner.top + 35f, textPaint)
        }
    }

    private fun hitHandle(pos: PointF): String? {
        val tol = 46f
        if (hypot((pos.x - pitch.left).toDouble(), (pos.y - pitch.top).toDouble()) < tol) return "tl"
        if (hypot((pos.x - pitch.right).toDouble(), (pos.y - pitch.top).toDouble()) < tol) return "tr"
        if (hypot((pos.x - pitch.left).toDouble(), (pos.y - pitch.bottom).toDouble()) < tol) return "bl"
        if (hypot((pos.x - pitch.right).toDouble(), (pos.y - pitch.bottom).toDouble()) < tol) return "br"
        if (abs(pos.y - pitch.top) < tol && pos.x in pitch.left..pitch.right) return "top"
        if (abs(pos.y - pitch.bottom) < tol && pos.x in pitch.left..pitch.right) return "bottom"
        if (abs(pos.x - pitch.left) < tol && pos.y in pitch.top..pitch.bottom) return "left"
        if (abs(pos.x - pitch.right) < tol && pos.y in pitch.top..pitch.bottom) return "right"
        if (pitch.contains(pos.x, pos.y)) return "move"
        return null
    }

    private fun abs(v: Float): Float = if (v < 0f) -v else v

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (passThrough) return false
        val pos = PointF(event.x, event.y)

        if (mode == "pitch") {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragHandle = hitHandle(pos)
                    lastTouchPt = pos
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val h = dragHandle ?: return false
                    when (h) {
                        "tl" -> { pitch.left = min(pos.x, pitch.right - 160f); pitch.top = min(pos.y, pitch.bottom - 100f) }
                        "tr" -> { pitch.right = max(pos.x, pitch.left + 160f); pitch.top = min(pos.y, pitch.bottom - 100f) }
                        "bl" -> { pitch.left = min(pos.x, pitch.right - 160f); pitch.bottom = max(pos.y, pitch.top + 100f) }
                        "br" -> { pitch.right = max(pos.x, pitch.left + 160f); pitch.bottom = max(pos.y, pitch.top + 100f) }
                        "top" -> pitch.top = min(pos.y, pitch.bottom - 100f)
                        "bottom" -> pitch.bottom = max(pos.y, pitch.top + 100f)
                        "left" -> pitch.left = min(pos.x, pitch.right - 160f)
                        "right" -> pitch.right = max(pos.x, pitch.left + 160f)
                        "move" -> {
                            val prev = lastTouchPt
                            if (prev != null) {
                                pitch.offset(pos.x - prev.x, pos.y - prev.y)
                            }
                        }
                    }
                    lastTouchPt = pos
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragHandle = null
                    lastTouchPt = null
                    onPitchSaved?.invoke(RectF(pitch))
                    invalidate()
                    return true
                }
            }
            return true
        }

        if (mode == "place_ball") {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                ballPt = pos
                mode = "aim"
                recomputeSolver()
                onStatusUpdate?.invoke("Ball locked")
                invalidate()
            }
            return true
        }

        // Interactive Aim + Goal Solver mode
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                strikerPt = pos
                dragOrigin = PointF(pos)
                hoverPt = null
                dragDist = 0f
                onRequestScanForTap?.invoke(pos)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val origin = dragOrigin ?: return false
                val sPt = strikerPt ?: return false
                val dx = origin.x - pos.x
                val dy = origin.y - pos.y
                val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
                dragDist = dist
                hoverPt = if (dist > 6f) PointF(sPt.x + dx, sPt.y + dy) else null
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    fun recomputeSolver() {
        val sPt = strikerPt
        val bPt = ballPt
        if (!solverOn || sPt == null) {
            solutions = emptyList()
            solverMsg = ""
            return
        }
        if (bPt == null) {
            solutions = emptyList()
            solverMsg = "Tap 'Ball' or enable Scanner to locate ball"
            return
        }
        val cap = hypot(pitch.width().toDouble(), pitch.height().toDouble()) * 2.15 * powerScale
        val screenArea = RectF(0f, 0f, max(width.toFloat(), pitch.right + 40f), max(height.toFloat(), pitch.bottom + 40f))
        var sols = SoccerSolver.solveGoalShots(
            sPt,
            bPt,
            pitch,
            otherDiscs.map { it.pt },
            goalRight,
            cap,
            pullFar,
            screenArea
        )
        solverMsg = ""
        if (sols.isEmpty() && otherDiscs.isNotEmpty()) {
            sols = SoccerSolver.solveGoalShots(sPt, bPt, pitch, emptyList(), goalRight, cap, pullFar, screenArea)
            if (sols.isNotEmpty()) solverMsg = "Blocker on path — check clearance"
        }
        if (sols.isEmpty()) {
            solverMsg = "No goal line — tap Goal L/R to flip side"
        }
        solutions = sols
        solIdx = 0
        onStatusUpdate?.invoke(if (sols.isNotEmpty()) "Found ${sols.size} shot(s)" else solverMsg)
    }

    fun clearAll() {
        strikerPt = null
        dragOrigin = null
        hoverPt = null
        dragDist = 0f
        solutions = emptyList()
        solIdx = 0
        solverMsg = ""
        invalidate()
    }
}
