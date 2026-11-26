package ro.aigaming.agent.vision

import android.graphics.Color
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Un interval de culoare HSV: nuanța în grade (0-360), saturația și luminozitatea 0..1. */
data class HsvRange(
    val hMin: Float, val hMax: Float,
    val sMin: Float = 0.35f, val sMax: Float = 1f,
    val vMin: Float = 0.35f, val vMax: Float = 1f,
) {
    fun contains(hsv: FloatArray): Boolean {
        val h = hsv[0]
        val hueOk = if (hMin <= hMax) h in hMin..hMax else (h >= hMin || h <= hMax) // ex: roșu 345..15
        return hueOk && hsv[1] in sMin..sMax && hsv[2] in vMin..vMax
    }
}

/** O „pată” găsită pe ecran. Coordonatele sunt în pixeli REALI ai ecranului. */
data class Blob(val x: Float, val y: Float, val area: Int, val left: Float, val top: Float, val right: Float, val bottom: Float)

/** „Ochii” AI-ului: funcții rapide de analiză a imaginii (fără biblioteci externe). */
object Vision {

    /** Ce parte din ecran s-a schimbat vizibil între două capturi (0 = nimic, 1 = tot). */
    fun diff(a: Frame?, b: Frame?, pixelThreshold: Int = 25): Float {
        if (a == null || b == null || a.width != b.width || a.height != b.height) return 1f
        var changed = 0
        val n = a.pixels.size
        var i = 0
        while (i < n) {
            if (abs(a.gray(i) - b.gray(i)) > pixelThreshold) changed++
            i += 2 // jumătate din pixeli ajung (de 2x mai rapid)
        }
        return changed / (n / 2f)
    }

    /** Amprentă vizuală de 64 biți: ecrane asemănătoare => amprente apropiate. */
    fun dhash(f: Frame): Long {
        val cols = 9
        val rows = 8
        val g = Array(rows) { IntArray(cols) }
        for (r in 0 until rows) for (c in 0 until cols) {
            val x0 = c * f.width / cols
            val x1 = max(x0 + 1, (c + 1) * f.width / cols)
            val y0 = r * f.height / rows
            val y1 = max(y0 + 1, (r + 1) * f.height / rows)
            var sum = 0L
            var cnt = 0
            var y = y0
            while (y < y1) {
                var x = x0
                while (x < x1) {
                    sum += f.gray(y * f.width + x); cnt++; x += 2
                }
                y += 2
            }
            g[r][c] = (sum / max(1, cnt)).toInt()
        }
        var h = 0L
        for (r in 0 until rows) for (c in 0 until cols - 1) {
            h = (h shl 1) or (if (g[r][c + 1] > g[r][c]) 1L else 0L)
        }
        return h
    }

    fun hamming(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)

    fun isBlack(f: Frame): Boolean {
        var sum = 0L
        var i = 0
        while (i < f.pixels.size) { sum += f.gray(i); i += 7 }
        return sum / (f.pixels.size / 7f) < 8
    }

    /** Găsește pete de culoare (ținte, pericole, butoane colorate). Sortate după mărime. */
    fun findBlobs(f: Frame, ranges: List<HsvRange>, minAreaFraction: Float = 0.002f,
                  topIgnore: Float = 0f, bottomIgnore: Float = 0f): List<Blob> {
        if (ranges.isEmpty()) return emptyList()
        val w = f.width
        val h = f.height
        val mask = BooleanArray(w * h)
        val hsv = FloatArray(3)
        val y0 = (h * topIgnore).toInt()
        val y1 = (h * (1f - bottomIgnore)).toInt()
        for (y in y0 until y1) for (x in 0 until w) {
            val i = y * w + x
            Color.colorToHSV(f.pixels[i], hsv)
            for (r in ranges) if (r.contains(hsv)) { mask[i] = true; break }
        }
        return components(mask, w, h, max(4, (minAreaFraction * w * h).toInt()), Int.MAX_VALUE, f)
    }

