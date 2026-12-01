package com.soccerpro.aimoverlay

import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

object PitchScanner {

    fun snapToStrikerCenter(bmp: Bitmap, tapX: Float, tapY: Float, pitchW: Float): PointF {
        val w = bmp.width
        val h = bmp.height
        if (w < 40 || h < 40) return PointF(tapX, tapY)

        val half = max(55, (pitchW * 0.065f).toInt())
        val x0 = max(0, tapX.toInt() - half)
        val y0 = max(0, tapY.toInt() - half)
        val x1 = min(w - 1, tapX.toInt() + half)
        val y1 = min(h - 1, tapY.toInt() + half)
        val pw = x1 - x0 + 1
        val ph = y1 - y0 + 1
        if (pw < 16 || ph < 16) return PointF(tapX, tapY)

        val pixels = IntArray(pw * ph)
        bmp.getPixels(pixels, 0, pw, x0, y0, pw, ph)

        // Estimate background turf color from border ring of ROI
        var bgR = 0L
        var bgG = 0L
        var bgB = 0L
        var bgCnt = 0
        for (py in 0 until ph step 3) {
            for (px in 0 until pw step 3) {
                if (px < 8 || px >= pw - 8 || py < 8 || py >= ph - 8) {
                    val c = pixels[py * pw + px]
                    bgR += (c shr 16) and 0xFF
                    bgG += (c shr 8) and 0xFF
                    bgB += c and 0xFF
                    bgCnt++
                }
            }
        }
        if (bgCnt == 0) return PointF(tapX, tapY)
        val mr = (bgR / bgCnt).toInt()
        val mg = (bgG / bgCnt).toInt()
        val mb = (bgB / bgCnt).toInt()

        val maxR = max(24f, pitchW * 0.036f)
        var sumX = 0.0
        var sumY = 0.0
        var cnt = 0
        val cxLocal = tapX - x0
        val cyLocal = tapY - y0

        for (py in 0 until ph step 2) {
            for (px in 0 until pw step 2) {
                val dist = hypot((px - cxLocal).toDouble(), (py - cyLocal).toDouble())
                if (dist > maxR * 1.15) continue
                val c = pixels[py * pw + px]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                val diff = abs(r - mr) + abs(g - mg) + abs(b - mb)
                if (diff > 78) {
                    sumX += px
                    sumY += py
                    cnt++
                }
            }
        }

        if (cnt < 18) return PointF(tapX, tapY)
        val snapped = PointF((x0 + sumX / cnt).toFloat(), (y0 + sumY / cnt).toFloat())
        return if (hypot((snapped.x - tapX).toDouble(), (snapped.y - tapY).toDouble()) <= maxR * 0.9) {
            snapped
        } else {
            PointF(tapX, tapY)
        }
    }

