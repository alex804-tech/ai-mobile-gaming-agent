package ro.aigaming.agent.brain

import ro.aigaming.agent.marix.MarixVision
import ro.aigaming.agent.marix.SignToken
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Pilotul DIRECT pentru Count Masters (scris de mână, la cererea utilizatorului): nu ghicește „ce e un lucru”,
 * se uită la PIXELI. Pe drumul din fața mea, tot ce e roșu / portocaliu / roz / mov / foarte închis la culoare e
 * pericol (țepi, ziduri, stâlpi, ciocane, ferăstraie, dușmani); verdele (eu), turcoazul/albastrul deschis (porți),
 * galbenul (rampe) și drumul în sine nu sunt. Apoi aleg coloana în care mulțimea mea trece prin cel mai puțin pericol,
 * cu bonus pentru porțile bune (citite cu OCR) și penalizare pentru margini.
 */
class CountMastersPilot {
    companion object {
        const val COLS = 40
        const val ROWS = 18
    }

    /** harta pericolului de la ultimul pas: [rând][coloană] 0..1 (pentru „ochi”) */
    var danger = Array(ROWS) { FloatArray(COLS) }; private set
    var cost = FloatArray(COLS); private set
    var y0 = 0f; var y1 = 0f
    private var target = 0.5f
    var reason = ""; private set

    fun step(w: Int, h: Int, hH: FloatArray, hS: FloatArray, hV: FloatArray, me: MarixVision.SelfBlob,
             signs: List<SignToken>, gateGain: (SignToken) -> Double, skip: FloatArray?, selfBuckets: Set<Int> = emptySet()): Float {
        // culoarea MEA (skinul se poate schimba: verde, roz, mov…) nu e niciodată pericol — nici stropii oamenilor mei
        val mine = BooleanArray(24).also { a -> for (b in selfBuckets) for (k in -1..1) a[(b + k + 24) % 24] = true }
        // zona privită: de la ~0,42 ecrane în fața mea până la baza mea (ce mă atinge ACUM contează și el)
        y0 = max(0.12f, me.yT - 0.42f); y1 = min(0.98f, me.yB)
        val d = Array(ROWS) { FloatArray(COLS) }
        val n = Array(ROWS) { IntArray(COLS) }
        // luminozitatea drumului: mediana pixelilor nesaturați din jurul meu (pentru „foarte închis” = ciocane, stâlpi gri)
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
                val c = ((fx) * COLS).toInt().coerceIn(0, COLS - 1)
                n[r][c]++
                // eu (mulțimea verde) — nu e pericol
                if (fx in me.xL..me.xR && fy in me.yT..me.yB) continue
                val i = y * w + x
                val hh = hH[i]; val s = hS[i]; val v = hV[i]
                if (s >= 0.3f && mine[((hh / 15f).toInt()).coerceIn(0, 23)]) continue
                val bad = when {
                    s >= 0.38f && v >= 0.25f && (hh < 40f || hh > 255f) -> true        // roșu, portocaliu, roz, mov, magenta
                    s < 0.25f && v < roadV - 0.28f && v < 0.55f -> true                  // gri închis / negru (ciocane, stâlpi)
                    else -> false
                }
                if (bad) d[r][c] += 1f
            }
        }
        for (r in 0 until ROWS) for (c in 0 until COLS) d[r][c] = if (n[r][c] > 0) d[r][c] / n[r][c] else 0f
        danger = d

        // costul pentru „centrul mulțimii în coloana c”: pericolul de sub toată lățimea mea (+ o margine), mai greu aproape
        val half = ((me.xR - me.xL) / 2f * COLS).toInt() + 1
        val cst = FloatArray(COLS)
        for (c in 0 until COLS) {
            var s = 0f
            for (r in 0 until ROWS) {
                val near = r.toFloat() / (ROWS - 1)                 // 0 = departe, 1 = chiar la mine
                val wRow = 0.4f + 2.6f * near * near
                var m = 0f
                for (k in c - half - 1..c + half + 1) if (k in 0 until COLS) m = max(m, d[r][k])
                s += wRow * min(1f, m * 4f)                          // ~25% pixeli roșii într-o celulă = plin de pericol
            }
            // marginile drumului: mulțimea cade
            val edge = abs((c + 0.5f) / COLS - 0.5f) + (me.xR - me.xL) / 2f
            if (edge > 0.40f) s += (edge - 0.40f) * 40f
            cst[c] = s
        }
        // porțile bune din față: bonus pe coloanele lor (dacă le-am citit)
        for (sg in signs) {
            if (sg.y < y0 - 0.05f || sg.y > me.yT + 0.02f) continue
            val g = gateGain(sg)
            val a = ((sg.x - 0.16f) * COLS).toInt(); val b = ((sg.x + 0.16f) * COLS).toInt()
            for (c in a..b) if (c in 0 until COLS) cst[c] -= (g * 3.0).toFloat()
        }
        cost = cst
        // alegerea: costul cel mai mic; puțină inerție (să nu tremure) și mișcarea costă puțin
        var best = 0; var bv = Float.MAX_VALUE
        for (c in 0 until COLS) {
            val x = (c + 0.5f) / COLS
            val v = cst[c] + 0.6f * abs(x - me.cx) + 0.3f * abs(x - target)
            if (v < bv) { bv = v; best = c }
        }
        target = (best + 0.5f) / COLS
        val here = cst[(me.cx * COLS).toInt().coerceIn(0, COLS - 1)]
        reason = "Direct: pericol aici ${"%.1f".format(here)}, cel mai sigur la ${(target * 100).toInt()}% (${"%.1f".format(cst[best])})"
        return target
    }
}
