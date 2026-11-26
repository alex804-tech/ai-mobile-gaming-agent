package ro.aigaming.agent.brain

import org.json.JSONArray
import org.json.JSONObject
import ro.aigaming.agent.memory.GameMemory
import ro.aigaming.agent.vision.Frame
import ro.aigaming.agent.vision.Vision
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * EXPLORER — merge pe ORICE joc, fără internet și fără cheie API.
 *
 * 1. Recunoaște ecranul curent după amprenta vizuală (meniu, nivel, pauză...).
 * 2. Găsește zonele care arată a butoane/obiecte.
 * 3. Alege acțiunea cu algoritmul UCB (învățare prin recompensă): preferă ce a
 *    funcționat, dar mai încearcă și lucruri noi.
 * 4. Ține minte totul în memoria jocului => devine mai bun de la o sesiune la alta.
 */
class ExplorerStrategy(ctx: GameContext, memory: GameMemory) : Strategy(ctx, memory) {
    override val id = "explorer"
    override val title = "Explorer (învățare prin încercare)"
    override val description = "Recunoaște ecranele, găsește butoanele și învață ce acțiuni produc progres. Merge offline, pe orice joc."

    private class Screen(val hash: Long, var seen: Int, val cells: HashMap<String, DoubleArray>)

    private val screens = ArrayList<Screen>()
    private val rnd = Random(System.nanoTime())
    private var last: Pair<Int, String>? = null

    init {
        val st = memory.strategyState(id).optJSONArray("screens") ?: JSONArray()
        for (i in 0 until st.length()) {
            val o = st.getJSONObject(i)
            val cells = HashMap<String, DoubleArray>()
            val c = o.getJSONObject("cells")
            for (k in c.keys()) {
                val a = c.getJSONArray(k)
                cells[k] = doubleArrayOf(a.getDouble(0), a.getDouble(1))
            }
            screens += Screen(o.getString("h").toLong(), o.getInt("seen"), cells)
        }
    }

    private fun screenIndex(h: Long): Int {
        var best = -1
        var bestD = 99
        screens.forEachIndexed { i, s ->
            val d = Vision.hamming(h, s.hash)
            if (d < bestD) { best = i; bestD = d }
        }
        if (best >= 0 && bestD <= 6) return best
        if (screens.size >= MAX_SCREENS) {
            val rarest = screens.indices.minBy { screens[it].seen }
            screens.removeAt(rarest)
        }
        screens += Screen(h, 0, HashMap())
        return screens.size - 1
    }

    override fun decide(frame: Frame): Decision {
        val w = frame.screenWidth.toFloat()
        val h = frame.screenHeight.toFloat()
        val idx = screenIndex(Vision.dhash(frame))
        val screen = screens[idx]
        screen.seen++

        val options = LinkedHashMap<String, Pair<Action, String>>()
        for (b in Vision.findInteractive(frame)) {
            val key = "${min(GX - 1, (b.x / w * GX).toInt())},${min(GY - 1, (b.y / h * GY).toInt())}"
            options.putIfAbsent(key, Action.Tap(b.x, b.y) to "o zonă care arată a buton")
        }
        if (options.size < 3) repeat(6) {
            val gx = rnd.nextInt(GX)
            val gy = 2 + rnd.nextInt(GY - 2)
            options.putIfAbsent("$gx,$gy", Action.Tap((gx + 0.5f) * w / GX, (gy + 0.5f) * h / GY) to "o zonă din grilă")
        }
        options["swipe_sus"] = Action.Swipe(w * .5f, h * .7f, w * .5f, h * .3f, 250) to "swipe în sus"
        options["swipe_jos"] = Action.Swipe(w * .5f, h * .3f, w * .5f, h * .7f, 250) to "swipe în jos"
        options["swipe_stanga"] = Action.Swipe(w * .8f, h * .5f, w * .2f, h * .5f, 250) to "swipe la stânga"
        options["swipe_dreapta"] = Action.Swipe(w * .2f, h * .5f, w * .8f, h * .5f, 250) to "swipe la dreapta"

        val totalN = screen.cells.values.sumOf { it[0] } + 1
        var bestKey = options.keys.first()
        var bestVal = Double.NEGATIVE_INFINITY
        for (key in options.keys) {
            val cell = screen.cells[key]
            val n = cell?.get(0) ?: 0.0
            val mean = if (n > 0) cell!![1] / n else 0.5
            val v = mean + C * sqrt(ln(totalN + 1) / (n + 1)) + rnd.nextDouble() * 1e-3
            if (v > bestVal) { bestVal = v; bestKey = key }
        }
        val (action, why) = options.getValue(bestKey)
        val cell = screen.cells[bestKey]
        val n = cell?.get(0)?.toInt() ?: 0
        last = idx to bestKey
        val history = if (n > 0) "încercat de $n ori, recompensă medie ${"%.2f".format(cell!![1] / n)}"
        else "neîncercat încă — explorez"
        return Decision(
            actions = listOf(action),
            reasoning = "Ecranul #${idx + 1} (văzut de ${screen.seen} ori, ${options.size} opțiuni). Aleg $why: $history.",
            source = id,
            confidence = min(0.95f, 0.3f + 0.05f * n),
            gameState = "ecran #${idx + 1}",
        )
    }

    override fun feedback(before: Frame, decision: Decision, after: Frame, reward: Float) {
        val (idx, key) = last ?: return
        if (idx < screens.size) {
            val c = screens[idx].cells.getOrPut(key) { doubleArrayOf(0.0, 0.0) }
            c[0] += 1.0
            c[1] += reward.toDouble()
        }
        last = null
    }

    override fun stop() {
        val arr = JSONArray()
        for (s in screens) {
            val cells = JSONObject()
            for ((k, v) in s.cells) cells.put(k, JSONArray().put(v[0]).put(v[1]))
            arr.put(JSONObject().put("h", s.hash.toString()).put("seen", s.seen).put("cells", cells))
        }
        memory.setStrategyState(id, JSONObject().put("screens", arr))
        super.stop()
    }

    override fun learnedSummary(): String =
        "${screens.size} ecrane cunoscute, ${screens.sumOf { it.cells.size }} acțiuni evaluate"

    companion object {
        const val GX = 8
        const val GY = 14
        const val C = 0.8
        const val MAX_SCREENS = 300
    }
}
