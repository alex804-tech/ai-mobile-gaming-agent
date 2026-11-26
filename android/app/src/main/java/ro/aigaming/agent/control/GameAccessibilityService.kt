package ro.aigaming.agent.control

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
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

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        val cls = event.className?.toString() ?: ""
        if (pkg == packageName && !cls.startsWith(packageName)) return   // propriul panou plutitor
        if (isTransient(pkg)) return
        if (pkg != currentPackage) {
            currentPackage = pkg
            AgentEngine.onForegroundChanged(this, pkg)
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
        overlay?.hide()
        overlay = null
        AgentEngine.stop()
        AgentEngine.notifyChanged()
    }

    // ------------------------------------------------------------------ acțiuni

    /** Execută o acțiune și AȘTEAPTĂ să se termine. Se apelează din firul AI-ului. */
    fun perform(a: Action): Boolean = when (a) {
        is Action.Tap -> gesture(a.x, a.y, a.x + 1, a.y + 1, 60)
        is Action.LongPress -> gesture(a.x, a.y, a.x + 1, a.y + 1, a.durationMs)
        is Action.Swipe -> gesture(a.x1, a.y1, a.x2, a.y2, a.durationMs)
        is Action.Key -> performGlobalAction(if (a.name == "HOME") GLOBAL_ACTION_HOME else GLOBAL_ACTION_BACK)
        is Action.Wait -> { Thread.sleep(a.ms); true }
        is Action.Launch -> launch(a.pkg)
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
        val dm = resources.displayMetrics
        val maxX = (AgentEngine.screenWidth.takeIf { it > 0 } ?: dm.widthPixels) - 1f
        val maxY = (AgentEngine.screenHeight.takeIf { it > 0 } ?: dm.heightPixels) - 1f
        val path = Path().apply {
            moveTo(x1.coerceIn(0f, maxX), y1.coerceIn(0f, maxY))
            lineTo(x2.coerceIn(0f, maxX), y2.coerceIn(0f, maxY))
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, durationMs.coerceIn(1, 10_000))
        val g = GestureDescription.Builder().addStroke(stroke).build()
        val done = CountDownLatch(1)
        val ok = AtomicBoolean(false)
        main.post {
            // panoul plutitor devine „transparent la atingeri” cât timp AI-ul atinge ecranul
            overlay?.setPassThrough(true)
            val sent = dispatchGesture(g, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    ok.set(true); overlay?.setPassThrough(false); done.countDown()
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    overlay?.setPassThrough(false); done.countDown()
                }
            }, null)
            if (!sent) {
                overlay?.setPassThrough(false); done.countDown()
            }
        }
        done.await(durationMs + 2000, TimeUnit.MILLISECONDS)
        return ok.get()
    }

    companion object {
        @Volatile
        var instance: GameAccessibilityService? = null
            private set

        @Volatile
        var currentPackage: String? = null
            private set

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
