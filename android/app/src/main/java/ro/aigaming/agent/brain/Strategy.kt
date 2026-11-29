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

    /** Pauza dintre pași (null = implicit). Jocurile de reflex vor pauze mici. */
    open val stepDelayMs: Long? = null

    /** Dacă bucla poate încerca „anti-blocare” (atingeri aleatoare) când ecranul nu se schimbă. */
    open val allowAntiStuck: Boolean = true

    /** reward > 0 = bine, 0 = nimic, < 0 = rău. */
    open fun feedback(before: Frame, decision: Decision, after: Frame, reward: Float) {}

    /** Salvează ce a învățat. */
    open fun stop() = memory.save()

    /** Un rând despre ce a învățat (pentru GAME STRATEGY). */
    open fun learnedSummary(): String = ""

    /** Cunoștințele învățate, ca reguli lizibile (limbajul MARIX). */
    open fun knowledgeRules(): List<String> = emptyList()
    open fun currentPlan(): String = ""
}

object Strategies {
    data class Info(val id: String, val title: String, val needsKey: Boolean)

    val all = listOf(
        Info("auto", "Automat (MARIX — AI-ul propriu)", false),
        Info("marix", "MARIX — învață singur orice joc (fără reguli scrise, fără internet)", false),
        Info("explorer", "Explorer — învață prin încercare (offline)", false),
        Info("color_target", "Color Target — reflex: atinge verde, evită roșu", false),
        Info("vlm", "VLM — Claude vede ecranul și gândește", true),
        Info("count_masters", "Count Masters — reguli scrise de mână (vechi, pentru comparație)", false),
    )

    /** Nu mai avem „creiere” scrise pentru jocuri anume: MARIX învață fiecare joc singur. */
    fun dedicatedFor(gameName: String, pkg: String): String? = null

    fun resolve(id: String, hasApiKey: Boolean, gameName: String = "", pkg: String = ""): String =
        if (id == "auto") (dedicatedFor(gameName, pkg) ?: "marix") else id

    fun create(id: String, ctx: GameContext, memory: GameMemory, apiKey: String, model: String): Strategy =
        when (id) {
            "marix" -> MarixStrategy(ctx, memory)
            "explorer" -> ExplorerStrategy(ctx, memory)
            "color_target" -> ColorTargetStrategy(ctx, memory)
            "count_masters" -> CountMastersStrategy(ctx, memory)
            "vlm" -> {
                require(apiKey.isNotBlank()) { "Strategia VLM are nevoie de o cheie API Claude (o pui în aplicație)." }
                VlmStrategy(ctx, memory, apiKey, model)
            }
            else -> throw IllegalArgumentException("Strategie necunoscută: $id")
        }
}
