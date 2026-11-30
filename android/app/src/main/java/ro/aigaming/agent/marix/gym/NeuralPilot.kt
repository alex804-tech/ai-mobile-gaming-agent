package ro.aigaming.agent.marix.gym

import ro.aigaming.agent.marix.RunnerObs
import ro.aigaming.agent.marix.SeenThing
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * Pilotul neuronal: o rețea mică (2 straturi) antrenată în sală prin încercare și eroare (PPO), fără nicio regulă:
 * vede grila drumului (ce culori/forme/numere/semne sunt unde, acum și acum 150 ms) și alege unde să fie (9 ținte).
 *
 * Trăsăturile de aici TREBUIE să fie identice cu cele din antrenare (nn/crowdsim.py → grid()).
 */
class NeuralPilot(bytes: ByteArray) {
    companion object {
        const val LANES = 16
        const val ROWS = 12
        const val ROW_H = 0.06f
        const val NCH = 20
        const val GRID = NCH * ROWS * LANES
        const val FEAT = GRID * 2 + 4
        const val SYMS = "+X-÷"
        val ACTS = FloatArray(9) { 0.1f + it * 0.1f }

        fun colorIndex(t: String): Int {
            if (t.startsWith("g")) return 12
            return t.drop(1).takeWhile { it.isDigit() }.toIntOrNull() ?: 0
        }

        private fun carrierOf(things: List<SeenThing>, sx: Float, sy: Float): SeenThing? =
            things.filter { sx in it.xL - 0.02f..it.xR + 0.02f && sy in it.yT - 0.04f..it.yB + 0.04f }.minByOrNull { it.xR - it.xL }

        /** grila [canal][rând][culoar], aplatizată în aceeași ordine ca numpy (C-order) */
        fun grid(o: RunnerObs, count: Int): FloatArray {
            val g = FloatArray(GRID)
            fun set(ch: Int, r0: Int, r1: Int, a: Int, b: Int, v: Float) {
                for (r in r0..r1) for (l in a..b) g[(ch * ROWS + r) * LANES + l] = v
            }
            val lc = ln(count + 1.0)
            val carriers = ArrayList<SeenThing>()
            for (s in o.signs) {
                val c = carrierOf(o.things, s.x, s.y)
                val xL: Float; val xR: Float; val yB: Float
                if (c != null) { carriers += c; xL = c.xL; xR = c.xR; yB = c.yB } else { xL = s.x - 0.12f; xR = s.x + 0.12f; yB = s.y + 0.03f }
                val si = SYMS.indexOf(s.sym)
                if (si < 0) continue
                val ri = floor((o.selfTop - yB) / ROW_H).toInt()
                if (ri < 0 || ri >= ROWS) continue
                val a = max(0, (xL * LANES).toInt()); val b = min(LANES - 1, (xR * LANES).toInt())
                if (b < a) continue
                set(16 + si, ri, ri, a, b, (ln(s.n + 1.0) / 4.0).toFloat())
            }
            for (t in o.things) {
                if (carriers.any { it === t }) continue
                var r0 = floor((o.selfTop - t.yB) / ROW_H).toInt(); var r1 = floor((o.selfTop - t.yT) / ROW_H).toInt()
                if (r1 < 0 || r0 >= ROWS) continue
                r0 = max(0, r0); r1 = min(ROWS - 1, r1)
                val a = max(0, (t.xL * LANES).toInt()); val b = min(LANES - 1, (t.xR * LANES).toInt())
                if (b < a) continue
                set(colorIndex(t.type), r0, r1, a, b, 1f)
                val rest = t.type.drop(1).dropWhile { it.isDigit() }
                if ('+' in rest) set(13, r0, r1, a, b, 1f)
                if ('l' in rest.replace(Regex("\\+(g|\\d+)"), "")) set(14, r0, r1, a, b, 1f)
                t.num?.let { n -> set(15, r0, r1, a, b, (ln(n + 1.0) - lc).coerceIn(-2.0, 2.0).toFloat()) }
            }
            return g
        }
    }

    private val w1: FloatArray; private val b1: FloatArray
    private val w2: FloatArray; private val b2: FloatArray
    private val wp: FloatArray; private val bp: FloatArray
    private val h1n: Int; private val h2n: Int

    init {
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        h1n = bb.int; h2n = bb.int
        fun read(n: Int) = FloatArray(n) { bb.float }
        w1 = read(h1n * FEAT); b1 = read(h1n)
        w2 = read(h2n * h1n); b2 = read(h2n)
        wp = read(9 * h2n); bp = read(9)
    }

    private var prev: FloatArray? = null
    private var lastCount = 10
    private var tick = 0
    private var target = 0.5f
    var lastLogits = FloatArray(9); private set

    fun reset() { prev = null; tick = 0; target = 0.5f }

    /** Unde să fiu (0..1). Decide o dată la 3 pași (150 ms), ca la antrenare. */
    fun step(o: RunnerObs): Float {
        o.count?.let { lastCount = it }
        if (tick++ % 3 != 0) return target
        val g = grid(o, lastCount)
        val p = prev ?: g
        prev = g
        val x = FloatArray(FEAT)
        System.arraycopy(g, 0, x, 0, GRID); System.arraycopy(p, 0, x, GRID, GRID)
        x[GRID * 2] = o.selfX; x[GRID * 2 + 1] = o.selfHalfW * 4f
        x[GRID * 2 + 2] = (ln(lastCount + 1.0) / 6.0).toFloat(); x[GRID * 2 + 3] = 1f
        val h1 = FloatArray(h1n)
        for (i in 0 until h1n) {
            var s = b1[i]; val off = i * FEAT
            for (j in 0 until FEAT) { val v = x[j]; if (v != 0f) s += w1[off + j] * v }
            h1[i] = if (s > 0f) s else 0f
        }
        val h2 = FloatArray(h2n)
        for (i in 0 until h2n) { var s = b2[i]; val off = i * h1n; for (j in 0 until h1n) s += w2[off + j] * h1[j]; h2[i] = if (s > 0f) s else 0f }
        var best = 0; var bv = Float.NEGATIVE_INFINITY
        for (k in 0 until 9) {
            var s = bp[k]; val off = k * h2n; for (j in 0 until h2n) s += wp[off + j] * h2[j]
            lastLogits[k] = s
            if (s > bv) { bv = s; best = k }
        }
        target = ACTS[best]
        return target
    }
}
