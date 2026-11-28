package ro.aigaming.agent.control

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import ro.aigaming.agent.brain.Action
import ro.aigaming.agent.core.AgentEngine
import ro.aigaming.agent.ui.OverlayController
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * „MÂINILE” AI-ului (Serviciu de accesibilitate):
 *  - atingeri, swipe, apăsări lungi (dispatchGesture) — direct pe telefon, fără ADB;
 *  - butoanele BACK / HOME;
 *  - află ce aplicație (joc) e deschisă;
 *  - afișează panoul plutitor START/STOP peste joc.
 */
class GameAccessibilityService : AccessibilityService() {

    private val main = Handler(Looper.getMainLooper())
    var overlay: OverlayController? = null
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        overlay = OverlayController(this).also { it.show() }
        AgentEngine.notifyChanged()
    }

    /**
     * Aplicația aflată efectiv în prim-plan, citită din lista ferestrelor (sigur).
     * Evenimentele singure nu ajung: pe Samsung, launcher-ul trimite evenimente și după ce jocul e deschis.
     */
    fun foregroundAppPackage(): String? = try {
        val apps = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        val w = apps.firstOrNull { it.isActive || it.isFocused } ?: apps.firstOrNull()
        w?.root?.packageName?.toString()
    } catch (e: Exception) {
        null
    }

    /** Pentru depanare: lista ferestrelor văzute de serviciu. */
    fun windowsDebug(): String = try {
        windows.joinToString(" | ") { w ->
            "t=${w.type} act=${w.isActive} foc=${w.isFocused} layer=${w.layer} pkg=${w.root?.packageName} title=${w.title}"
        }
    } catch (e: Exception) {
        "eroare: ${e.message}"
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            val fg = foregroundAppPackage() ?: return
            if (fg != packageName && !isTransient(fg) && fg != currentPackageRaw) {
                currentPackageRaw = fg
                AgentEngine.onForegroundChanged(this, fg)
            } else if (fg == packageName && currentPackageRaw != packageName) {
                currentPackageRaw = fg
                AgentEngine.onForegroundChanged(this, fg)
            }
            return
        }
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        val cls = event.className?.toString() ?: ""
        if (pkg == packageName && !cls.startsWith(packageName)) return   // propriul panou plutitor
        if (isTransient(pkg)) return
        // confirmăm cu lista ferestrelor (launcher-ul Samsung trimite evenimente „fantomă”)
        val real = foregroundAppPackage() ?: pkg
        if (real != currentPackageRaw) {
            currentPackageRaw = real
            AgentEngine.onForegroundChanged(this, real)
        }
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        cleanup()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }

    private fun cleanup() {
        if (instance === this) instance = null
        held = null
        overlay?.hide()
        overlay = null
        AgentEngine.stop()
        AgentEngine.notifyChanged()
    }

    // ------------------------------------------------------------------ acțiuni

    /** Execută o acțiune și AȘTEAPTĂ să se termine. Se apelează din firul AI-ului. */
    fun perform(a: Action): Boolean = when (a) {
        is Action.Hold -> hold(a.x, a.y)
        is Action.MoveHeld -> moveHeld(a.x, a.y, a.durationMs)
        is Action.Release -> releaseHold()
        is Action.Wait -> { Thread.sleep(a.ms); true }
        else -> {
            releaseHold() // o atingere nouă ar anula oricum degetul ținut apăsat
            when (a) {
                is Action.Tap -> gesture(a.x, a.y, a.x + 1, a.y + 1, 60)
                is Action.LongPress -> gesture(a.x, a.y, a.x + 1, a.y + 1, a.durationMs)
                is Action.Swipe -> gesture(a.x1, a.y1, a.x2, a.y2, a.durationMs)
                is Action.Key -> performGlobalAction(if (a.name == "HOME") GLOBAL_ACTION_HOME else GLOBAL_ACTION_BACK)
                is Action.Launch -> launch(a.pkg)
                else -> false
            }
        }
    }

    // ---------- deget ținut apăsat (gesturi continue) ----------
    private var held: GestureDescription.StrokeDescription? = null
    private var heldX = 0f
    private var heldY = 0f
    private var jitter = false

    val isHolding: Boolean get() = held != null

    private fun clampX(x: Float) = x.coerceIn(1f, maxX())
    private fun clampY(y: Float) = y.coerceIn(1f, maxY())
    private fun maxX() = (AgentEngine.screenWidth.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels) - 2f
    private fun maxY() = (AgentEngine.screenHeight.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels) - 2f

    fun hold(x: Float, y: Float): Boolean {
        if (held != null) releaseHold()
        val cx = clampX(x)
        val cy = clampY(y)
        val path = Path().apply { moveTo(cx, cy); lineTo(cx, cy + 1) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 40, true)
        val ok = dispatchSync(GestureDescription.Builder().addStroke(stroke).build(), 40, keepPassThrough = true)
        if (ok) { held = stroke; heldX = cx; heldY = cy + 1 }
        return ok
    }

    fun moveHeld(x: Float, y: Float, durationMs: Long): Boolean {
        val prev = held ?: return hold(x, y)
        val tx = clampX(x)
        var ty = clampY(y)
        if (kotlin.math.abs(tx - heldX) < 1f && kotlin.math.abs(ty - heldY) < 1f) {
            jitter = !jitter
            ty = clampY(heldY + if (jitter) 1f else -1f) // segment minim, ca degetul să rămână „viu”
        }
        val path = Path().apply { moveTo(heldX, heldY); lineTo(tx, ty) }
        val next = try {
            prev.continueStroke(path, 0, durationMs.coerceIn(10, 1000), true)
        } catch (e: Exception) {
            held = null
            return hold(x, y)
        }
        val ok = dispatchSync(GestureDescription.Builder().addStroke(next).build(), durationMs, keepPassThrough = true)
        if (ok) { held = next; heldX = tx; heldY = ty } else held = null
        return ok
    }

    fun releaseHold(): Boolean {
        val prev = held ?: return true
        held = null
        val path = Path().apply { moveTo(heldX, heldY); lineTo(heldX, clampY(heldY + 1)) }
        val ok = try {
            dispatchSync(GestureDescription.Builder().addStroke(prev.continueStroke(path, 0, 30, false)).build(), 30, keepPassThrough = false)
        } catch (e: Exception) {
            false
        }
        main.post { overlay?.setPassThrough(false) }
        return ok
    }

    fun launch(pkg: String): Boolean {
        val intent = packageManager.getLaunchIntentForPackage(pkg) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return try {
            startActivity(intent); true
        } catch (e: Exception) {
            false
        }
    }

    private fun gesture(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean {
        val path = Path().apply {
            moveTo(clampX(x1), clampY(y1))
            lineTo(clampX(x2), clampY(y2))
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, durationMs.coerceIn(1, 10_000))
        return dispatchSync(GestureDescription.Builder().addStroke(stroke).build(), durationMs, keepPassThrough = false)
    }

    /** Trimite gestul și așteaptă confirmarea. Panoul plutitor lasă atingerile să treacă prin el între timp. */
    private fun dispatchSync(g: GestureDescription, durationMs: Long, keepPassThrough: Boolean): Boolean {
        val done = CountDownLatch(1)
        val ok = AtomicBoolean(false)
        main.post {
            overlay?.setPassThrough(true)
            val sent = dispatchGesture(g, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    ok.set(true)
                    if (!keepPassThrough) overlay?.setPassThrough(false)
                    done.countDown()
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    overlay?.setPassThrough(false)
                    done.countDown()
                }
            }, null)
            if (!sent) {
                overlay?.setPassThrough(false); done.countDown()
            }
        }
        try {
            done.await(durationMs + 2000, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
        }
        return ok.get()
    }

    companion object {
        @Volatile
        var instance: GameAccessibilityService? = null
            private set

        @Volatile
        var currentPackageRaw: String? = null

        /** Aplicația din prim-plan: verificată în lista ferestrelor, cu evenimentele ca rezervă. */
        val currentPackage: String?
            get() = instance?.foregroundAppPackage()?.takeIf { !isTransient(it) } ?: currentPackageRaw

        /** Ferestre care apar peste joc fără să fie „altă aplicație” (tastatură, bara de notificări). */
        fun isTransient(pkg: String) =
            pkg == "com.android.systemui" || pkg.contains("inputmethod") || pkg.contains(".ime")

        private val SYSTEM_HINTS = listOf(
            "launcher", "systemui", "com.android.settings", "packageinstaller", "permissioncontroller",
            "com.android.vending", "com.google.android.gms", "com.miui.home", "com.sec.android.app.launcher",
            "com.huawei.android.launcher", "com.oppo.launcher", "com.google.android.apps.nexuslauncher",
        )

        /** Ecranul principal, setările, magazinul — nu sunt jocuri. */
        fun isSystemApp(pkg: String) = SYSTEM_HINTS.any { pkg.contains(it) }
    }
}
