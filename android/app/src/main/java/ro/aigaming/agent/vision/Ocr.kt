package ro.aigaming.agent.vision

import android.graphics.Bitmap
import android.graphics.Rect
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.TimeUnit

/** Un cuvânt sau un rând citit de pe ecran. Coordonatele sunt în pixelii imaginii primite. */
data class OcrWord(val text: String, val box: Rect, val isLine: Boolean)

/**
 * Citirea textului de pe ecran (ML Kit, direct pe telefon, fără internet).
 * Folosit pentru numerele de pe porți, mărimea mulțimii și butoane ca „NEXT LEVEL”.
 */
class Ocr {
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    /** Citește textul (blocant; se apelează dintr-un fir de fundal). */
    fun read(bmp: Bitmap): List<OcrWord> {
        val result = Tasks.await(recognizer.process(InputImage.fromBitmap(bmp, 0)), 3, TimeUnit.SECONDS)
        val out = ArrayList<OcrWord>()
        for (block in result.textBlocks) for (line in block.lines) {
            val lb = line.boundingBox ?: continue
            out += OcrWord(line.text, lb, true)
            for (el in line.elements) {
                val eb = el.boundingBox ?: continue
                out += OcrWord(el.text, eb, false)
            }
        }
        return out
    }

    fun close() = recognizer.close()

    companion object {
        /**
         * Imagine cu contrast mărit pentru textul alb de pe porțile colorate:
         * pixelii albi/foarte deschiși (text) devin negri, restul alb.
         * [satMax] controlează cât de „alb” trebuie să fie un pixel ca să fie considerat text.
         */
        fun enhanceWhiteText(src: Bitmap, top: Int, bottom: Int, satMax: Float, scale: Float = 1f): Bitmap {
            val w = src.width
            val h = (bottom - top).coerceAtLeast(1)
            val px = IntArray(w * h)
            src.getPixels(px, 0, w, 0, top, w, h)
            for (i in px.indices) {
                val c = px[i]
                val r = (c shr 16) and 0xff
                val g = (c shr 8) and 0xff
                val b = c and 0xff
                val mx = maxOf(r, g, b)
                val mn = minOf(r, g, b)
                val s = if (mx == 0) 0f else (mx - mn).toFloat() / mx
                val v = mx / 255f
                px[i] = if (s < satMax && v > 0.88f) 0xff000000.toInt() else 0xffffffff.toInt()
            }
            val out = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
            if (scale == 1f) return out
            val scaled = Bitmap.createScaledBitmap(out, (w * scale).toInt(), (h * scale).toInt(), false)
            out.recycle()
            return scaled
        }
    }
}
