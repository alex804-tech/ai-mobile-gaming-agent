package ro.aigaming.agent.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import ro.aigaming.agent.MainActivity
import ro.aigaming.agent.R
import ro.aigaming.agent.core.AgentEngine
import ro.aigaming.agent.vision.Frame
import kotlin.math.max

/**
 * „OCHII” AI-ului: captura ecranului direct pe telefon (MediaProjection),
 * aceeași tehnologie ca la înregistrarea ecranului. Rulează ca serviciu în
 * prim-plan, cu o notificare (cerință Android) care are și buton STOP.
 */
class ScreenCaptureService : Service() {

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler

    private val lock = Object()
    @Volatile private var latest: Bitmap? = null
    @Volatile private var latestTs = 0L
    @Volatile private var lastProcess = 0L
    @Volatile private var pending = false
    private var capW = 0
    private var capH = 0

    @Volatile
    var screenW = 0
        private set

    @Volatile
    var screenH = 0
        private set

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        thread = HandlerThread("capture").apply { start() }
        handler = Handler(thread.looper)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_AI -> { AgentEngine.stop(); return START_NOT_STICKY }
            ACTION_STOP_ALL -> { AgentEngine.stop(); stopSelf(); return START_NOT_STICKY }
        }
        if (projection != null) return START_NOT_STICKY

        startAsForeground()
        val code = intent?.getIntExtra(EXTRA_CODE, 0) ?: 0
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33)
            intent?.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        else intent?.getParcelableExtra<Intent>(EXTRA_DATA)
        if (data == null) { stopSelf(); return START_NOT_STICKY }

        val mpm = getSystemService(MediaProjectionManager::class.java)
        val mp = try { mpm.getMediaProjection(code, data) } catch (e: Exception) { null }
        if (mp == null) {
            AgentEngine.think("Nu am primit permisiunea de captură a ecranului.", "error")
            stopSelf(); return START_NOT_STICKY
        }
        projection = mp
        // Android 14+: callback-ul trebuie înregistrat ÎNAINTE de a crea ecranul virtual.
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                AgentEngine.think("Captura ecranului a fost oprită.", "warn")
                handler.post { stopSelf() }
            }
        }, handler)
        setupDisplay()
        instance = this
        AgentEngine.think("Captura ecranului pornită (${capW}x${capH}).", "ok")
        AgentEngine.notifyChanged()
        handler.postDelayed(rotationCheck, 1000)
        return START_NOT_STICKY
    }

    private fun realSize(): Pair<Int, Int> {
        val wm = getSystemService(WindowManager::class.java)
        return if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.maximumWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val dm = DisplayMetrics()
            wm.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels to dm.heightPixels
        }
    }

    private fun setupDisplay() {
        val (w, h) = realSize()
        screenW = w; screenH = h
        AgentEngine.screenWidth = w; AgentEngine.screenHeight = h
        // capturăm la jumătate de rezoluție: suficient pentru AI și mult mai rapid
        val scale = if (max(w, h) > 1400) 0.5f else 0.75f
        capW = (w * scale).toInt() and 1.inv()
        capH = (h * scale).toInt() and 1.inv()
        val r = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2)
        r.setOnImageAvailableListener({ scheduleProcess() }, handler)
        val old = reader
        reader = r
        val d = display
        if (d == null) {
            display = projection?.createVirtualDisplay(
                "ai-agent", capW, capH, resources.displayMetrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, handler,
            )
        } else {
            d.resize(capW, capH, resources.displayMetrics.densityDpi)
            d.surface = r.surface
        }
        old?.close()
    }

    /** Dacă telefonul se rotește (joc pe orizontală), refacem captura la noile dimensiuni. */
    private val rotationCheck = object : Runnable {
        override fun run() {
            if (projection == null) return
            val (w, h) = realSize()
            if (w != screenW || h != screenH) setupDisplay()
            handler.postDelayed(this, 1000)
        }
    }

    private val processRunnable = Runnable { pending = false; processLatest() }

    private fun scheduleProcess() {
        if (pending) return
        pending = true
        val wait = max(0L, MIN_INTERVAL_MS - (SystemClock.uptimeMillis() - lastProcess))
        handler.postDelayed(processRunnable, wait)
    }

    private fun processLatest() {
        val r = reader ?: return
        val img = try { r.acquireLatestImage() } catch (e: Exception) { null } ?: return
        try {
            val plane = img.planes[0]
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val w = img.width
            val h = img.height
            val padded = Bitmap.createBitmap(rowStride / pixelStride, h, Bitmap.Config.ARGB_8888)
            padded.copyPixelsFromBuffer(plane.buffer)
            val bmp = if (padded.width == w) padded else Bitmap.createBitmap(padded, 0, 0, w, h).also { padded.recycle() }
            synchronized(lock) {
                latest = bmp
                latestTs = SystemClock.uptimeMillis()
                lock.notifyAll()
            }
        } catch (_: Exception) {
        } finally {
            img.close()
            lastProcess = SystemClock.uptimeMillis()
        }
    }

    /**
     * Ultima captură, făcută DUPĂ momentul [after] (ca să vedem efectul acțiunii).
     * Dacă ecranul nu se schimbă, Android nu trimite cadre noi: după [timeoutMs]
     * întoarcem ultima captură disponibilă (ecranul a rămas la fel).
     */
    fun awaitFrame(after: Long, timeoutMs: Long = 700): Frame? {
        val end = SystemClock.uptimeMillis() + timeoutMs
        synchronized(lock) {
            while (latestTs <= after) {
                val left = end - SystemClock.uptimeMillis()
                if (left <= 0) break
                lock.wait(left)
            }
            val bmp = latest ?: return null
            return Frame.from(bmp, screenW, screenH, latestTs)
        }
    }

    fun latestBitmap(): Bitmap? = latest

    private fun startAsForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "AI Gaming Agent", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stopAi = PendingIntent.getService(this, 1,
            Intent(this, ScreenCaptureService::class.java).setAction(ACTION_STOP_AI), PendingIntent.FLAG_IMMUTABLE)
        val stopAll = PendingIntent.getService(this, 2,
            Intent(this, ScreenCaptureService::class.java).setAction(ACTION_STOP_ALL), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("AI Gaming Agent vede ecranul")
            .setContentText("Folosește panoul plutitor 🎮 AI din joc pentru START/STOP.")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "STOP AI", stopAi).build())
            .addAction(Notification.Action.Builder(null, "Oprește captura", stopAll).build())
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        AgentEngine.stop()
        handler.removeCallbacksAndMessages(null)
        runCatching { display?.release() }
        runCatching { reader?.close() }
        runCatching { projection?.stop() }
        display = null; reader = null; projection = null
        thread.quitSafely()
        AgentEngine.notifyChanged()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        const val ACTION_STOP_AI = "ro.aigaming.agent.STOP_AI"
        const val ACTION_STOP_ALL = "ro.aigaming.agent.STOP_ALL"
        private const val CHANNEL = "agent"
        private const val NOTIF_ID = 42
        private const val MIN_INTERVAL_MS = 66L   // ~15 capturi pe secundă

        @Volatile
        var instance: ScreenCaptureService? = null
            private set

        fun start(ctx: Context, code: Int, data: Intent) {
            val i = Intent(ctx, ScreenCaptureService::class.java)
                .putExtra(EXTRA_CODE, code)
                .putExtra(EXTRA_DATA, data)
            ctx.startForegroundService(i)
        }
    }
}
