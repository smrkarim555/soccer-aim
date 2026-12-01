package com.soccerpro.aimoverlay

import android.graphics.PointF
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

data class DiscEntity(
    val pt: PointF,
    val kind: String // "blue", "red", "ball"
)

data class GoalSolution(
    val phi: Double,
    val contact: PointF,
    val path: List<PointF>,
    val bounces: Int,
    val tolAimDeg: Double,
    val tolBallDeg: Double,
    val eff: Double,
    val needPct: Double,
    val powerOk: Boolean,
    val score: Double,
    val pullPt: PointF,
    val pullErrDeg: Double,
    val pullLimited: Boolean
)

data class ShotPrediction(
    val hit: Boolean,
    val path: List<PointF>,
    val goal: Boolean,
    val contact: PointF?
)

data class SafeGoalOption(
    val kind: String, // "direct", "top", "bot"
    val segments: List<Pair<PointF, PointF>>,
    val clear: Boolean
)

data class SimBodyPath(
    val kind: String, // "self", "ball", "blue", "red"
    val points: List<PointF>,
    val radius: Float,
    val scoredGoal: Boolean
)

object SoccerSolver {
    private const val SOLVER_MAX_BOUNCES = 4
    private const val SOLVER_SAMPLES = 2400
    private const val SOLVER_MIN_EFF = 0.15
    private const val SOLVER_PRED_BOUNCES = 6
    private const val PI = Math.PI

    fun strikerRadius(pitchW: Float): Float = max(12f, pitchW * 0.0278f)
    fun ballRadius(pitchW: Float): Float = max(6f, pitchW * 0.0138f)

    fun angDiff(a: Double, b: Double): Double {
        var d = (a - b + PI) % (2.0 * PI)
        if (d < 0) d += 2.0 * PI
        return d - PI
    }

    fun powerToTravel(dragDist: Double, pitchDiag: Double, maxDrag: Double): Double {
        val pct = min(1.0, max(0.0, dragDist / max(40.0, maxDrag)))
        val curve = pct.pow(1.85)
        return max(0.0, curve * pitchDiag * 2.15)
    }

    private fun segDist(x0: Double, y0: Double, x1: Double, y1: Double, px: Double, py: Double): Double {
        val dx = x1 - x0
        val dy = y1 - y0
        val l2 = dx * dx + dy * dy
        if (l2 <= 1e-9) return hypot(px - x0, py - y0)
        val t = max(0.0, min(1.0, ((px - x0) * dx + (py - y0) * dy) / l2))
        return hypot(px - (x0 + t * dx), py - (y0 + t * dy))
    }

    private data class Geo(
        val sx: Double, val sy: Double,
        val bx: Double, val by: Double,
        val l: Double, val t: Double, val r: Double, val b: Double,
        val rs: Double, val rb: Double, val d: Double,
        val postR: Double, val gy0: Double, val gy1: Double,
        val goalRight: Boolean,
        val others: List<Pair<Double, Double>>
    )

    private fun makeGeo(
        striker: PointF,
        ball: PointF,
        pitch: RectF,
        others: List<PointF>,
        goalRight: Boolean
    ): Geo {
        val w = pitch.width().toDouble()
        val h = pitch.height().toDouble()
        val rs = strikerRadius(pitch.width()).toDouble()
        val rb = ballRadius(pitch.width()).toDouble()
        return Geo(
            sx = striker.x.toDouble(),
            sy = striker.y.toDouble(),
            bx = ball.x.toDouble(),
            by = ball.y.toDouble(),
            l = pitch.left.toDouble(),
            t = pitch.top.toDouble(),
            r = pitch.right.toDouble(),
            b = pitch.bottom.toDouble(),
            rs = rs,
            rb = rb,
            d = rs + rb,
            postR = max(4.0, w * 0.005),
            gy0 = pitch.top + h * 0.36,
            gy1 = pitch.top + h * 0.64,
            goalRight = goalRight,
            others = others.map { it.x.toDouble() to it.y.toDouble() }
        )
    }

    private data class TraceRayResult(
        val goal: Boolean,
        val sig: Long,
        val bounces: Int,
        val path: List<PointF>?
    )

