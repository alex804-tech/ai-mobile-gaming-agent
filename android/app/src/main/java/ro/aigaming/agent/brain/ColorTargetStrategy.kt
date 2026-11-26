package ro.aigaming.agent.brain

import org.json.JSONObject
import ro.aigaming.agent.memory.GameMemory
import ro.aigaming.agent.vision.Blob
import ro.aigaming.agent.vision.Frame
import ro.aigaming.agent.vision.HsvRange
import ro.aigaming.agent.vision.Vision

/**
 * COLOR TARGET — pentru jocuri de reflex de tip „atinge ținta”.
 * Foarte rapidă (doar analiză de culoare): atinge obiectele de culoarea-țintă
 * și le evită pe cele de culoarea periculoasă.
 */
class ColorTargetStrategy(
    ctx: GameContext,
    memory: GameMemory,
    private val targets: List<HsvRange> = listOf(HsvRange(80f, 160f, sMin = 0.4f, vMin = 0.45f)),   // verde
    private val dangers: List<HsvRange> = listOf(HsvRange(345f, 15f, sMin = 0.45f, vMin = 0.45f)),  // roșu
) : Strategy(ctx, memory) {
    override val id = "color_target"
    override val title = "Color Target (reflex rapid)"
    override val description = "Atinge obiectele verzi și le evită pe cele roșii. Pentru jocuri de reflex de tip „atinge ținta”."

    private var hits = memory.strategyState(id).optLong("hits", 0)
    private var tries = memory.strategyState(id).optLong("tries", 0)
    private var pending = false

    override fun decide(frame: Frame): Decision {
        val found = Vision.findBlobs(frame, targets, 0.0015f, topIgnore = 0.1f, bottomIgnore = 0.02f)
        val bad = Vision.findBlobs(frame, dangers, 0.0015f, topIgnore = 0.1f, bottomIgnore = 0.02f)
        val margin = frame.screenWidth * 0.03f
        fun safe(t: Blob) = bad.none { d ->
            t.x in (d.left - margin)..(d.right + margin) && t.y in (d.top - margin)..(d.bottom + margin)
        }
        val good = found.filter { safe(it) }.take(3)
        val state = "${found.size} ținte, ${bad.size} pericole"
        if (good.isEmpty()) {
            pending = false
            return Decision(listOf(Action.Wait(80)), "Nicio țintă sigură pe ecran — aștept.", id, 0.4f, state)
        }
        pending = true
        val rate = if (tries > 0) ", precizie ${hits * 100 / tries}%" else ""
        return Decision(
            good.map { Action.Tap(it.x, it.y) },
            "Văd $state. Ating ${good.size} ținte sigure$rate.", id, 0.85f, state,
        )
    }

    override fun feedback(before: Frame, decision: Decision, after: Frame, reward: Float) {
        if (pending) {
            tries++
            if (reward > 0) hits++
        }
        pending = false
    }

    override fun stop() {
        memory.setStrategyState(id, JSONObject().put("hits", hits).put("tries", tries))
        super.stop()
    }

    override fun learnedSummary(): String =
        if (tries > 0) "Precizie istorică: $hits/$tries (${hits * 100 / tries}%)" else ""
}