    /**
     * Găsește zone care ARATĂ a butoane sau obiecte apăsabile, fără să cunoască jocul:
     * zone colorate intens + zone cu multe margini (text, contururi).
     */
    fun findInteractive(f: Frame, maxItems: Int = 30): List<Blob> {
        val w = f.width
        val h = f.height
        val total = w * h
        // 1) zone colorate intens
        val vivid = BooleanArray(total)
        val hsv = FloatArray(3)
        for (i in 0 until total) {
            Color.colorToHSV(f.pixels[i], hsv)
            vivid[i] = hsv[1] > 0.45f && hsv[2] > 0.45f
        }
        val out = ArrayList<Blob>()
        out += components(vivid, w, h, (total * 0.003f).toInt(), (total * 0.3f).toInt(), f)
        // 2) zone cu margini (text / contururi): densitatea marginilor pe o grilă
        val gx = 8
        val gy = 14
        val density = Array(gy) { FloatArray(gx) }
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x
            val e = abs(f.gray(i + 1) - f.gray(i - 1)) + abs(f.gray(i + w) - f.gray(i - w))
            if (e > 60) density[min(gy - 1, y * gy / h)][min(gx - 1, x * gx / w)] += 1f
        }
        val cellArea = total.toFloat() / (gx * gy)
        for (r in 1 until gy) for (c in 0 until gx) {   // rândul 0 = bara de stare
            val d = density[r][c] / cellArea
            if (d > 0.08f) {
                val cx = (c + 0.5f) * w / gx
                val cy = (r + 0.5f) * h / gy
                out += Blob(f.toScreenX(cx), f.toScreenY(cy), (d * 1000).toInt(),
                    f.toScreenX(c.toFloat() * w / gx), f.toScreenY(r.toFloat() * h / gy),
                    f.toScreenX((c + 1f) * w / gx), f.toScreenY((r + 1f) * h / gy))
            }
        }
        // ignorăm bara de stare a telefonului (sus)
        return out.filter { it.y > f.screenHeight * 0.04f }.sortedByDescending { it.area }.take(maxItems)
    }

    /** Etichetează zonele conectate dintr-o mască (algoritm flood-fill iterativ). */
    private fun components(mask: BooleanArray, w: Int, h: Int, minArea: Int, maxArea: Int, f: Frame): List<Blob> {
        val seen = BooleanArray(mask.size)
        val stack = IntArray(mask.size)
        val blobs = ArrayList<Blob>()
        for (start in mask.indices) {
            if (!mask[start] || seen[start]) continue
            var sp = 0
            stack[sp++] = start
            seen[start] = true
            var area = 0
            var sx = 0L
            var sy = 0L
            var minX = w; var minY = h; var maxX = 0; var maxY = 0
            while (sp > 0) {
                val i = stack[--sp]
                val x = i % w
                val y = i / w
                area++; sx += x; sy += y
                if (x < minX) minX = x; if (x > maxX) maxX = x
                if (y < minY) minY = y; if (y > maxY) maxY = y
                if (x > 0) { val j = i - 1; if (mask[j] && !seen[j]) { seen[j] = true; stack[sp++] = j } }
                if (x < w - 1) { val j = i + 1; if (mask[j] && !seen[j]) { seen[j] = true; stack[sp++] = j } }
                if (y > 0) { val j = i - w; if (mask[j] && !seen[j]) { seen[j] = true; stack[sp++] = j } }
                if (y < h - 1) { val j = i + w; if (mask[j] && !seen[j]) { seen[j] = true; stack[sp++] = j } }
            }
            if (area in minArea..maxArea) {
                blobs += Blob(
                    f.toScreenX(sx.toFloat() / area), f.toScreenY(sy.toFloat() / area), area,
                    f.toScreenX(minX.toFloat()), f.toScreenY(minY.toFloat()),
                    f.toScreenX(maxX + 1f), f.toScreenY(maxY + 1f),
                )
            }
        }
        return blobs.sortedByDescending { it.area }
    }
}
