package ro.aigaming.agent.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.os.SystemClock
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * „CUTIA NEAGRĂ” a AI-ului.
 *
 * Ține minte ultimele ~6 secunde de joc. Când se întâmplă ceva important (lovește un obstacol,
 * pierde, ecran negru, oprire), salvează un RAPORT: o planșă cu ultimele cadre + tot ce a gândit AI-ul.
 * Rapoartele se urcă automat în proiectul GitHub (ramura „reports”), de unde Claude le
 * analizează și îmbunătățește codul.
 */
object FlightRecorder {
    private class Snap(val t: Long, val bmp: Bitmap)

    private val frames = ArrayDeque<Snap>()
    private var lastSnap = 0L
    private var lastReport = 0L
    private val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
    @Volatile var lastUploadStatus = ""
        private set
    @Volatile private var uploading = false

    private const val MAX_FRAMES = 12
    private const val SNAP_EVERY_MS = 500L
    private const val MIN_GAP_MS = 40_000L
    private const val MAX_STORED = 60

    /** Se apelează din bucla AI la fiecare cadru; păstrează o copie mică la ~2 cadre/secundă. */
    fun onFrame(bmp: Bitmap) {
        val now = SystemClock.uptimeMillis()
        if (now - lastSnap < SNAP_EVERY_MS) return
        lastSnap = now
        val w = 270
        val h = (bmp.height.toFloat() * w / bmp.width).toInt().coerceAtLeast(1)
        val small = try { Bitmap.createScaledBitmap(bmp, w, h, true) } catch (e: Exception) { return }
        synchronized(frames) {
            frames.addLast(Snap(now, small))
            while (frames.size > MAX_FRAMES) frames.removeFirst()
        }
    }

    fun reportsDir(ctx: Context) = File(ctx.filesDir, "reports").apply { mkdirs() }

    fun pending(ctx: Context): Int =
        reportsDir(ctx).listFiles()?.count { it.isDirectory && !File(it, ".uploaded").exists() } ?: 0