    private fun traceBallRay(
        uxIn: Double,
        uyIn: Double,
        g: Geo,
        maxB: Int,
        recordPath: Boolean
    ): TraceRayResult {
        val rb = g.rb
        val il = g.l + rb
        val it = g.t + rb
        val ir = g.r - rb
        val ib = g.b - rb
        var x = min(max(g.bx, il), ir)
        var y = min(max(g.by, it), ib)
        var ux = uxIn
        var uy = uyIn
        var sig = 0L
        var nb = 0
        val margin = rb + g.postR + 1.0
        val gx = if (g.goalRight) g.r else g.l
        val pts = if (recordPath) mutableListOf(PointF(g.bx.toFloat(), g.by.toFloat())) else null

        for (k in 0..maxB) {
            val tx = when {
                ux > 1e-12 -> (ir - x) / ux
                ux < -1e-12 -> (il - x) / ux
                else -> 1e18
            }
            val ty = when {
                uy > 1e-12 -> (ib - y) / uy
                uy < -1e-12 -> (it - y) / uy
                else -> 1e18
            }
            val hitX = tx < ty
            val tHit = max(min(tx, ty), 0.0)
            var ex = x + ux * tHit
            var ey = y + uy * tHit

            val inMouth = ey >= g.gy0 + margin && ey <= g.gy1 - margin
            val nearPost = ey > g.gy0 - margin && ey < g.gy1 + margin && !inMouth
            val toward = if (g.goalRight) ux > 0 else ux < 0
            val reach = hitX && inMouth && toward

            var postOk = true
            if (reach) {
                val tg = (gx - x) / (if (abs(ux) > 1e-12) ux else 1.0)
                ex = x + ux * (tg + rb)
                ey = y + uy * (tg + rb)
                val d1 = segDist(x, y, ex, ey, gx, g.gy0)
                val d2 = segDist(x, y, ex, ey, gx, g.gy1)
                postOk = d1 >= margin && d2 >= margin
            }

            var postClip = false
            if (segDist(x, y, ex, ey, g.l, g.gy0) < margin ||
                segDist(x, y, ex, ey, g.l, g.gy1) < margin ||
                segDist(x, y, ex, ey, g.r, g.gy0) < margin ||
                segDist(x, y, ex, ey, g.r, g.gy1) < margin
            ) {
                postClip = true
            }

            var blocked = false
            for ((ox, oy) in g.others) {
                if (segDist(x, y, ex, ey, ox, oy) < rb + g.rs + 1.0) {
                    blocked = true
                    break
                }
            }

            pts?.add(PointF(ex.toFloat(), ey.toFloat()))
            val newGoal = reach && postOk && !blocked
            if (newGoal) {
                return TraceRayResult(true, sig, nb, pts)
            }
            val dead = (hitX && ((inMouth && !toward) || nearPost)) || blocked || postClip || (reach && !postOk)
            if (dead || k == maxB) {
                return TraceRayResult(false, sig, nb, pts)
            }

            val code = if (hitX) (if (ux > 0) 1L else 0L) else (if (uy > 0) 3L else 2L)
            sig = sig * 5L + code + 1L
            nb++
            if (hitX) ux = -ux else uy = -uy
            x = ex
            y = ey
        }
        return TraceRayResult(false, sig, nb, pts)
    }

    private data class EvalSingle(
        val ok: Boolean,
        val hit: Boolean,
        val sig: Long,
        val cx: Double,
        val cy: Double,
        val ux: Double,
        val uy: Double,
        val eff: Double,
        val theta: Double,
        val path: List<PointF>?
    )

    private fun evalPhi(phi: Double, g: Geo, maxB: Int, recordPath: Boolean = false): EvalSingle {
        val dx = cos(phi)
        val dy = sin(phi)
        val mx = g.sx - g.bx
        val my = g.sy - g.by
        val b = mx * dx + my * dy
        val c = mx * mx + my * my - g.d * g.d
        val disc = b * b - c
        if (c <= 0.0 || disc < 0.0 || b >= 0.0) {
            return EvalSingle(false, false, 0L, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, null)
        }
        val tHit = -b - sqrt(disc)
        if (tHit <= 0.0) {
            return EvalSingle(false, false, 0L, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, null)
        }
        val cx = g.sx + dx * tHit
        val cy = g.sy + dy * tHit
        val ux = (g.bx - cx) / g.d
        val uy = (g.by - cy) / g.d
        val eff = dx * ux + dy * uy
        val inBox = cx >= g.l + g.rs - 0.5 && cx <= g.r - g.rs + 0.5 &&
            cy >= g.t + g.rs - 0.5 && cy <= g.b - g.rs + 0.5
        var ok0 = inBox && eff >= SOLVER_MIN_EFF
        if (ok0) {
            for ((ox, oy) in g.others) {
                if (segDist(g.sx, g.sy, cx, cy, ox, oy) < 2.0 * g.rs + 1.0) {
                    ok0 = false
                    break
                }
            }
        }
        val trace = if (ok0 || recordPath) traceBallRay(ux, uy, g, maxB, recordPath) else TraceRayResult(false, 0L, 0, null)
        return EvalSingle(
            ok = ok0 && trace.goal,
            hit = true,
            sig = trace.sig,
            cx = cx,
            cy = cy,
            ux = ux,
            uy = uy,
            eff = eff,
            theta = atan2(uy, ux),
            path = trace.path
        )
    }

