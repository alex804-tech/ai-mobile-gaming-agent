package ro.aigaming.agent.marix

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Vederea de bază a MARIX, fără nimic specific vreunui joc: culori, pete de culoare, „eu”, lucruri.
 * Lucrează pe imaginea mică de analiză (HSV pe pixel). Toate coordonatele întoarse sunt 0..1.
 */
object MarixVision {

    fun computeHsv(px: IntArray, hH: FloatArray, hS: FloatArray, hV: FloatArray) {
        for (i in px.indices) {
            val c = px[i]
            val r = ((c shr 16) and 0xff) / 255f
            val g = ((c shr 8) and 0xff) / 255f
            val b = (c and 0xff) / 255f
            val mx = max(r, max(g, b)); val mn = min(r, min(g, b)); val d = mx - mn
            var hue = when {
                d == 0f -> 0f
                mx == r -> 60f * (((g - b) / d) % 6f)
                mx == g -> 60f * (((b - r) / d) + 2f)
                else -> 60f * (((r - g) / d) + 4f)
            }
            if (hue < 0f) hue += 360f
            hH[i] = hue; hS[i] = if (mx == 0f) 0f else d / mx; hV[i] = mx
        }
    }

    private fun colored(i: Int, hS: FloatArray, hV: FloatArray) = hS[i] >= 0.35f && hV[i] >= 0.35f

    /** Pentru MarixSelf: câți pixeli are fiecare nuanță (15°) în partea de jos și unde e centrul ei. */
    fun hueStats(w: Int, h: Int, hH: FloatArray, hS: FloatArray, hV: FloatArray, skip: FloatArray? = null): MarixSelf.HueStats {
        val count = IntArray(MarixSelf.FEATURES)
        val sx = DoubleArray(MarixSelf.FEATURES)
        var total = 0
        val by = MarixSelf.BAND_Y
        for (band in 0 until MarixSelf.BANDS) for (y in (h * by[band]).toInt() until (h * by[band + 1]).toInt()) for (x in 0 until w) {
            val i = y * w + x
            if (!colored(i, hS, hV)) continue
            if (skip != null && x.toFloat() / w in skip[0]..skip[2] && y.toFloat() / h in skip[1]..skip[3]) continue
            val f = (hH[i] / 15f).toInt().coerceIn(0, MarixSelf.BUCKETS - 1) * MarixSelf.BANDS + band
            count[f]++; sx[f] += x.toDouble(); total++
        }
        val cx = FloatArray(MarixSelf.FEATURES) { if (count[it] > 0) (sx[it] / count[it] / w).toFloat() else 0f }
        return MarixSelf.HueStats(count, cx, total)
    }

    data class SelfBlob(val cx: Float, val xL: Float, val xR: Float, val yT: Float, val yB: Float, val area: Int)

    /** Găsește „eu” (pixelii culorilor pe care le controlez) — grupul cel mai mare, sau cel de lângă poziția anterioară. */
    fun findSelf(w: Int, h: Int, hH: FloatArray, hS: FloatArray, hV: FloatArray, buckets: Set<Int>,
                 prevX: Float?, skip: FloatArray? = null, band: Int = 1): SelfBlob? {
        if (buckets.isEmpty()) return null
        val mask = BooleanArray(w * h)
        // caut în banda mea, cu puțină toleranță
        // caut de la banda mea în jos (mulțimea poate urca/coborî pe ecran de la un nivel la altul)
        val y0 = (h * minOf(MarixSelf.BAND_Y[band] - 0.08f, 0.3f)).toInt().coerceAtLeast(0)
        val y1 = (h * 0.97f).toInt().coerceAtMost(h)
        for (y in y0 until y1) for (x in 0 until w) {
            val i = y * w + x
            if (!colored(i, hS, hV)) continue
            if (skip != null && x.toFloat() / w in skip[0]..skip[2] && y.toFloat() / h in skip[1]..skip[3]) continue
            if ((hH[i] / 15f).toInt().coerceIn(0, MarixSelf.BUCKETS - 1) in buckets) mask[i] = true
        }
        val comps = components(mask, w, h, 4)
        if (comps.isEmpty()) return null
        val biggest = comps.maxOf { it[4] }
        val main = comps.filter { it[4] >= biggest * 0.5f }.minByOrNull {
            if (prevX == null) -it[4].toFloat() else abs((it[0] + it[2]) / 2f / w - prevX)
        }!!
        // o mulțime de oameni = multe pete apropiate: le unim
        var l = main[0]; var t = main[1]; var r = main[2]; var b = main[3]; var area = main[4]
        for (c in comps) {
            if (c === main) continue
            val near = c[0] <= r + w * 0.08f && c[2] >= l - w * 0.08f && c[1] <= b + h * 0.05f && c[3] >= t - h * 0.05f
            if (near) { l = min(l, c[0]); t = min(t, c[1]); r = max(r, c[2]); b = max(b, c[3]); area += c[4] }
        }
        if (area < w * h * 0.0006f) return null
        // o mulțime nu acoperă tot ecranul: o pată de la o margine la alta (mare, iarbă, cer) e fundal, nu „eu”
        if (r - l > w * 0.85f || area > w * h * 0.22f) return null
        return SelfBlob((l + r + 1) / 2f / w, l.toFloat() / w, (r + 1f) / w, t.toFloat() / h, (b + 1f) / h, area)
    }