    /**
     * Salvează un raport. [kind]: hit / game_over / black_screen / error / session_end.
     * Rapoartele obișnuite sunt rare (max 1 la 40 s), ca să nu umple telefonul.
     */
    fun incident(ctx: Context, kind: String, detail: String, extra: JSONObject = JSONObject()) {
        val now = SystemClock.uptimeMillis()
        if (kind != "session_end" && now - lastReport < MIN_GAP_MS) return
        lastReport = now
        try {
            val name = "${stamp.format(Date())}_$kind"
            val dir = File(reportsDir(ctx), name).apply { mkdirs() }
            val snaps = synchronized(frames) { frames.toList() }
            if (snaps.isNotEmpty()) File(dir, "frames.jpg").writeBytes(contactSheet(snaps, now))
            val json = JSONObject()
                .put("kind", kind)
                .put("detail", detail)
                .put("time", SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()))
                .put("app_version", appVersion(ctx))
                .put("device", "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})")
                .put("screen", "${AgentEngine.screenWidth}x${AgentEngine.screenHeight}")
                .put("game", AgentEngine.gameName)
                .put("package", AgentEngine.gamePackage ?: "")
                .put("strategy", AgentEngine.strategyShort)
                .put("learned", AgentEngine.learned)
                .put("marix_rules", JSONArray(AgentEngine.rules))
                .put("stats", JSONObject()
                    .put("runtime_s", AgentEngine.stats.runtimeSec)
                    .put("steps", AgentEngine.stats.steps)
                    .put("actions", AgentEngine.stats.actions)
                    .put("games", AgentEngine.stats.games)
                    .put("wins", AgentEngine.stats.wins))
                .put("extra", extra)
            val th = JSONArray()
            for (t in AgentEngine.thoughtsSnapshot().takeLast(80)) {
                th.put(JSONObject().put("t", t.time).put("kind", t.kind).put("src", t.source)
                    .put("text", t.text).put("actions", t.actions).put("state", t.state))
            }
            json.put("thoughts", th)
            File(dir, "report.json").writeText(json.toString(1))
            cleanup(ctx)
        } catch (_: Exception) {
        }
        uploadAsync(ctx)
    }

    private fun contactSheet(snaps: List<Snap>, now: Long): ByteArray {
        val pick = if (snaps.size <= 8) snaps else (0 until 8).map { snaps[it * (snaps.size - 1) / 7] }
        val cw = pick.first().bmp.width
        val ch = pick.first().bmp.height
        val cols = 4
        val rows = (pick.size + cols - 1) / cols
        val sheet = Bitmap.createBitmap(cw * cols, ch * rows, Bitmap.Config.ARGB_8888)
        val c = Canvas(sheet)
        c.drawColor(Color.BLACK)
        val p = Paint().apply { color = Color.YELLOW; textSize = 22f; isFakeBoldText = true; setShadowLayer(3f, 0f, 0f, Color.BLACK) }
        pick.forEachIndexed { i, s ->
            val x = (i % cols) * cw
            val y = (i / cols) * ch
            c.drawBitmap(s.bmp, x.toFloat(), y.toFloat(), null)
            c.drawText("-%.1fs".format((now - s.t) / 1000f), x + 8f, y + 28f, p)
        }
        val out = ByteArrayOutputStream()
        sheet.compress(Bitmap.CompressFormat.JPEG, 70, out)
        sheet.recycle()
        return out.toByteArray()
    }

    private fun cleanup(ctx: Context) {
        val dirs = reportsDir(ctx).listFiles()?.filter { it.isDirectory }?.sortedBy { it.name } ?: return
        if (dirs.size > MAX_STORED) dirs.take(dirs.size - MAX_STORED).forEach { it.deleteRecursively() }
    }

    fun appVersion(ctx: Context): String = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"
    } catch (e: Exception) {
        "?"
    }

    // ------------------------------------------------------------------ urcarea pe GitHub

    fun uploadAsync(ctx: Context, onDone: ((String) -> Unit)? = null) {
        val app = ctx.applicationContext
        if (uploading) return
        uploading = true
        Thread {
            val msg = try { uploadPending(app) } catch (e: Exception) { "Eroare: ${e.message}" } finally { uploading = false }
            lastUploadStatus = msg
            AgentEngine.notifyChanged()
            onDone?.invoke(msg)
        }.start()
    }

    /** Urcă rapoartele neurcate (max 10 o dată). Întoarce un mesaj pentru utilizator. */
    private fun uploadPending(ctx: Context): String {
        val token = Settings.githubToken(ctx)
        val repo = Settings.githubRepo(ctx)
        if (token.isBlank()) return "Fără token GitHub — rapoartele rămân pe telefon."
        val todo = reportsDir(ctx).listFiles()?.filter { it.isDirectory && !File(it, ".uploaded").exists() }
            ?.sortedBy { it.name }?.take(10) ?: emptyList()
        if (todo.isEmpty()) return "Toate rapoartele sunt trimise ✓"
        ensureBranch(token, repo)
        var sent = 0
        for (dir in todo) {
            for (f in dir.listFiles()?.filter { it.isFile && !it.name.startsWith(".") } ?: emptyList()) {
                val body = JSONObject()
                    .put("message", "Raport AI: ${dir.name}")
                    .put("branch", BRANCH)
                    .put("content", Base64.encodeToString(f.readBytes(), Base64.NO_WRAP))
                val (code, resp) = http("PUT", "https://api.github.com/repos/$repo/contents/reports/${dir.name}/${f.name}", token, body)
                if (code == 422 && resp.contains("sha")) continue // există deja
                if (code !in 200..299) return "GitHub a refuzat ($code). Verifică tokenul: are acces la $repo cu „Contents: Read and write”?"
            }
            File(dir, ".uploaded").writeText("ok")
            sent++
        }
        return "Am trimis $sent rapoarte ✓"
    }

    private const val BRANCH = "reports"

    private fun ensureBranch(token: String, repo: String) {
        val (code, _) = http("GET", "https://api.github.com/repos/$repo/git/ref/heads/$BRANCH", token, null)
        if (code == 200) return
        val (c2, main) = http("GET", "https://api.github.com/repos/$repo/git/ref/heads/main", token, null)
        if (c2 != 200) throw RuntimeException("nu găsesc proiectul $repo ($c2)")
        val sha = JSONObject(main).getJSONObject("object").getString("sha")
        http("POST", "https://api.github.com/repos/$repo/git/refs", token,
            JSONObject().put("ref", "refs/heads/$BRANCH").put("sha", sha))
    }

    private fun http(method: String, url: String, token: String, body: JSONObject?): Pair<Int, String> {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            conn.setRequestProperty("User-Agent", "AI-Gaming-Agent")
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            return code to (stream?.bufferedReader()?.use { it.readText() } ?: "")
        } finally {
            conn.disconnect()
        }
    }
}