    fun solveGoalShots(
        striker: PointF,
        ball: PointF,
        pitch: RectF,
        others: List<PointF>,
        goalRight: Boolean,
        powerCap: Double,
        pullFar: Boolean,
        screenArea: RectF,
        maxB: Int = SOLVER_MAX_BOUNCES
    ): List<GoalSolution> {
        val g = makeGeo(striker, ball, pitch, others, goalRight)
        val dist = hypot(g.bx - g.sx, g.by - g.sy)
        if (dist <= g.d * 1.01) return emptyList()

        val phi0 = atan2(g.by - g.sy, g.bx - g.sx)
        val alpha = asin(min(0.9999, g.d / dist)) * 0.995
        val phis = DoubleArray(SOLVER_SAMPLES) { i ->
            phi0 - alpha + (2.0 * alpha) * (i.toDouble() / (SOLVER_SAMPLES - 1))
        }

        val oks = BooleanArray(SOLVER_SAMPLES)
        val sigs = LongArray(SOLVER_SAMPLES)
        var anyOk = false
        for (i in 0 until SOLVER_SAMPLES) {
            val ev = evalPhi(phis[i], g, maxB, false)
            oks[i] = ev.ok
            sigs[i] = ev.sig
            if (ev.ok) anyOk = true
        }
        if (!anyOk) return emptyList()

        val intervals = mutableListOf<Pair<Int, Int>>()
        var i = 0
        while (i < SOLVER_SAMPLES) {
            if (!oks[i]) {
                i++
                continue
            }
            val sSig = sigs[i]
            var j = i
            while (j + 1 < SOLVER_SAMPLES && oks[j + 1] && sigs[j + 1] == sSig) {
                j++
            }
            intervals.add(i to j)
            i = j + 1
        }

        val ring = max(80.0, pitch.width().toDouble() * 0.098)
        val shots = mutableListOf<GoalSolution>()

        for ((sIdx, eIdx) in intervals) {
            val targetSig = sigs[sIdx]
            var loL = if (sIdx > 0) phis[sIdx - 1] else phis[sIdx]
            var hiL = phis[sIdx]
            repeat(18) {
                val mid = 0.5 * (loL + hiL)
                val ev = evalPhi(mid, g, maxB, false)
                if (ev.ok && ev.sig == targetSig) hiL = mid else loL = mid
            }
            val leftPhi = hiL

            var loR = phis[eIdx]
            var hiR = if (eIdx < SOLVER_SAMPLES - 1) phis[eIdx + 1] else phis[eIdx]
            repeat(18) {
                val mid = 0.5 * (loR + hiR)
                val ev = evalPhi(mid, g, maxB, false)
                if (ev.ok && ev.sig == targetSig) loR = mid else hiR = mid
            }
            val rightPhi = loR

            val width = rightPhi - leftPhi
            if (width < 4e-5) continue

            val phiC = 0.5 * (leftPhi + rightPhi)
            val evC = evalPhi(phiC, g, maxB, true)
            val evL = evalPhi(leftPhi, g, maxB, false)
            val evR = evalPhi(rightPhi, g, maxB, false)
            val pts = evC.path ?: continue
            if (!evC.ok || pts.size < 2) continue

            val approach = hypot(evC.cx - g.sx, evC.cy - g.sy)
            var effBallLen = 0.0
            for (k in 0 until pts.size - 1) {
                val segD = hypot((pts[k + 1].x - pts[k].x).toDouble(), (pts[k + 1].y - pts[k].y).toDouble())
                effBallLen += segD / 0.85.pow(k.toDouble())
            }
            val tolBall = abs(angDiff(evR.theta, evL.theta)) * 0.5
            val bounces = pts.size - 2
            val travelNeeded = approach + effBallLen / (1.55 * max(evC.eff * evC.eff, 0.04))
            val needPct = min(1.8, (max(travelNeeded, 1.0) / max(powerCap, 1.0)).pow(0.54))
            val score = Math.toDegrees(tolBall) / (1.0 + 0.35 * bounces)
            val (pullPt, pullErrDeg, pullLim) = choosePullPoint(g.sx, g.sy, phiC, ring, pullFar, screenArea)

            shots.add(
                GoalSolution(
                    phi = phiC,
                    contact = PointF(evC.cx.toFloat(), evC.cy.toFloat()),
                    path = pts,
                    bounces = bounces,
                    tolAimDeg = Math.toDegrees(width) * 0.5,
                    tolBallDeg = Math.toDegrees(tolBall),
                    eff = evC.eff,
                    needPct = needPct,
                    powerOk = needPct <= 1.0,
                    score = score,
                    pullPt = pullPt,
                    pullErrDeg = pullErrDeg,
                    pullLimited = pullLim
                )
            )
        }

        shots.sortWith(compareBy<GoalSolution> { !it.powerOk }.thenByDescending { it.score })
        return shots.take(8)
    }

