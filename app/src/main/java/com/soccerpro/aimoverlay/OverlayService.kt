package com.soccerpro.aimoverlay

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import java.util.concurrent.Executors

class OverlayService : Service() {

    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_PROJ_DATA = "proj_data"
        private const val CHANNEL_ID = "soccer_pro_aim_overlay"
        private const val NOTIF_ID = 1042
        private const val PREFS = "soccer_pro_prefs"
    }

    private lateinit var wm: WindowManager
    private lateinit var overlayView: OverlayView
    private lateinit var overlayParams: WindowManager.LayoutParams
    private lateinit var barContainer: LinearLayout
    private lateinit var barParams: WindowManager.LayoutParams

    private lateinit var btnAim: Button
    private lateinit var btnPass: Button
    private lateinit var btnSolve: Button
    private lateinit var btnGoal: Button
    private lateinit var btnAlt: Button
    private lateinit var btnBall: Button
    private lateinit var btnBox: Button
    private lateinit var btnSave: Button
    private lateinit var lblTitle: TextView

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var screenW = 1920
    private var screenH = 1080
    private var screenDpi = 320

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scanExec = Executors.newSingleThreadExecutor()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        screenW = dm.widthPixels
        screenH = dm.heightPixels
        screenDpi = dm.densityDpi

        createNotificationChannel()
        buildOverlayView()
        buildFloatingBar()
        loadPrefs()
        syncButtons()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val stopIntent = PendingIntent.getService(
            this, 0,
            Intent(this, OverlayService::class.java).apply { action = "STOP" },
            PendingIntent.FLAG_IMMUTABLE
        )
        if (intent?.action == "STOP") {
            stopSelf()
            return START_NOT_STICKY
        }

        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("Soccer Pro Aim Active")
            .setContentText("Floating 4-bounce goal ruler is running")
            .addAction(0, "Stop", stopIntent)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, notif)
        }

        if (projection == null && intent != null) {
            val code = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            @Suppress("DEPRECATION")
            val data: Intent? = intent.getParcelableExtra(EXTRA_PROJ_DATA)
            if (code == Activity.RESULT_OK && data != null) {
                setupMediaProjection(code, data)
            }
        }
        return START_STICKY
    }

    private fun setupMediaProjection(code: Int, data: Intent) {
        try {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val mp = mpm.getMediaProjection(code, data)
            mp.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    projection = null
                }
            }, mainHandler)
            projection = mp
            imageReader = ImageReader.newInstance(screenW, screenH, PixelFormat.RGBA_8888, 2)
            virtualDisplay = mp.createVirtualDisplay(
                "SoccerProScan",
                screenW, screenH, screenDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader?.surface, null, mainHandler
            )
        } catch (_: Exception) {
        }
    }

    private fun captureScreenBitmap(): Bitmap? {
        val reader = imageReader ?: return null
        val img = reader.acquireLatestImage() ?: return null
        return try {
            val plane = img.planes[0]
            val buf = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPad = rowStride - pixelStride * screenW
            val bmp = Bitmap.createBitmap(
                screenW + rowPad / pixelStride,
                screenH,
                Bitmap.Config.ARGB_8888
            )
            bmp.copyPixelsFromBuffer(buf)
            if (rowPad > 0) Bitmap.createBitmap(bmp, 0, 0, screenW, screenH) else bmp
        } catch (_: Exception) {
            null
        } finally {
            img.close()
        }
    }

    private fun buildOverlayView() {
        overlayView = OverlayView(this)
        overlayView.pitch = RectF(screenW * 0.11f, screenH * 0.22f, screenW * 0.89f, screenH * 0.96f)

        overlayView.onRequestScanForTap = { tapPt ->
            scanExec.execute {
                val bmp = captureScreenBitmap()
                if (bmp != null) {
                    val snapped = PitchScanner.snapToStrikerCenter(bmp, tapPt.x, tapPt.y, overlayView.pitch.width())
                    val (discs, ball) = PitchScanner.detectPitchObjects(bmp, overlayView.pitch, snapped)
                    mainHandler.post {
                        overlayView.strikerPt = snapped
                        overlayView.otherDiscs = discs
                        if (ball != null) overlayView.ballPt = ball
                        overlayView.recomputeSolver()
                        syncButtons()
                        overlayView.invalidate()
                    }
                } else {
                    mainHandler.post {
                        overlayView.recomputeSolver()
                        syncButtons()
                        overlayView.invalidate()
                    }
                }
            }
        }

        overlayView.onPitchSaved = { r ->
            savePitch(r)
        }

        overlayView.onStatusUpdate = {
            mainHandler.post { syncButtons() }
        }

        overlayParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        wm.addView(overlayView, overlayParams)
    }

    private fun makeBtn(label: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            textSize = 11.5f
            isAllCaps = false
            setTextColor(Color.rgb(226, 232, 240))
            setPadding(22, 8, 22, 8)
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
            background = GradientDrawable().apply {
                setColor(Color.argb(225, 30, 41, 59))
                cornerRadius = 22f
                setStroke(2, Color.argb(170, 71, 85, 105))
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(5, 0, 5, 0) }
            layoutParams = lp
            setOnClickListener { onClick() }
        }
    }

    private fun styleActive(btn: Button, active: Boolean, warn: Boolean = false) {
        val bg = GradientDrawable().apply {
            cornerRadius = 22f
            when {
                warn -> {
                    setColor(Color.rgb(185, 28, 28))
                    setStroke(2, Color.rgb(248, 113, 113))
                }
                active -> {
                    setColor(Color.rgb(5, 150, 105))
                    setStroke(2, Color.rgb(52, 211, 153))
                }
                else -> {
                    setColor(Color.argb(225, 30, 41, 59))
                    setStroke(2, Color.argb(170, 71, 85, 105))
                }
            }
        }
        btn.background = bg
        btn.setTextColor(Color.WHITE)
    }

    private fun buildFloatingBar() {
        barContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(16, 10, 14, 10)
            background = GradientDrawable().apply {
                setColor(Color.argb(235, 9, 13, 26))
                cornerRadius = 32f
                setStroke(3, Color.argb(180, 56, 189, 248))
            }
        }

        lblTitle = TextView(this).apply {
            text = "Pro Aim"
            textSize = 12.5f
            paint.isFakeBoldText = true
            setTextColor(Color.rgb(56, 189, 248))
            setPadding(4, 0, 12, 0)
        }
        var dStartX = 0
        var dStartY = 0
        var tStartX = 0f
        var tStartY = 0f
        lblTitle.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dStartX = barParams.x
                    dStartY = barParams.y
                    tStartX = ev.rawX
                    tStartY = ev.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    barParams.x = dStartX + (ev.rawX - tStartX).toInt()
                    barParams.y = dStartY + (ev.rawY - tStartY).toInt()
                    wm.updateViewLayout(barContainer, barParams)
                    true
                }
                else -> false
            }
        }

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        btnAim = makeBtn("Aim") {
            overlayView.mode = "aim"
            setPassThrough(false)
        }
        btnPass = makeBtn("Pass") {
            overlayView.mode = "aim"
            setPassThrough(!overlayView.passThrough)
        }
        btnSolve = makeBtn("Solve") {
            overlayView.solverOn = !overlayView.solverOn
            saveBool("solver_on", overlayView.solverOn)
            overlayView.recomputeSolver()
            syncButtons()
            overlayView.invalidate()
        }
        btnGoal = makeBtn("Right") {
            overlayView.goalRight = !overlayView.goalRight
            saveBool("goal_right", overlayView.goalRight)
            overlayView.recomputeSolver()
            syncButtons()
            overlayView.invalidate()
        }
        btnAlt = makeBtn("Alt") {
            if (overlayView.solutions.isNotEmpty()) {
                overlayView.solIdx = (overlayView.solIdx + 1) % overlayView.solutions.size
                syncButtons()
                overlayView.invalidate()
            }
        }
        btnBall = makeBtn("Ball") {
            scanExec.execute {
                val bmp = captureScreenBitmap()
                if (bmp != null) {
                    val (discs, ball) = PitchScanner.detectPitchObjects(bmp, overlayView.pitch, overlayView.strikerPt)
                    mainHandler.post {
                        overlayView.otherDiscs = discs
                        if (ball != null) {
                            overlayView.ballPt = ball
                            overlayView.recomputeSolver()
                        } else {
                            overlayView.mode = "place_ball"
                            setPassThrough(false)
                        }
                        syncButtons()
                        overlayView.invalidate()
                    }
                } else {
                    mainHandler.post {
                        overlayView.mode = "place_ball"
                        setPassThrough(false)
                    }
                }
            }
        }
        btnBox = makeBtn("Box") {
            if (overlayView.mode == "pitch") {
                savePitch(overlayView.pitch)
                overlayView.mode = "aim"
            } else {
                overlayView.mode = "pitch"
                setPassThrough(false)
            }
            syncButtons()
            overlayView.invalidate()
        }
        btnSave = makeBtn("Save") {
            savePitch(overlayView.pitch)
            overlayView.mode = "aim"
            syncButtons()
            overlayView.invalidate()
        }
        val btnClear = makeBtn("Clear") {
            overlayView.clearAll()
            syncButtons()
        }
        val btnExit = makeBtn("X") {
            stopSelf()
        }.also { styleActive(it, active = false, warn = true) }

        row.addView(lblTitle)
        row.addView(btnAim)
        row.addView(btnPass)
        row.addView(btnSolve)
        row.addView(btnGoal)
        row.addView(btnAlt)
        row.addView(btnBall)
        row.addView(btnBox)
        row.addView(btnSave)
        row.addView(btnClear)
        row.addView(btnExit)

        val scroller = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
        barContainer.addView(scroller)

        barParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = 18
        }
        wm.addView(barContainer, barParams)
    }

    private fun setPassThrough(enabled: Boolean) {
        overlayView.passThrough = enabled
        overlayParams.flags = if (enabled) {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        }
        wm.updateViewLayout(overlayView, overlayParams)
        syncButtons()
        overlayView.invalidate()
    }

    private fun syncButtons() {
        styleActive(btnAim, overlayView.mode == "aim" && !overlayView.passThrough)
        styleActive(btnPass, overlayView.passThrough)
        btnPass.text = if (overlayView.passThrough) "Pass ON" else "Pass"
        styleActive(btnSolve, overlayView.solverOn)
        btnGoal.visibility = if (overlayView.solverOn) View.VISIBLE else View.GONE
        btnGoal.text = if (overlayView.goalRight) "Goal R" else "Goal L"
        val hasSols = overlayView.solverOn && overlayView.solutions.isNotEmpty()
        btnAlt.visibility = if (hasSols) View.VISIBLE else View.GONE
        if (hasSols) btnAlt.text = "${overlayView.solIdx + 1}/${overlayView.solutions.size}"
        styleActive(btnBall, overlayView.ballPt != null)
        styleActive(btnBox, overlayView.mode == "pitch")
        btnSave.visibility = if (overlayView.mode == "pitch") View.VISIBLE else View.GONE
        styleActive(btnSave, true)
    }

    private fun loadPrefs() {
        val sp = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val l = sp.getFloat("p_l", screenW * 0.11f)
        val t = sp.getFloat("p_t", screenH * 0.22f)
        val r = sp.getFloat("p_r", screenW * 0.89f)
        val b = sp.getFloat("p_b", screenH * 0.96f)
        if (r - l > 120f && b - t > 80f) {
            overlayView.pitch = RectF(l, t, r, b)
        }
        overlayView.solverOn = sp.getBoolean("solver_on", true)
        overlayView.goalRight = sp.getBoolean("goal_right", true)
    }

    private fun savePitch(r: RectF) {
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putFloat("p_l", r.left)
            .putFloat("p_t", r.top)
            .putFloat("p_r", r.right)
            .putFloat("p_b", r.bottom)
            .apply()
    }

    private fun saveBool(k: String, v: Boolean) {
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(k, v).apply()
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(CHANNEL_ID, "Soccer Pro Aim Overlay", NotificationManager.IMPORTANCE_LOW)
        nm.createNotificationChannel(ch)
    }

    override fun onDestroy() {
        super.onDestroy()
        try { wm.removeView(overlayView) } catch (_: Exception) {}
        try { wm.removeView(barContainer) } catch (_: Exception) {}
        try { virtualDisplay?.release() } catch (_: Exception) {}
        try { imageReader?.close() } catch (_: Exception) {}
        try { projection?.stop() } catch (_: Exception) {}
        scanExec.shutdownNow()
    }
}
