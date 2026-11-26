package ro.aigaming.agent.vision

import android.graphics.Bitmap
import android.graphics.Color

/**
 * O captură de ecran micșorată, pregătită pentru analiză rapidă.
 *
 * Lucrăm pe o imagine mică (ex: 180 px lățime) ca analiza să dureze milisecunde,
 * dar ținem minte scara ca să transformăm coordonatele înapoi în pixelii reali
 * ai ecranului (pentru atingeri).
 */
class Frame(
    val width: Int,
    val height: Int,
    val pixels: IntArray,          // ARGB, rând după rând
    val screenWidth: Int,          // rezoluția reală a ecranului
    val screenHeight: Int,
    val timestamp: Long,
    val bitmap: Bitmap,            // imaginea completă (pentru VLM și LIVE SCREEN)
) {
    val scaleX: Float get() = screenWidth.toFloat() / width
    val scaleY: Float get() = screenHeight.toFloat() / height

    fun toScreenX(x: Float): Float = x * scaleX
    fun toScreenY(y: Float): Float = y * scaleY

    fun gray(i: Int): Int {
        val p = pixels[i]
        return (Color.red(p) * 299 + Color.green(p) * 587 + Color.blue(p) * 114) / 1000
    }

    companion object {
        const val ANALYSIS_WIDTH = 180

        fun from(bitmap: Bitmap, screenWidth: Int, screenHeight: Int, timestamp: Long): Frame {
            val landscape = bitmap.width > bitmap.height
            val w = if (landscape) ANALYSIS_WIDTH * 2 else ANALYSIS_WIDTH
            val h = (bitmap.height.toFloat() * w / bitmap.width).toInt().coerceAtLeast(1)
            val small = Bitmap.createScaledBitmap(bitmap, w, h, true)
            val px = IntArray(w * h)
            small.getPixels(px, 0, w, 0, 0, w, h)
            if (small !== bitmap) small.recycle()
            return Frame(w, h, px, screenWidth, screenHeight, timestamp, bitmap)
        }
    }
}