    fun predictShot(
        striker: PointF,
        ball: PointF,
        pitch: RectF,
        others: List<PointF>,
        goalRight: Boolean,
        phi: Double
    ): ShotPrediction {
        val g = makeGeo(striker, ball, pitch, others, goalRight)
        val ev = evalPhi(phi, g, SOLVER_PRED_BOUNCES, true)
        if (!ev.hit) return ShotPrediction(false, emptyList(), false, null)
        return ShotPrediction(
            hit = true,
            path = ev.path ?: emptyList(),
            goal = ev.ok,
            contact = PointF(ev.cx.toFloat(), ev.cy.toFloat())
        )
    }

    private fun choosePullPoint(
        sx: Double,
        sy: Double,
        phi: Double,
        ring: Double,
        far: Boolean,
        area: RectF
    ): Triple<PointF, Double, Boolean> {
        val dx = cos(phi)
        val dy = sin(phi)
        val m = 18.0
        var rArea = 1e9
        if (dx > 1e-9) rArea = min(rArea, (sx - (area.left + m)) / dx)
        else if (dx < -1e-9) rArea = min(rArea, ((area.right - m) - sx) / (-dx))
        if (dy > 1e-9) rArea = min(rArea, (sy - (area.top + m)) / dy)
        else if (dy < -1e-9) rArea = min(rArea, ((area.bottom - m) - sy) / (-dy))
        rArea = max(rArea, 16.0)

        val rHi = min(ring * (if (far) 2.25 else 1.15), rArea)
        val px = (sx - dx * rHi).toFloat()
        val py = (sy - dy * rHi).toFloat()
        val err = abs(angDiff(atan2(sy - py, sx - px), phi))
        return Triple(PointF(px, py), Math.toDegrees(err), rHi < ring - 0.5)
    }

