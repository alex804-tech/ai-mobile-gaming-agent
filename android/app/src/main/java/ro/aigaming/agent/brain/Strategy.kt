package ro.aigaming.agent.brain

import ro.aigaming.agent.memory.GameMemory
import ro.aigaming.agent.vision.Frame

/** Ce știe AI-ul despre jocul curent. */
data class GameContext(
    val packageName: String,
    val gameName: String,
    val objective: String = "Înțelege jocul, începe o partidă și fă progres cât mai mare (scor, niveluri).",
)

/**
 * Baza tuturor strategiilor. O strategie primește ecranul și întoarce o decizie;
 * după acțiune primește o recompensă (feedback) ca să învețe.
 *
 * Strategie nouă = o clasă nouă care moștenește Strategy + o linie în [Strategies].
 */
abstract class Strategy(val ctx: GameContext, val memory: GameMemory) {
    abstract val id: String
    abstract val title: String
    abstract val description: String

    abstract fun decide(frame: Frame): Decision

    /** reward > 0 = bine, 0 = nimic, < 0 = rău. */
    open fun feedback(before: Frame, decision: Decision, after: Frame, reward: Float) {}

    /** Salvează ce a învățat. */
    open fun stop() = memory.save()

    /** Un rând despre ce a învățat (pentru GAME STRATEGY). */
    open fun learnedSummary(): String = ""
    open fun currentPlan(): String = ""
}

object Strategies {
    data class Info(val id: String, val title: String, val needsKey: Boolean)

    val all = listOf(
        Info("auto", "Automat (Claude dacă ai cheie, altfel Explorer)", false),
        Info("explorer", "Explorer — învață prin încercare (offline)", false),
        Info("color_target", "Color Target — reflex: atinge verde, evită roșu", false),
        Info("vlm", "VLM — Claude vede ecranul și gândește", true),
    )

    fun resolve(id: String, hasApiKey: Boolean): String =
        if (id == "auto") (if (hasApiKey) "vlm" else "explorer") else id

    fun create(id: String, ctx: GameContext, memory: GameMemory, apiKey: String, model: String): Strategy =
        when (id) {
            "explorer" -> ExplorerStrategy(ctx, memory)
            "color_target" -> ColorTargetStrategy(ctx, memory)
            "vlm" -> {
                require(apiKey.isNotBlank()) { "Strategia VLM are nevoie de o cheie API Claude (o pui în aplicație)." }
                VlmStrategy(ctx, memory, apiKey, model)
            }
            else -> throw IllegalArgumentException("Strategie necunoscută: $id")
        }
}