    fun detectPitchObjects(
        bmp: Bitmap,
        pitch: RectF,
        activeStriker: PointF?
    ): Pair<List<DiscEntity>, PointF?> {
        val w = bmp.width
        val h = bmp.height
        val x0 = max(0, pitch.left.toInt() + 4)
        val y0 = max(0, pitch.top.toInt() + 4)
        val x1 = min(w - 1, pitch.right.toInt() - 4)
        val y1 = min(h - 1, pitch.bottom.toInt() - 4)
        val pw = x1 - x0 + 1
        val ph = y1 - y0 + 1
        if (pw < 60 || ph < 40) return emptyList<DiscEntity>() to null

        val pixels = IntArray(pw * ph)
        bmp.getPixels(pixels, 0, pw, x0, y0, pw, ph)

        // Median-like turf background estimate
        var bgR = 0L
        var bgG = 0L
        var bgB = 0L
        var bgN = 0
        for (py in 0 until ph step 12) {
            for (px in 0 until pw step 12) {
                val c = pixels[py * pw + px]
                bgR += (c shr 16) and 0xFF
                bgG += (c shr 8) and 0xFF
                bgB += c and 0xFF
                bgN++
            }
        }
        val mr = if (bgN > 0) (bgR / bgN).toInt() else 25
        val mg = if (bgN > 0) (bgG / bgN).toInt() else 95
        val mb = if (bgN > 0) (bgB / bgN).toInt() else 55

        val ballR = SoccerSolver.ballRadius(pitch.width())
        val strikerR = SoccerSolver.strikerRadius(pitch.width())

        // 1. Locate black-and-white soccer ball using windowed neutral-white + dark-patch scoring
        val step = 3
        val winR = max(5, ballR.toInt())
        var bestBallScore = 0.0
        var bestBallPt: PointF? = null

        for (py in winR until ph - winR step step) {
            for (px in winR until pw - winR step step) {
                // Skip inside goal nets on far edges
                if ((px < pw * 0.03f || px > pw * 0.97f) && py in (ph * 0.34f).toInt()..(ph * 0.66f).toInt()) {
                    continue
                }
                val worldX = (x0 + px).toFloat()
                val worldY = (y0 + py).toFloat()
                if (activeStriker != null && hypot((worldX - activeStriker.x).toDouble(), (worldY - activeStriker.y).toDouble()) < strikerR * 0.7f) {
                    continue
                }
                val centerC = pixels[py * pw + px]
                val cr = (centerC shr 16) and 0xFF
                val cg = (centerC shr 8) and 0xFF
                val cb = centerC and 0xFF
                val maxC = max(cr, max(cg, cb))
                val minC = min(cr, min(cg, cb))
                if (maxC < 150 || (maxC - minC) > 65) continue

                var whiteCnt = 0
                var darkCnt = 0
                var coloredCnt = 0
                var tot = 0
                for (dy in -winR..winR step 2) {
                    for (dx in -winR..winR step 2) {
                        if (dx * dx + dy * dy > winR * winR) continue
                        val c = pixels[(py + dy) * pw + (px + dx)]
                        val r = (c shr 16) and 0xFF
                        val g = (c shr 8) and 0xFF
                        val b = c and 0xFF
                        val mx = max(r, max(g, b))
                        val mn = min(r, min(g, b))
                        val sat = mx - mn
                        if (mx > 175 && sat < 75) whiteCnt++
                        else if (mx < 120 && sat < 65) darkCnt++
                        else if (sat > 95) coloredCnt++
                        tot++
                    }
                }
                if (tot >= 8 && coloredCnt < tot * 0.25) {
                    val wFrac = whiteCnt.toDouble() / tot
                    val dFrac = darkCnt.toDouble() / tot
                    if (wFrac > 0.20 && dFrac > 0.06) {
                        val score = min(wFrac, dFrac * 2.2) * tot
                        if (score > bestBallScore) {
                            bestBallScore = score
                            bestBallPt = PointF(worldX, worldY)
                        }
                    }
                }
            }
        }

        // 2. Locate other strikers by clustering foreground non-turf blobs
        val gridStep = 4
        val gw = (pw + gridStep - 1) / gridStep
        val gh = (ph + gridStep - 1) / gridStep
        val fg = BooleanArray(gw * gh)
        for (gy in 0 until gh) {
            val py = min(ph - 1, gy * gridStep)
            for (gx in 0 until gw) {
                val px = min(pw - 1, gx * gridStep)
                val c = pixels[py * pw + px]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                val diff = abs(r - mr) + abs(g - mg) + abs(b - mb)
                val sat = max(r, max(g, b)) - min(r, min(g, b))
                if (diff > 90 && sat > 45) {
                    fg[gy * gw + gx] = true
                }
            }
        }

        val visited = BooleanArray(gw * gh)
        val discs = mutableListOf<DiscEntity>()
        val queue = IntArray(gw * gh)
        val minCells = max(6, ((strikerR / gridStep) * (strikerR / gridStep) * 1.1f).toInt())
        val maxCells = ((strikerR / gridStep) * (strikerR / gridStep) * 6.0f).toInt()

        for (idx in fg.indices) {
            if (!fg[idx] || visited[idx]) continue
            var head = 0
            var tail = 0
            queue[tail++] = idx
            visited[idx] = true
            var sumX = 0.0
            var sumY = 0.0
            var sumR = 0L
            var sumB = 0L
            var count = 0

            while (head < tail) {
                val cur = queue[head++]
                val cx = cur % gw
                val cy = cur / gw
                val px = min(pw - 1, cx * gridStep)
                val py = min(ph - 1, cy * gridStep)
                val c = pixels[py * pw + px]
                sumR += (c shr 16) and 0xFF
                sumB += c and 0xFF
                sumX += px
                sumY += py
                count++

                val nbs = intArrayOf(
                    if (cx > 0) cur - 1 else -1,
                    if (cx + 1 < gw) cur + 1 else -1,
                    if (cy > 0) cur - gw else -1,
                    if (cy + 1 < gh) cur + gw else -1
                )
                for (nb in nbs) {
                    if (nb >= 0 && fg[nb] && !visited[nb]) {
                        visited[nb] = true
                        queue[tail++] = nb
                    }
                }
            }

            if (count in minCells..maxCells) {
                val pt = PointF((x0 + sumX / count).toFloat(), (y0 + sumY / count).toFloat())
                if (activeStriker != null && hypot((pt.x - activeStriker.x).toDouble(), (pt.y - activeStriker.y).toDouble()) < strikerR * 1.7) {
                    continue
                }
                if (bestBallPt != null && hypot((pt.x - bestBallPt.x).toDouble(), (pt.y - bestBallPt.y).toDouble()) < strikerR * 1.2) {
                    continue
                }
                val kind = if (sumB > sumR + count * 14L) "blue" else "red"
                discs.add(DiscEntity(pt, kind))
            }
        }

        return discs to bestBallPt
    }
}
