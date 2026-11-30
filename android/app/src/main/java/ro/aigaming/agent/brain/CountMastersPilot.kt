package ro.aigaming.agent.brain

import ro.aigaming.agent.marix.MarixVision
import ro.aigaming.agent.marix.SignToken
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Pilotul DIRECT pentru Count Masters (scris de mână, la cererea utilizatorului). Se uită la PIXELII drumului din față:
 *  - pericol: roșu / portocaliu / roz / mov / gri foarte închis (țepi, ziduri, stâlpi, ciocane, bare, dușmani);
 *    culoarea mea (orice skin) nu e niciodată pericol;
 *  - RAMPA galbenă: urc MEREU pe ea când o văd, iar ce e imediat după ea (țepii) nu mă mai atinge — sar;
 *  - obstacolele care SE MIȘCĂ (ciocane, bare, pereți care alunecă): văd încotro merg și fug în partea opusă;
 *  - drumul REAL: pentru fiecare țintă calculez unde voi fi când ajunge fiecare rând la mine (mă pot muta doar atât
 *    de repede) — așa trec printr-un șir de obstacole unul după altul, nu aleg un loc la care nu ajung la timp;
 *  - porțile bune (citite) primesc bonus, marginile drumului penalizare. Jocul e continuu: nu aștept niciodată.
 */
class CountMastersPilot {
    companion object {
        const val COLS = 40
        const val ROWS = 18
    }

    var danger = Array(ROWS) { FloatArray(COLS) }; private set
    var ramp = Array(ROWS) { FloatArray(COLS) }; private set
    var cost = FloatArray(COLS); private set
    var y0 = 0f; var y1 = 0f
    private var target = 0.5f
    var reason = ""; private set
    private var prevCx = FloatArray(ROWS / 3) { Float.NaN }
    private var prevMass = FloatArray(ROWS / 3)
    private var prevT = 0L
    var bandVx = FloatArray(ROWS / 3); private set