    /**
     * Lucrurile din fața mea: pete de aceeași culoare (12 nuanțe de câte 30°), fără „eu” și fără fundalul uriaș.
     * Tipul = culoare + formă („c9i” = mov, înalt). MARIX nu știe ce sunt — învață din atingeri.
     */
    fun things(w: Int, h: Int, hH: FloatArray, hS: FloatArray, hV: FloatArray, selfBuckets: Set<Int>,
               self: SelfBlob, skip: FloatArray? = null): List<SeenThing> {
        val y0 = (h * 0.08f).toInt()
        val y1 = min(h, (self.yB * h).toInt() + 1)
        if (y1 <= y0) return emptyList()
        // luminozitatea drumului (fundalul nesaturat din dreptul meu) — ce e mult mai închis decât el e un obiect gri
        val vs = ArrayList<Float>()
        for (y in (self.yT * h).toInt().coerceIn(0, h - 1) until (self.yB * h).toInt().coerceIn(1, h)) for (x in 0 until w step 2) {
            val i = y * w + x
            if (hS[i] < 0.2f) vs += hV[i]
        }
        val roadV = if (vs.size > 20) vs.sorted()[vs.size / 2] else -1f
        val label = IntArray(w * h) { -1 }
        for (y in y0 until y1) for (x in 0 until w) {
            val i = y * w + x
            if (!colored(i, hS, hV)) {
                if (roadV > 0f && hS[i] < 0.25f && hV[i] < roadV - 0.2f) {
                    if (skip == null || !(x.toFloat() / w in skip[0]..skip[2] && y.toFloat() / h in skip[1]..skip[3])) label[i] = 12
                }
                continue
            }
            if (skip != null && x.toFloat() / w in skip[0]..skip[2] && y.toFloat() / h in skip[1]..skip[3]) continue
            val lab = (hH[i] / 30f).toInt().coerceIn(0, 11)
            // culorile care seamănă cu mine (aceeași nuanță largă) sunt bucăți din mine, nu lucruri
            if (lab * 2 in selfBuckets || lab * 2 + 1 in selfBuckets) continue
            label[i] = lab
        }
        val regionArea = (y1 - y0) * w
        val seen = BooleanArray(w * h)
        val stack = IntArray(w * h)
        val out = ArrayList<Pair<SeenThing, Int>>()
        for (s in 0 until w * h) {
            val lab = label[s]
            if (lab < 0 || seen[s]) continue
            var sp = 0; stack[sp++] = s; seen[s] = true
            var a = 0; var minX = w; var minY = h; var maxX = 0; var maxY = 0
            while (sp > 0) {
                val i = stack[--sp]; val x = i % w; val y = i / w
                a++
                if (x < minX) minX = x; if (x > maxX) maxX = x; if (y < minY) minY = y; if (y > maxY) maxY = y
                if (x > 0 && label[i - 1] == lab && !seen[i - 1]) { seen[i - 1] = true; stack[sp++] = i - 1 }
                if (x < w - 1 && label[i + 1] == lab && !seen[i + 1]) { seen[i + 1] = true; stack[sp++] = i + 1 }
                if (y > 0 && label[i - w] == lab && !seen[i - w]) { seen[i - w] = true; stack[sp++] = i - w }
                if (y < h - 1 && label[i + w] == lab && !seen[i + w]) { seen[i + w] = true; stack[sp++] = i + w }
            }
            if (a < 10 || a > regionArea * 0.25f) continue
            val bw = maxX - minX + 1; val bh = maxY - minY + 1
            if (bw > w * 0.9f) continue // de la o margine la alta: decor/fundal
            // tipul = culoarea + forma grosieră care NU se schimbă cu perspectiva: „lat” (zid, bloc, bară: de 3× mai lat
            // decât înalt) sau nu. Aceeași culoare poate fi lucruri foarte diferite (dușmani roșii vs. ziduri roșii).
            val wide = bw >= 3 * bh
            // a doua culoare din interior: un ferăstrău albastru are miez ROȘU, o poartă albastră nu — aceeași culoare
            // de bază, lucruri complet diferite (unul te taie, celălalt îți dă oameni)
            var inner = -1
            if (bw * bh >= 40) {
                val cnt = IntArray(13)
                for (y in minY..maxY) for (x in minX..maxX) { val l2 = label[y * w + x]; if (l2 >= 0 && l2 != lab) cnt[l2]++ }
                val k = cnt.indices.maxByOrNull { cnt[it] }!!
                if (cnt[k] >= max(6, (bw * bh * 0.04f).toInt()) && cnt[k] < a) inner = k
            }
            val base = if (lab == 12) "g0" else "c$lab"
            out += SeenThing(base + (if (inner >= 0) "+" + (if (inner == 12) "g" else "$inner") else "") + (if (wide) "l" else ""), minX.toFloat() / w, (maxX + 1f) / w, minY.toFloat() / h, (maxY + 1f) / h) to a
        }
        return out.sortedByDescending { it.second }.take(40).map { it.first }
    }

