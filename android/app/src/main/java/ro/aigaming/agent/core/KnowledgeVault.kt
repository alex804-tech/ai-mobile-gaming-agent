package ro.aigaming.agent.core

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * „Seiful” MARIX: tot ce a învățat (pentru toate jocurile) într-un singur fișier, ca să NU se piardă dacă
 * aplicația e ștearsă. Se poate pune pe laptop / server și încărca înapoi — atunci MARIX învață doar jocurile noi.
 *
 * - copie automată în Download/MARIX/marix-cunostinte.json (rămâne după dezinstalare);
 * - export / import manual prin alegătorul de fișiere al telefonului.
 */
object KnowledgeVault {
    const val FORMAT = "MARIX-VAULT-1"
    const val FILE_NAME = "marix-cunostinte.json"
    @Volatile var lastAutoBackup = ""
        private set

    private fun gamesDir(ctx: Context) = File(ctx.filesDir, "games").apply { mkdirs() }

    /** Tot ce știe MARIX, ca text JSON. */
    fun exportAll(ctx: Context): String {
        val games = JSONObject()
        gamesDir(ctx).listFiles { f -> f.name.endsWith(".json") }?.forEach { f ->
            runCatching { games.put(f.name.removeSuffix(".json"), JSONObject(f.readText())) }
        }
        return JSONObject()
            .put("format", FORMAT)
            .put("created", SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date()))
            .put("app", FlightRecorder.appVersion(ctx))
            .put("games", games)
            .toString(1)
    }

    /** Încarcă un seif. Jocurile din fișier înlocuiesc memoria actuală a acelor jocuri. Întoarce câte jocuri a încărcat. */
    fun importAll(ctx: Context, text: String): Int {
        val root = JSONObject(text)
        require(root.optString("format") == FORMAT) { "Fișierul nu e un seif MARIX." }
        val games = root.getJSONObject("games")
        var n = 0
        for (k in games.keys()) {
            val safe = k.replace(Regex("[^\\w.-]"), "_")
            val f = File(gamesDir(ctx), "$safe.json")
            val tmp = File(f.path + ".tmp")
            tmp.writeText(games.getJSONObject(k).toString())
            tmp.renameTo(f)
            n++
        }
        return n
    }

    /** Copie automată în Download/MARIX (Android 10+), suprascrisă de fiecare dată. */
    fun autoBackup(ctx: Context): Boolean {
        val data = exportAll(ctx).toByteArray()
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                val cr = ctx.contentResolver
                val coll = MediaStore.Downloads.EXTERNAL_CONTENT_URI
                val rel = Environment.DIRECTORY_DOWNLOADS + "/MARIX/"
                var uri: Uri? = null
                cr.query(coll, arrayOf(MediaStore.MediaColumns._ID),
                    "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=?",
                    arrayOf(FILE_NAME, rel), null)?.use { c ->
                    if (c.moveToFirst()) uri = Uri.withAppendedPath(coll, c.getLong(0).toString())
                }
                if (uri == null) {
                    uri = cr.insert(coll, ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, FILE_NAME)
                        put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
                        put(MediaStore.MediaColumns.RELATIVE_PATH, rel)
                    })
                }
                val u = uri ?: return false
                cr.openOutputStream(u, "wt")?.use { it.write(data) } ?: return false
            } else {
                val dir = File(ctx.getExternalFilesDir(null), "MARIX").apply { mkdirs() }
                File(dir, FILE_NAME).writeBytes(data)
            }
            lastAutoBackup = SimpleDateFormat("HH:mm", Locale.US).format(Date())
            true
        } catch (e: Exception) {
            false
        }
    }
}
