package ro.aigaming.agent.core

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import ro.aigaming.agent.brain.Action
import ro.aigaming.agent.brain.Decision
import ro.aigaming.agent.brain.GameContext
import ro.aigaming.agent.brain.Strategies
import ro.aigaming.agent.capture.ScreenCaptureService
import ro.aigaming.agent.control.GameAccessibilityService
import ro.aigaming.agent.memory.GameMemory
import ro.aigaming.agent.vision.Frame
import ro.aigaming.agent.vision.Vision
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random

/** Setările salvate în telefon. */
object Settings {
    private fun prefs(c: Context) = c.getSharedPreferences("agent", Context.MODE_PRIVATE)
    fun apiKey(c: Context) = prefs(c).getString("api_key", "") ?: ""
    fun setApiKey(c: Context, v: String) = prefs(c).edit().putString("api_key", v.trim()).apply()
    fun model(c: Context) = prefs(c).getString("model", "claude-haiku-5-5") ?: "claude-haiku-5-5"
    fun strategy(c: Context) = prefs(c).getString("strategy", "auto") ?: "auto"
    fun setStrategy(c: Context, v: String) = prefs(c).edit().putString("strategy", v).apply()
    fun lastGame(c: Context) = prefs(c).getString("last_game", "") ?: ""
    fun setLastGame(c: Context, v: String) = prefs(c).edit().putString("last_game", v).apply()
    fun githubToken(c: Context) = prefs(c).getString("gh_token", "") ?: ""
    fun setGithubToken(c: Context, v: String) = prefs(c).edit().putString("gh_token", v.trim()).apply()
    fun githubRepo(c: Context) = prefs(c).getString("gh_repo", "alex804-tech/ai-mobile-gaming-agent") ?: "alex804-tech/ai-mobile-gaming-agent"
    fun setGithubRepo(c: Context, v: String) = prefs(c).edit().putString("gh_repo", v.trim()).apply()
}

class Stats {
    @Volatile var startedAt = 0L
    @Volatile var steps = 0
    @Volatile var actions = 0
    @Volatile var actedSteps = 0
    @Volatile var effective = 0
    @Volatile var games = 0
    @Volatile var wins = 0

    fun reset() {
        startedAt = SystemClock.uptimeMillis(); steps = 0; actions = 0; actedSteps = 0; effective = 0; games = 0; wins = 0
    }

    val runtimeSec: Long get() = if (startedAt == 0L) 0 else (SystemClock.uptimeMillis() - startedAt) / 1000
    val effectivePct: Int get() = if (actedSteps == 0) 0 else effective * 100 / actedSteps
    val actionsPerMin: Int get() = if (runtimeSec == 0L) 0 else (actions * 60 / runtimeSec).toInt()
}

data class Thought(
    val time: Long, val kind: String, val text: String,
    val source: String = "", val actions: String = "", val state: String = "", val confidence: Float = -1f,
)

/**
 * Inima AI-ului: bucla OBSERVĂ → DECIDE → ACȚIONEAZĂ → ÎNVAȚĂ, care rulează pe telefon.
 *
 * Ordinea deciziei: pauză (dacă e deschisă aplicația AI) → watchdog (reclame / ieșire din joc)
 * → anti-blocare → strategia jocului.
 */
object AgentEngine {
    @Volatile var running = false
        private set
    @Volatile var autoplay = false
        private set
    @Volatile var screenWidth = 0
    @Volatile var screenHeight = 0
    @Volatile var gamePackage: String? = null
        private set
    @Volatile var gameName = ""
        private set
    @Volatile var strategyTitle = ""
        private set
    @Volatile var strategyShort = ""
        private set
    @Volatile var strategyDescription = ""
        private set
    @Volatile var learned = ""
        private set
    @Volatile var plan = ""
        private set
    @Volatile var notes: List<String> = emptyList()
        private set
    @Volatile var rules: List<String> = emptyList()
        private set
    @Volatile var lastFrame: Bitmap? = null
        private set
    @Volatile var foregroundPackage: String? = null
        private set
    @Volatile var allTime = ""
        private set

    val stats = Stats()

    private val thoughts = ArrayDeque<Thought>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var notifyScheduled = false
    @Volatile private var stopFlag = false
    private var worker: Thread? = null