    /** „Paleta” unui ecran (12 nuanțe + nesaturat) — identitatea ecranelor fără text. */
    fun palette(w: Int, h: Int, hH: FloatArray, hS: FloatArray, hV: FloatArray): FloatArray {
        val p = FloatArray(13)
        var n = 0
        var i = 0
        while (i < w * h) {
            if (hS[i] >= 0.3f && hV[i] >= 0.3f) p[(hH[i] / 30f).toInt().coerceIn(0, 11)]++ else p[12]++
            n++; i += 2
        }
        if (n > 0) for (k in p.indices) p[k] /= n
        return p
    }

    /** Componente conectate: [minX, minY, maxX, maxY, arie]. */
    fun components(mask: BooleanArray, w: Int, h: Int, minArea: Int): List<IntArray> {
        val seen = BooleanArray(mask.size)
        val stack = IntArray(mask.size)
        val out = ArrayList<IntArray>()
        for (s in mask.indices) {
            if (!mask[s] || seen[s]) continue
            var sp = 0; stack[sp++] = s; seen[s] = true
            var a = 0; var minX = w; var minY = h; var maxX = 0; var maxY = 0
            while (sp > 0) {
                val i = stack[--sp]; val x = i % w; val y = i / w
                a++
                if (x < minX) minX = x; if (x > maxX) maxX = x; if (y < minY) minY = y; if (y > maxY) maxY = y
                if (x > 0 && mask[i - 1] && !seen[i - 1]) { seen[i - 1] = true; stack[sp++] = i - 1 }
                if (x < w - 1 && mask[i + 1] && !seen[i + 1]) { seen[i + 1] = true; stack[sp++] = i + 1 }
                if (y > 0 && mask[i - w] && !seen[i - w]) { seen[i - w] = true; stack[sp++] = i - w }
                if (y < h - 1 && mask[i + w] && !seen[i + w]) { seen[i + w] = true; stack[sp++] = i + w }
            }
            if (a >= minArea) out += intArrayOf(minX, minY, maxX, maxY, a)
        }
        return out
    }

    /** Un semn = un simbol + un număr („+20”, „x3”). Nu știm ce înseamnă simbolul — doar că e un semn. */
    private val SIGN = Regex("^([^0-9\\s])\\s?([0-9]{1,3})$")

    fun parseSign(text: String): Pair<Char, Int>? {
        val m = SIGN.matchEntire(text.trim()) ?: return null
        val sym = m.groupValues[1][0].uppercaseChar()
        val n = m.groupValues[2].toIntOrNull() ?: return null
        if (n <= 0) return null
        return sym to n
    }
}