    fun computeSafeGoalOptions(
        ballPt: PointF,
        bounds: RectF,
        blockers: List<PointF>,
        goalRight: Boolean
    ): List<SafeGoalOption> {
        val ballR = ballRadius(bounds.width())
        val strikerR = strikerRadius(bounds.width())
        val clr = (strikerR + ballR + 3f).toDouble()
        val gx = if (goalRight) bounds.right - ballR else bounds.left + ballR
        var gyMin = bounds.top + bounds.height() * 0.375f + ballR * 1.2f
        var gyMax = bounds.top + bounds.height() * 0.625f - ballR * 1.2f
        if (gyMax <= gyMin) {
            gyMin = bounds.centerY()
            gyMax = gyMin
        }
        val goalYs = FloatArray(11) { i -> gyMin + (gyMax - gyMin) * (i / 10f) }

        fun segClearance(a: PointF, b: PointF): Double {
            var minD = 999.0
            for (pt in blockers) {
                val d = segDist(a.x.toDouble(), a.y.toDouble(), b.x.toDouble(), b.y.toDouble(), pt.x.toDouble(), pt.y.toDouble())
                if (d < minD) minD = d
            }
            return minD
        }

        val options = mutableListOf<SafeGoalOption>()
        var bestDir: List<Pair<PointF, PointF>>? = null
        var bestDirScore = -1.0
        for (ty in goalYs) {
            val tgt = PointF(gx, ty)
            val c = segClearance(ballPt, tgt)
            val score = c - abs(ty - bounds.centerY()) * 0.05
            if (c >= clr && score > bestDirScore) {
                bestDirScore = score
                bestDir = listOf(ballPt to tgt)
            }
        }
        if (bestDir != null) options.add(SafeGoalOption("direct", bestDir, true))

        val topY = bounds.top + ballR
        val botY = bounds.bottom - ballR
        for ((kind, wallY) in listOf("top" to topY, "bot" to botY)) {
            var bestBank: List<Pair<PointF, PointF>>? = null
            var bestBankScore = -1.0
            for (ty in goalYs) {
                val mirY = 2f * wallY - ty
                val dy = mirY - ballPt.y
                if (abs(dy) < 1e-3f) continue
                val tw = (wallY - ballPt.y) / dy
                if (tw in 0.05f..0.95f) {
                    val wx = ballPt.x + tw * (gx - ballPt.x)
                    if (wx > bounds.left + ballR && wx < bounds.right - ballR) {
                        val wPt = PointF(wx, wallY)
                        val gPt = PointF(gx, ty)
                        val c = min(segClearance(ballPt, wPt), segClearance(wPt, gPt))
                        val score = c - abs(ty - bounds.centerY()) * 0.05
                        if (c >= clr && score > bestBankScore) {
                            bestBankScore = score
                            bestBank = listOf(ballPt to wPt, wPt to gPt)
                        }
                    }
                }
            }
            if (bestBank != null) options.add(SafeGoalOption(kind, bestBank, true))
        }

        if (options.isEmpty()) {
            options.add(SafeGoalOption("direct", listOf(ballPt to PointF(gx, bounds.centerY())), false))
        }
        return options
    }

    private class BodyState(
        var x: Double,
        var y: Double,
        var vx: Double,
        var vy: Double,
        val r: Double,
        val m: Double,
        val kind: String,
        val path: MutableList<PointF>,
        var moved: Boolean,
        var goal: Boolean
    )