    // ------------------------------------------------------------------ interfață

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }

    /** Anunță interfața (maxim ~8 ori pe secundă, ca să nu încetinească telefonul). */
    fun notifyChanged() {
        if (notifyScheduled) return
        notifyScheduled = true
        main.postDelayed({
            notifyScheduled = false
            for (l in listeners) runCatching { l() }
        }, 120)
    }

    fun think(text: String, kind: String = "info", source: String = "", actions: String = "",
              state: String = "", confidence: Float = -1f) {
        android.util.Log.i("AIAgent", "[$kind/$source] $text" + (if (actions.isNotBlank()) " -> $actions" else "") +
            (if (state.isNotBlank()) " {$state}" else ""))
        synchronized(thoughts) {
            thoughts.addLast(Thought(System.currentTimeMillis(), kind, text, source, actions, state, confidence))
            while (thoughts.size > 200) thoughts.removeFirst()
        }
        notifyChanged()
    }

    fun thoughtsSnapshot(): List<Thought> = synchronized(thoughts) { thoughts.toList() }
    fun lastThought(): String = synchronized(thoughts) { thoughts.lastOrNull()?.text ?: "" }

    fun onForegroundChanged(ctx: Context, pkg: String) {
        foregroundPackage = pkg
        notifyChanged()
    }

    /** null = totul e pregătit; altfel, ce lipsește. */
    fun readiness(): String? = when {
        GameAccessibilityService.instance == null ->
            "Activează serviciul de accesibilitate „AI Gaming Agent” (din aplicație, pasul 1)."
        ScreenCaptureService.instance == null ->
            "Pornește captura ecranului din aplicație (pasul 2)."
        else -> null
    }

    fun appLabel(ctx: Context, pkg: String): String = try {
        val pm = ctx.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) {
        pkg
    }

    /** START din panoul plutitor: joacă jocul deschis acum (sau ultimul joc ales). */
    fun startFromOverlay(ctx: Context) {
        val fg = GameAccessibilityService.currentPackage
        val pkg = if (fg != null && fg != ctx.packageName && !GameAccessibilityService.isSystemApp(fg)) fg
        else Settings.lastGame(ctx).takeIf { it.isNotBlank() }
        if (pkg == null) {
            think("Deschide întâi jocul, apoi apasă START în panoul 🎮 AI.", "warn")
            return
        }
        start(ctx, pkg, Settings.strategy(ctx))
    }

    fun start(ctx: Context, pkg: String, strategyId: String): String? {
        readiness()?.let { think(it, "error"); return it }
        if (running) return null
        if (worker?.isAlive == true) {
            val msg = "AI-ul se oprește încă — mai încearcă în câteva secunde."
            think(msg, "warn"); return msg
        }
        val app = ctx.applicationContext
        Settings.setLastGame(app, pkg)
        stopFlag = false
        running = true
        stats.reset()
        gamePackage = pkg
        gameName = appLabel(app, pkg)
        worker = Thread({
            try {
                loop(app, pkg, strategyId)
            } catch (t: Throwable) {
                think("Eroare neașteptată: ${t.javaClass.simpleName}: ${t.message}", "error")
            } finally {
                running = false
                notifyChanged()
            }
        }, "AgentLoop").apply { start() }
        notifyChanged()
        return null
    }

    fun stop() {
        if (!running) return
        stopFlag = true
        running = false
        notifyChanged()
    }

    fun setAutoplay(ctx: Context, on: Boolean) {
        autoplay = on
        think(if (on) "AUTO PLAY PORNIT: deschid jocul, repet nivelurile, revin după reclame."
              else "AUTO PLAY OPRIT: joc doar ce e pe ecran.", "info")
        if (on && !running) startFromOverlay(ctx)
        notifyChanged()
    }

    // ------------------------------------------------------------------ bucla AI

    private fun sleep(ms: Long) {
        try { Thread.sleep(ms) } catch (_: InterruptedException) {}
    }

    private fun loop(ctx: Context, pkg: String, strategyId: String) {
        val apiKey = Settings.apiKey(ctx)
        val sid = Strategies.resolve(strategyId, apiKey.isNotBlank(), gameName, pkg)
        val memory = GameMemory(ctx, pkg)
        val strategy = try {
            Strategies.create(sid, GameContext(pkg, gameName), memory, apiKey, Settings.model(ctx))
        } catch (e: Exception) {
            think(e.message ?: "Nu pot porni strategia $sid", "error")
            return
        }
        strategyTitle = strategy.title
        strategyShort = sid
        strategyDescription = strategy.description
        learned = strategy.learnedSummary()
        plan = ""
        notes = memory.notes
        memory.addTotal("sessions", 1)
        updateAllTime(memory)
        think("START: „$gameName”, strategie: ${strategy.title}" + (if (autoplay) " · AUTO PLAY" else "") + ".", "ok")

        if (GameAccessibilityService.currentPackage != pkg) {
            think("Deschid jocul…", "action")
            if (GameAccessibilityService.instance?.launch(pkg) != true) think("Nu pot deschide jocul automat — deschide-l tu.", "warn")
            sleep(2500)
        }

        val threshold = 0.004f
        val stuckLimit = if (!strategy.allowAntiStuck || sid == "color_target") 0 else 12
        val stepDelay = strategy.stepDelayMs ?: if (sid == "color_target") 40L else 450L
        var current: Frame? = null
        var noChange = 0
        var outsideCount = 0
        var errors = 0
        var gestureFails = 0
        var lastLog = 0L
        var lastReason = ""
        var paused = false
        var blackSince = 0L
        var stopReason = "oprit de utilizator"
        var lastVault = SystemClock.uptimeMillis()
        val rnd = Random(System.nanoTime())

        while (!stopFlag) {
            val svc = GameAccessibilityService.instance
            val cap = ScreenCaptureService.instance
            if (svc == null) { think("Serviciul de accesibilitate a fost oprit.", "error"); stopReason = "serviciul de accesibilitate oprit"; break }
            if (cap == null) { think("Captura ecranului s-a oprit.", "error"); stopReason = "captura ecranului oprită"; break }
            val frame = current ?: cap.awaitFrame(0, 1000)
            current = null
            if (frame == null) { sleep(300); continue }
            stats.steps++

            // ---------- 0. PAUZĂ cât timp e deschisă aplicația AI ----------
            val fg = GameAccessibilityService.currentPackage
            if (fg == ctx.packageName) {
                svc.releaseHold()
                if (!paused) think("Pauză: aplicația AI e deschisă. Revino în joc și continui.", "info")
                paused = true
                sleep(800)
                continue
            }
            paused = false
            lastFrame = frame.bitmap
            FlightRecorder.onFrame(frame.bitmap)

            // ---------- 1. DECIZIE ----------
            val outside = fg != null && fg != pkg
            var decision: Decision? = null
            // ecran negru (de ex. o reclamă care nu se încarcă fără internet)
            if (!outside && Vision.isBlack(frame)) {
                if (blackSince == 0L) blackSince = SystemClock.uptimeMillis()
                val dur = SystemClock.uptimeMillis() - blackSince
                if (dur > 4000) {
                    blackSince = SystemClock.uptimeMillis() - 1000 // încă o încercare peste ~3 s
                    FlightRecorder.incident(ctx, "black_screen", "Ecran negru de ${dur / 1000}s în joc")
                    decision = Decision(listOf(Action.Key("BACK"), Action.Wait(1500)),
                        "Ecranul e negru de ${dur / 1000} s (probabil o reclamă blocată) — apăs BACK.", "watchdog")
                }
            } else blackSince = 0L
            if (outside) {
                outsideCount++
                svc.releaseHold()
                if (!autoplay) {
                    if (outsideCount == 1) think("Jocul nu mai e pe ecran ($fg). Aștept să revii în joc.", "warn")
                    sleep(1000)
                    continue
                }
                decision = if (outsideCount % 3 == 0)
                    Decision(listOf(Action.Launch(pkg), Action.Wait(2000)), "Sunt în afara jocului ($fg). Redeschid jocul.", "watchdog")
                else
                    Decision(listOf(Action.Key("BACK"), Action.Wait(800)), "Am ieșit din joc ($fg) — probabil o reclamă. Apăs BACK.", "watchdog")
            } else {
                outsideCount = 0
                if (decision == null && stuckLimit > 0 && noChange >= stuckLimit) {
                    val w = frame.screenWidth.toFloat()
                    val h = frame.screenHeight.toFloat()
                    val a: Action = if (rnd.nextBoolean())
                        Action.Tap(w * (0.2f + 0.6f * rnd.nextFloat()), h * (0.3f + 0.55f * rnd.nextFloat()))
                    else Action.Swipe(w * .5f, h * .7f, w * .5f, h * .3f, 250)
                    decision = Decision(listOf(a), "Ecranul nu s-a schimbat de $noChange pași — încerc ceva diferit.", "anti-blocare")
                    noChange = 0
                }
                if (decision == null) {
                    try {
                        decision = strategy.decide(frame)
                        errors = 0
                    } catch (e: Exception) {
                        errors++
                        think("Strategia a dat eroare: ${e.message}", "error")
                        if (errors >= 5) {
                            think("Prea multe erori la rând — opresc AI-ul.", "error")
                            stopReason = "erori repetate: ${e.message}"
                            FlightRecorder.incident(ctx, "error", "${e.javaClass.simpleName}: ${e.message}")
                            break
                        }
                        sleep(2000)
                        continue
                    }
                }
            }
            val d: Decision = decision ?: continue

            // ---------- 2. AI THINKING ----------
            val now = SystemClock.uptimeMillis()
            val important = d.source != strategy.id || sid == "vlm"
            if (important || (now - lastLog > 700 && d.reasoning != lastReason)) {
                think(d.reasoning, "decision", d.source, d.actions.joinToString(" · ") { it.describe() },
                    d.gameState, d.confidence)
                lastLog = now
                lastReason = d.reasoning
            }
            if (d.plan.isNotBlank()) plan = d.plan

            // ---------- 3. ACȚIUNE ----------
            for (a in d.actions) {
                if (stopFlag) break
                val ok = svc.perform(a)
                if (!a.isWait && a !is Action.MoveHeld) stats.actions++
                if (a is Action.Tap || a is Action.Swipe || a is Action.LongPress) {
                    gestureFails = if (ok) 0 else gestureFails + 1
                    if (gestureFails == 5) think("Atingerile nu sunt acceptate de telefon. Verifică serviciul de accesibilitate.", "error")
                }
            }
            val actTs = SystemClock.uptimeMillis()
            sleep(stepDelay)

            // ---------- 4. REZULTAT + ÎNVĂȚARE ----------
            val next = cap.awaitFrame(actTs, 700) ?: continue
            val change = Vision.diff(frame, next)
            val onlyWait = d.actions.all { it.isWait }
            var reward = if (change > threshold) 1f else 0f
            val fgAfter = GameAccessibilityService.currentPackage
            if (!outside && fgAfter != null && fgAfter != pkg && fgAfter != ctx.packageName) reward = -1f // ne-a scos din joc
            if (!outside && d.source == strategy.id) strategy.feedback(frame, d, next, reward)
            when (d.event) {
                "game_over" -> stats.games++
                "level_complete" -> { stats.games++; stats.wins++ }
            }
            if (d.event == "hit" || d.event == "game_over") {
                FlightRecorder.incident(ctx, d.event, d.reasoning,
                    JSONObject().put("strategy_state", memory.strategyState(strategy.id)))
            }
            if (!onlyWait) {
                stats.actedSteps++
                if (change > threshold) { stats.effective++; noChange = 0 } else noChange++
            }
            if (SystemClock.uptimeMillis() - lastVault > 180_000) {   // la 3 minute: salvez pe disc + copie în afara aplicației
                lastVault = SystemClock.uptimeMillis()
                memory.save()
                KnowledgeVault.autoBackup(ctx)
            }
            if (stats.steps % 5 == 0) {
                learned = strategy.learnedSummary()
                rules = strategy.knowledgeRules()
                notes = memory.notes
                notifyChanged()
            }
            current = next
        }

        GameAccessibilityService.instance?.releaseHold()
        strategy.stop()
        memory.addTotal("actions", stats.actions.toLong())
        memory.addTotal("games", stats.games.toLong())
        memory.addTotal("wins", stats.wins.toLong())
        memory.save()
        // copie a tot ce a învățat MARIX în afara aplicației (rămâne și dacă aplicația e ștearsă)
        if (KnowledgeVault.autoBackup(ctx)) think("Am salvat ce am învățat în Download/MARIX/${KnowledgeVault.FILE_NAME}.", "info")
        learned = strategy.learnedSummary()
        rules = strategy.knowledgeRules()
        notes = memory.notes
        updateAllTime(memory)
        think("STOP ($stopReason). ${stats.actions} acțiuni, ${stats.games} partide, ${stats.wins} victorii.", "ok")
        FlightRecorder.incident(ctx, "session_end", "Sesiune încheiată: $stopReason",
            JSONObject().put("strategy_state", memory.strategyState(strategy.id)))
    }

    private fun updateAllTime(m: GameMemory) {
        allTime = "${m.total("sessions")} sesiuni · ${m.total("actions")} acțiuni · ${m.total("wins")} victorii (total)"
    }
}
