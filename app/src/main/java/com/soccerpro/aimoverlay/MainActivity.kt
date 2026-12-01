package com.soccerpro.aimoverlay

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var btnOverlayPerm: Button
    private lateinit var btnLaunch: Button
    private lateinit var txtStatus: TextView

    private val overlayLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { refreshState() }

    private val mediaProjLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode != Activity.RESULT_OK || res.data == null) {
            txtStatus.text = "Screen capture cancelled — grant screen capture to launch."
            return@registerForActivityResult
        }
        val svc = Intent(this, OverlayService::class.java).apply {
            putExtra(OverlayService.EXTRA_RESULT_CODE, res.resultCode)
            putExtra(OverlayService.EXTRA_PROJ_DATA, res.data)
        }
        ContextCompat.startForegroundService(this, svc)
        txtStatus.text = "Overlay active! Switch to Soccer Stars now."
        moveTaskToBack(true)
    }

    private val notifLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refreshState() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.rgb(9, 13, 26))
            setPadding(48, 84, 48, 48)
        }

        val title = TextView(this).apply {
            text = "Soccer Pro Aim"
            textSize = 28f
            paint.isFakeBoldText = true
            setTextColor(Color.WHITE)
        }
        val subtitle = TextView(this).apply {
            text = "Mobile 4-Bounce Goal Solver & Floating Pitch Ruler"
            textSize = 14f
            setTextColor(Color.rgb(148, 163, 184))
            setPadding(0, 12, 0, 40)
        }

        txtStatus = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.rgb(56, 189, 248))
            setPadding(0, 0, 0, 28)
        }

        btnOverlayPerm = makeActionButton("1. Grant Overlay Permission", Color.rgb(30, 41, 59)) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            overlayLauncher.launch(intent)
        }

        btnLaunch = makeActionButton("2. Start Screen Scanner & Floating Overlay", Color.rgb(5, 150, 105)) {
            if (!Settings.canDrawOverlays(this)) {
                txtStatus.text = "Please grant 'Display over other apps' first."
                return@makeActionButton
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjLauncher.launch(mpm.createScreenCaptureIntent())
        }

        val btnStop = makeActionButton("Stop Overlay Service", Color.rgb(127, 29, 29)) {
            stopService(Intent(this, OverlayService::class.java))
            txtStatus.text = "Overlay stopped."
        }

        val guide = TextView(this).apply {
            text = "\nQuick Guide:\n" +
                "• Tap 'Box' once over Soccer Stars to align pitch walls, then tap 'Save'.\n" +
                "• Drag from your striker in 'Aim' mode to compute 4-bounce goal lines & orange PULL HERE marker.\n" +
                "• Tap 'Pass' to lock the guide on screen and drag directly inside Soccer Stars!"
            textSize = 13f
            setTextColor(Color.rgb(203, 213, 225))
            setPadding(0, 36, 0, 0)
        }

        root.addView(title)
        root.addView(subtitle)
        root.addView(txtStatus)
        root.addView(btnOverlayPerm)
        root.addView(btnLaunch)
        root.addView(btnStop)
        root.addView(guide)
        setContentView(root)
        refreshState()
    }

    override fun onResume() {
        super.onResume()
        refreshState()
    }

    private fun refreshState() {
        val canDraw = Settings.canDrawOverlays(this)
        btnOverlayPerm.text = if (canDraw) "1. Overlay Permission Granted" else "1. Grant Overlay Permission"
        btnOverlayPerm.isEnabled = !canDraw
        btnLaunch.isEnabled = canDraw
        txtStatus.text = if (canDraw) {
            "Ready! Tap button 2 to start Screen Scanner & Floating Bar."
        } else {
            "Step 1 required: Allow 'Display over other apps'."
        }
    }

    private fun makeActionButton(label: String, bgColor: Int, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            textSize = 15f
            isAllCaps = false
            setTextColor(Color.WHITE)
            setPadding(32, 26, 32, 26)
            background = GradientDrawable().apply {
                setColor(bgColor)
                cornerRadius = 24f
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 0, 0, 20) }
            layoutParams = lp
            setOnClickListener { onClick() }
        }
    }
}