    fun step(w: Int, h: Int, hH: FloatArray, hS: FloatArray, hV: FloatArray, me: MarixVision.SelfBlob,
             signs: List<SignToken>, gateGain: (SignToken) -> Double, skip: FloatArray?, selfBuckets: Set<Int> = emptySet(),
             now: Long = 0L, descent: Double = 0.35): Float {
        val mine = BooleanArray(24).also { a -> for (b in selfBuckets) for (k in -1..1) a[(b + k + 24) % 24] = true }
        y0 = max(0.10f, me.yT - 0.50f); y1 = min(0.98f, me.yB)
        val d = Array(ROWS) { FloatArray(COLS) }
        val rp = Array(ROWS) { FloatArray(COLS) }
        val n = Array(ROWS) { IntArray(COLS) }
        val vs = ArrayList<Float>()
        for (y in (me.yT * h).toInt().coerceIn(0, h - 1) until (me.yB * h).toInt().coerceIn(1, h) step 2) for (x in 0 until w step 3) {
            val i = y * w + x; if (hS[i] < 0.25f) vs += hV[i]
        }
        val roadV = if (vs.size > 10) vs.sorted()[vs.size / 2] else 0.8f
        val yy0 = (y0 * h).toInt(); val yy1 = (y1 * h).toInt()
        for (y in yy0 until yy1) {
            val r = (((y - yy0).toFloat() / max(1, yy1 - yy0)) * ROWS).toInt().coerceIn(0, ROWS - 1)
            val fy = y.toFloat() / h
            for (x in 0 until w) {
                val fx = x.toFloat() / w
                if (skip != null && fx in skip[0]..skip[2] && fy in skip[1]..skip[3]) continue
                val c = (fx * COLS).toInt().coerceIn(0, COLS - 1)
                n[r][c]++
                if (fx in me.xL..me.xR && fy in me.yT..me.yB) continue
                val i = y * w + x
                val hh = hH[i]; val s = hS[i]; val v = hV[i]
                if (s >= 0.3f && mine[((hh / 15f).toInt()).coerceIn(0, 23)]) continue
                if (s >= 0.40f && v >= 0.50f && hh in 40f..68f) { rp[r][c] += 1f; continue }     // galben = rampă
                val bad = (s >= 0.38f && v >= 0.25f && (hh < 38f || hh > 255f)) ||                 // roșu, portocaliu, roz, mov
                    (s < 0.25f && v < roadV - 0.28f && v < 0.55f)                                  // gri închis (ciocane, stâlpi)
                if (bad) d[r][c] += 1f
            }
        }
        for (r in 0 until ROWS) for (c in 0 until COLS) if (n[r][c] > 0) { d[r][c] /= n[r][c]; rp[r][c] /= n[r][c] }

        // ---- mișcarea: pe benzi de 3 rânduri, încotro se mută pericolul (ciocane, bare, pereți care alunecă)
        val bands = ROWS / 3
        val dt = if (prevT > 0L) ((now - prevT) / 1000f).coerceIn(0.03f, 0.5f) else 0f
        val vx = FloatArray(bands)
        val cxNow = FloatArray(bands) { Float.NaN }; val massNow = FloatArray(bands)
        for (b in 0 until bands) {
            var m = 0f; var sx = 0f
            for (r in b * 3 until b * 3 + 3) for (c in 0 until COLS) { m += d[r][c]; sx += d[r][c] * (c + 0.5f) / COLS }
            massNow[b] = m
            if (m > 0.3f) cxNow[b] = sx / m
            if (dt > 0f && !cxNow[b].isNaN() && !prevCx[b].isNaN() && abs(m - prevMass[b]) < 0.5f * max(m, prevMass[b])) {
                val v = (cxNow[b] - prevCx[b]) / dt
                if (abs(v) in 0.12f..2.5f) vx[b] = v
            }
        }
        prevCx = cxNow; prevMass = massNow; prevT = now
        // pericolul se întinde în direcția în care se mișcă (unde VA FI când ajunge la mine) => fug în partea opusă
        val dd = Array(ROWS) { d[it].copyOf() }
        for (r in 0 until ROWS) {
            val v = vx[min(bands - 1, r / 3)]; if (v == 0f) continue
            val yr = y0 + (y1 - y0) * (r + 0.5f) / ROWS
            val tArr = (max(0f, me.yT - yr) / descent.toFloat()).coerceIn(0.1f, 1.5f)
            val shiftCols = (v * tArr * COLS).toInt()
            val step = if (shiftCols >= 0) 1 else -1
            for (c in 0 until COLS) if (d[r][c] > 0.02f) {
                var k = 0
                while (abs(k) <= abs(shiftCols) + 3) { val cc = c + k; if (cc in 0 until COLS) dd[r][cc] = max(dd[r][cc], d[r][c]); k += step }
            }
        }
        danger = dd; ramp = rp; bandVx = vx

        // ---- costul unei ținte, pe DRUMUL REAL până acolo
        val lateral = 0.8f
        val half = ((me.xR - me.xL) / 2f * COLS).toInt() + 1
        val rowY = FloatArray(ROWS) { y0 + (y1 - y0) * (it + 0.5f) / ROWS }
        val cst = FloatArray(COLS)
        var rampHits = 0
        for (c in 0 until COLS) {
            val tx = (c + 0.5f) / COLS
            var s = 0f
            var jumpUntil = -1f
            var onRamp = false
            for (r in ROWS - 1 downTo 0) {
                val dist = max(0f, me.yT - rowY[r])
                val t = dist / descent.toFloat()
                val px = me.cx + (tx - me.cx).coerceIn(-lateral * t - 0.02f, lateral * t + 0.02f)
                val pc = (px * COLS).toInt().coerceIn(0, COLS - 1)
                var m = 0f; var rm = 0f
                for (k in pc - half - 1..pc + half + 1) if (k in 0 until COLS) { m = max(m, dd[r][k]); rm += rp[r][k] }
                if (rm / (2 * half + 3) > 0.25f) { onRamp = true; jumpUntil = dist + 0.30f }
                val near = 1f - (dist / 0.5f).coerceIn(0f, 1f)
                val wRow = 0.4f + 2.6f * near * near
                if (onRamp && dist <= jumpUntil) continue
                s += wRow * min(1f, m * 4f)
                val edge = abs(px - 0.5f) + (me.xR - me.xL) / 2f
                if (edge > 0.40f) s += wRow * (edge - 0.40f) * 10f
            }
            if (onRamp) { s -= 8f; rampHits++ }
            cst[c] = s
        }
        for (sg in signs) {
            if (sg.y < y0 - 0.05f || sg.y > me.yT + 0.02f) continue
            val g = gateGain(sg)
            val dist = max(0f, me.yT - sg.y); val t = dist / descent.toFloat()
            for (c in 0 until COLS) {
                val tx = (c + 0.5f) / COLS
                val px = me.cx + (tx - me.cx).coerceIn(-lateral * t, lateral * t)
                if (abs(px - sg.x) < 0.15f) cst[c] -= (g * 4.0).toFloat()
            }
        }
        cost = cst
        var best = 0; var bv = Float.MAX_VALUE
        for (c in 0 until COLS) {
            val x = (c + 0.5f) / COLS
            val v = cst[c] + 0.3f * abs(x - me.cx) + 0.3f * abs(x - target)
            if (v < bv) { bv = v; best = c }
        }
        target = (best + 0.5f) / COLS
        val here = cst[(me.cx * COLS).toInt().coerceIn(0, COLS - 1)]
        val moving = vx.count { it != 0f }
        reason = "Direct: aici ${"%.1f".format(here)}, merg la ${(target * 100).toInt()}% (${"%.1f".format(cst[best])})" +
            (if (rampHits > 0) " · rampă" else "") + (if (moving > 0) " · $moving se mișcă" else "")
        return target
    }
}
