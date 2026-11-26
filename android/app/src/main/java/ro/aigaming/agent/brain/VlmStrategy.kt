package ro.aigaming.agent.brain

import android.graphics.Bitmap
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import ro.aigaming.agent.memory.GameMemory
import ro.aigaming.agent.vision.Frame
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * VLM — modelul AI multimodal Claude „privește” ecranul și decide.
 *
 * Asta face AI-ul GENERAL: înțelege meniuri, texte și reguli de jocuri pe care
 * nu le-a mai văzut. Când descoperă o regulă nouă, o scrie în memoria jocului
 * și o folosește în toate sesiunile viitoare => învață din experiență.
 * ~1-3 secunde pe decizie: bun pentru jocuri de strategie, puzzle, cărți, idle, RPG pe ture.
 */
class VlmStrategy(
    ctx: GameContext,
    memory: GameMemory,
    private val apiKey: String,
    private val model: String,
) : Strategy(ctx, memory) {
    override val id = "vlm"
    override val title = "VLM (Claude vede ecranul)"
    override val description = "Claude privește ecranul, înțelege jocul, decide și își notează lecțiile. Merge pe aproape orice joc lent sau pe ture."

    private val history = ArrayDeque<String>()
    private var plan = ""
    private var lastDesc = ""

    override fun decide(frame: Frame): Decision {
        val body = JSONObject()
            .put("model", model)
            .put("max_tokens", 700)
            .put("system", SYSTEM_PROMPT)
            .put("messages", JSONArray().put(JSONObject()
                .put("role", "user")
                .put("content", JSONArray()
                    .put(JSONObject().put("type", "image").put("source", JSONObject()
                        .put("type", "base64").put("media_type", "image/jpeg").put("data", encode(frame.bitmap))))
                    .put(JSONObject().put("type", "text").put("text", userText())))))

        val text = callApi(body)
        val parsed = parseReply(text, frame.screenWidth, frame.screenHeight)
            ?: return Decision(listOf(Action.Wait(500)), "Răspuns AI invalid, reîncerc.", id, 0.1f)
        val (data, actions) = parsed
        data.optString("strategy").takeIf { it.isNotBlank() }?.let { plan = it.take(300) }
        val lesson = data.optString("lesson").trim()
        if (lesson.isNotEmpty() && memory.addNote(lesson)) memory.save()
        lastDesc = actions.joinToString("; ") { it.describe() }
        return Decision(
            actions = actions,
            reasoning = data.optString("thinking").take(600),
            source = id,
            confidence = data.optDouble("confidence", 0.5).toFloat(),
            gameState = data.optString("game_state").take(200),
            event = data.optString("event"),
            plan = plan,
        )
    }

    override fun feedback(before: Frame, decision: Decision, after: Frame, reward: Float) {
        val result = when {
            reward > 0 -> "screen changed"
            reward < 0 -> "went worse"
            else -> "screen unchanged"
        }
        history.addLast("$lastDesc -> $result")
        while (history.size > 8) history.removeFirst()
    }

    override fun currentPlan() = plan
    override fun learnedSummary() = "Model: $model · ${memory.notes.size} lecții salvate"

    private fun userText(): String = buildString {
        append("Game: ${ctx.gameName} (${ctx.packageName})\n\nObjective: ${ctx.objective}")
        val notes = memory.notes.takeLast(20)
        if (notes.isNotEmpty()) append("\n\nLessons you learned in previous sessions:\n- " + notes.joinToString("\n- "))
        if (plan.isNotBlank()) append("\n\nYour current plan: $plan")
        if (history.isNotEmpty()) append("\n\nRecent history (oldest first):\n- " + history.joinToString("\n- "))
        append("\n\nDecide the next actions.")
    }

    private fun encode(bmp: Bitmap): String {
        val maxSide = 1024f
        val scale = minOf(1f, maxSide / maxOf(bmp.width, bmp.height))
        val img = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true) else bmp
        val out = ByteArrayOutputStream()
        img.compress(Bitmap.CompressFormat.JPEG, 75, out)
        if (img !== bmp) img.recycle()
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun callApi(body: JSONObject): String {
        val conn = URL("https://api.anthropic.com/v1/messages").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15000
            conn.readTimeout = 60000
            conn.doOutput = true
            conn.setRequestProperty("content-type", "application/json")
            conn.setRequestProperty("x-api-key", apiKey)
            conn.setRequestProperty("anthropic-version", "2023-06-01")
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val resp = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                val msg = try { JSONObject(resp).getJSONObject("error").getString("message") } catch (_: Exception) { resp.take(200) }
                throw RuntimeException("Claude API $code: $msg")
            }
            val content = JSONObject(resp).getJSONArray("content")
            return buildString {
                for (i in 0 until content.length()) append(content.getJSONObject(i).optString("text"))
            }
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        /** Transformă răspunsul modelului în acțiuni reale (pixeli). Tolerant la greșeli. */
        fun parseReply(text: String, width: Int, height: Int): Pair<JSONObject, List<Action>>? {
            val start = text.indexOf('{')
            val end = text.lastIndexOf('}')
            if (start < 0 || end <= start) return null
            val data = try { JSONObject(text.substring(start, end + 1)) } catch (_: Exception) { return null }
            fun px(v: Double, size: Int) = (v.coerceIn(0.0, 1000.0) * (size - 1) / 1000.0).toFloat()
            val actions = ArrayList<Action>()
            val arr = data.optJSONArray("actions") ?: JSONArray()
            for (i in 0 until minOf(3, arr.length())) {
                val a = arr.optJSONObject(i) ?: continue
                try {
                    when (a.optString("type")) {
                        "tap" -> actions += Action.Tap(px(a.getDouble("x"), width), px(a.getDouble("y"), height))
                        "swipe" -> actions += Action.Swipe(
                            px(a.getDouble("x"), width), px(a.getDouble("y"), height),
                            px(a.getDouble("x2"), width), px(a.getDouble("y2"), height),
                            a.optLong("duration_ms", 300).coerceIn(50, 3000))
                        "long_press" -> actions += Action.LongPress(px(a.getDouble("x"), width), px(a.getDouble("y"), height),
                            a.optLong("duration_ms", 800).coerceIn(200, 5000))
                        "key" -> if (a.optString("key").uppercase() == "BACK") actions += Action.Key("BACK")
                        "wait" -> actions += Action.Wait(a.optLong("duration_ms", 1000).coerceIn(100, 5000))
                    }
                } catch (_: Exception) {
                }
            }
            if (actions.isEmpty()) actions += Action.Wait(500)
            return data to actions
        }

        const val SYSTEM_PROMPT = """You are an autonomous agent playing a mobile game on an Android phone.
Each turn you get a screenshot of the phone. Coordinates are NORMALIZED:
x from 0 (left edge) to 1000 (right edge), y from 0 (top edge) to 1000 (bottom edge).

Your job: understand the game, make progress toward the objective, learn its mechanics,
and avoid repeating actions that did not work (see the history: "screen unchanged" usually
means the tap missed or did nothing).

Hard rules:
- NEVER buy anything, never tap price buttons, "Buy", "Purchase", "Install", "Subscribe",
  or anything that spends real money. Never grant permissions or log in.
- Close ads and pop-ups with their X / Close / Skip button, or use the BACK key.
- Prefer free rewards, "Play", "Continue", "Next", "Retry" when they help progress.
- A small floating "AI" panel may be visible: it is the agent's own control panel, ignore it and never tap it.

Reply with ONLY one JSON object, no other text:
{
  "game_state": "what is on screen now (short)",
  "thinking": "your reasoning, 1-3 sentences",
  "strategy": "your current overall plan for this game (short)",
  "actions": [ 1 to 3 actions, executed in order ],
  "event": "game_over" | "level_complete" | "",
  "lesson": "a NEW general rule you just learned about this game, or empty string",
  "confidence": 0.0-1.0
}
Action formats:
 {"type":"tap","x":500,"y":800}
 {"type":"swipe","x":500,"y":700,"x2":500,"y2":300,"duration_ms":250}
 {"type":"long_press","x":500,"y":500,"duration_ms":1000}
 {"type":"key","key":"BACK"}
 {"type":"wait","duration_ms":1000}
Write game_state, thinking, strategy and lesson in ROMANIAN."""
    }
}