    fun simulateMultiBodyShot(
        start: PointF,
        directionPt: PointF,
        bounds: RectF,
        travelLimit: Double,
        otherDiscs: List<DiscEntity>,
        ballPt: PointF?
    ): List<SimBodyPath> {
        val dx = (directionPt.x - start.x).toDouble()
        val dy = (directionPt.y - start.y).toDouble()
        val length = hypot(dx, dy)
        if (length < 2.0 || travelLimit < 2.0) return emptyList()

        val vx0 = dx / length
        val vy0 = dy / length
        val sR = strikerRadius(bounds.width()).toDouble()
        val bR = ballRadius(bounds.width()).toDouble()

        val subSteps = 2
        val damping = 0.984.pow(1.0 / subSteps)
        val v0 = (travelLimit / 62.5) / subSteps
        val wallRest = 0.85
        val discRest = 0.88

        val discs = mutableListOf(
            BodyState(start.x.toDouble(), start.y.toDouble(), vx0 * v0, vy0 * v0, sR, 2.2, "self", mutableListOf(PointF(start)), true, false)
        )
        for (o in otherDiscs) {
            discs.add(BodyState(o.pt.x.toDouble(), o.pt.y.toDouble(), 0.0, 0.0, sR, 2.2, o.kind, mutableListOf(PointF(o.pt)), false, false))
        }
        if (ballPt != null) {
            discs.add(BodyState(ballPt.x.toDouble(), ballPt.y.toDouble(), 0.0, 0.0, bR, 1.0, "ball", mutableListOf(PointF(ballPt)), false, false))
        }

        val bx0 = bounds.left.toDouble()
        val by0 = bounds.top.toDouble()
        val bx1 = bounds.right.toDouble()
        val by1 = bounds.bottom.toDouble()
        val ph = max(1.0, by1 - by0)
        val goalY0 = by0 + ph * 0.36
        val goalY1 = by0 + ph * 0.64
        val postR = max(4.0, bounds.width() * 0.005)
        val posts = arrayOf(bx0 to goalY0, bx0 to goalY1, bx1 to goalY0, bx1 to goalY1)
        val stopThresh = 0.14 / subSteps
        val n = discs.size

        for (step in 0 until 135 * subSteps) {
            var anyMoving = false
            for (idx in 0 until n) {
                val d = discs[idx]
                if (d.goal || (abs(d.vx) < stopThresh && abs(d.vy) < stopThresh)) {
                    d.vx = 0.0
                    d.vy = 0.0
                    continue
                }
                anyMoving = true
                d.x += d.vx
                d.y += d.vy
                d.vx *= damping
                d.vy *= damping

                val r = d.r
                var bounced = false
                if (d.x < bx0 + r) {
                    if (d.kind == "ball" && d.y >= goalY0 + r * 0.4 && d.y <= goalY1 - r * 0.4) {
                        d.x = bx0 - r * 0.8
                        d.vx = 0.0
                        d.vy = 0.0
                        d.goal = true
                        d.path.add(PointF(d.x.toFloat(), d.y.toFloat()))
                        continue
                    }
                    d.x = 2.0 * (bx0 + r) - d.x
                    d.vx = -d.vx * wallRest
                    bounced = true
                } else if (d.x > bx1 - r) {
                    if (d.kind == "ball" && d.y >= goalY0 + r * 0.4 && d.y <= goalY1 - r * 0.4) {
                        d.x = bx1 + r * 0.8
                        d.vx = 0.0
                        d.vy = 0.0
                        d.goal = true
                        d.path.add(PointF(d.x.toFloat(), d.y.toFloat()))
                        continue
                    }
                    d.x = 2.0 * (bx1 - r) - d.x
                    d.vx = -d.vx * wallRest
                    bounced = true
                }

                if (d.y < by0 + r) {
                    d.y = 2.0 * (by0 + r) - d.y
                    d.vy = -d.vy * wallRest
                    bounced = true
                } else if (d.y > by1 - r) {
                    d.y = 2.0 * (by1 - r) - d.y
                    d.vy = -d.vy * wallRest
                    bounced = true
                }

                val pMin = r + postR
                val pMin2 = pMin * pMin
                for ((pxP, pyP) in posts) {
                    val pdx = d.x - pxP
                    val pdy = d.y - pyP
                    val pd2 = pdx * pdx + pdy * pdy
                    if (pd2 > 1e-6 && pd2 < pMin2) {
                        val pdist = sqrt(pd2)
                        val pnx = pdx / pdist
                        val pny = pdy / pdist
                        d.x = pxP + pnx * pMin
                        d.y = pyP + pny * pMin
                        val vn = d.vx * pnx + d.vy * pny
                        if (vn < 0.0) {
                            d.vx -= (1.0 + wallRest) * vn * pnx
                            d.vy -= (1.0 + wallRest) * vn * pny
                            bounced = true
                        }
                    }
                }
                if (bounced) d.path.add(PointF(d.x.toFloat(), d.y.toFloat()))
            }
            if (!anyMoving) break

            for (i in 0 until n) {
                val a = discs[i]
                for (j in i + 1 until n) {
                    val b = discs[j]
                    val cdx = b.x - a.x
                    val cdy = b.y - a.y
                    val minD = a.r + b.r
                    val d2 = cdx * cdx + cdy * cdy
                    if (d2 > 1e-6 && d2 < minD * minD) {
                        val dist = sqrt(d2)
                        val nx = cdx / dist
                        val ny = cdy / dist
                        val overlap = minD - dist
                        val totM = a.m + b.m
                        a.x -= nx * overlap * (b.m / totM)
                        a.y -= ny * overlap * (b.m / totM)
                        b.x += nx * overlap * (a.m / totM)
                        b.y += ny * overlap * (a.m / totM)

                        val rvx = a.vx - b.vx
                        val rvy = a.vy - b.vy
                        val velN = rvx * nx + rvy * ny
                        if (velN > 0.0) {
                            val imp = ((1.0 + discRest) * velN) / totM
                            a.vx -= imp * b.m * nx
                            a.vy -= imp * b.m * ny
                            b.vx += imp * a.m * nx
                            b.vy += imp * a.m * ny
                            a.moved = true
                            b.moved = true
                            a.path.add(PointF(a.x.toFloat(), a.y.toFloat()))
                            b.path.add(PointF(b.x.toFloat(), b.y.toFloat()))
                        }
                    }
                }
            }
        }

        val res = mutableListOf<SimBodyPath>()
        for (d in discs) {
            if (d.moved) {
                val last = d.path.last()
                if (hypot((d.x - last.x), (d.y - last.y)) > 1.0) {
                    d.path.add(PointF(d.x.toFloat(), d.y.toFloat()))
                }
                if (d.path.size >= 2) {
                    res.add(SimBodyPath(d.kind, d.path, d.r.toFloat(), d.goal))
                }
            }
        }
        return res
    }
}
