package com.whisperbubble.app

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.ArrayAdapter
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText

class MainActivity : AppCompatActivity() {

    private lateinit var apiKeyInput: TextInputEditText
    private lateinit var modelSpinner: Spinner
    private lateinit var languageSpinner: Spinner
    private lateinit var showModeSpinner: Spinner
    private lateinit var opacityLabel: TextView
    private lateinit var opacitySeek: SeekBar
    private lateinit var btnMic: MaterialButton
    private lateinit var btnOverlay: MaterialButton
    private lateinit var btnAccessibility: MaterialButton
    private lateinit var btnToggle: MaterialButton

    /** True while the Start flow is waiting on a permission dialog. */
    private var pendingStart = false

    private val micLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val resume = pendingStart
            pendingStart = false
            if (granted) {
                if (resume) startBubbleFlow()
            } else {
                toast("Microphone permission is required.")
                // After a permanent denial Android won't show the dialog again.
                if (!shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
                    openAppSettings()
                }
            }
            refreshUi()
        }

    private val notifLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
            val resume = pendingStart
            pendingStart = false
            if (resume) startBubbleFlow()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        apiKeyInput = findViewById(R.id.apiKeyInput)
        modelSpinner = findViewById(R.id.modelSpinner)
        languageSpinner = findViewById(R.id.languageSpinner)
        showModeSpinner = findViewById(R.id.showModeSpinner)
        opacityLabel = findViewById(R.id.opacityLabel)
        opacitySeek = findViewById(R.id.opacitySeek)
        btnMic = findViewById(R.id.btnMic)
        btnOverlay = findViewById(R.id.btnOverlay)
        btnAccessibility = findViewById(R.id.btnAccessibility)
        btnToggle = findViewById(R.id.btnToggle)

        modelSpinner.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, Prefs.MODELS.map { it.second }
        )
        languageSpinner.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, Prefs.LANGUAGES.map { it.second }
        )
        showModeSpinner.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, Prefs.SHOW_MODES.map { it.second }
        )
        loadSettings()

        // The opacity is saved as you drag, so a running bubble updates live.
        opacitySeek.max = 90 // 10%..100%
        opacitySeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val percent = progress + 10
                opacityLabel.text = "Idle opacity: $percent%"
                if (fromUser) Prefs.setOpacity(this@MainActivity, percent)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}

            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        val savedOpacity = Prefs.opacity(this)
        opacitySeek.progress = savedOpacity - 10
        opacityLabel.text = "Idle opacity: $savedOpacity%"

        findViewById<MaterialButton>(R.id.btnHistory).setOnClickListener {
            startActivity(Intent(this, HistoryActivity::class.java))
        }
        findViewById<MaterialButton>(R.id.btnGetKey).setOnClickListener {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://console.groq.com/keys")))
        }

        btnMic.setOnClickListener {
            if (!hasMic()) {
                pendingStart = false
                micLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
        btnOverlay.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) openOverlaySettings()
        }
        btnAccessibility.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        findViewById<MaterialButton>(R.id.btnAppInfo).setOnClickListener { openAppSettings() }
        btnToggle.setOnClickListener { onToggleClicked() }

        // Sideloaded apps hit "restricted settings" for accessibility on Android 13+.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            findViewById<TextView>(R.id.restrictedHint).visibility = View.VISIBLE
            findViewById<MaterialButton>(R.id.btnAppInfo).visibility = View.VISIBLE
        }
    }

    override fun onResume() {
        super.onResume()
        refreshUi()
    }

    override fun onPause() {
        saveSettings()
        super.onPause()
    }

    // ---------------------------------------------------------------- start / stop

    private fun onToggleClicked() {
        if (BubbleService.running) {
            stopService(Intent(this, BubbleService::class.java))
            scheduleRefresh()
            return
        }
        saveSettings()
        startBubbleFlow()
    }

    /** Checks each requirement in turn; stops at the first one that needs the user. */
    private fun startBubbleFlow() {
        if (Prefs.apiKey(this).isBlank()) {
            toast("Paste your Groq API key first.")
            apiKeyInput.requestFocus()
            return
        }
        if (!hasMic()) {
            pendingStart = true
            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            toast("Turn on “Display over other apps”, then tap Start again.")
            openOverlaySettings()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED &&
            !Prefs.notifAsked(this)
        ) {
            Prefs.setNotifAsked(this)
            pendingStart = true
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }

        ContextCompat.startForegroundService(this, Intent(this, BubbleService::class.java))
        scheduleRefresh()
        if (!isAccessibilityEnabled()) {
            toast("Bubble started. Enable the accessibility service to type text automatically.")
        }
    }

    // ---------------------------------------------------------------- settings

    private fun loadSettings() {
        apiKeyInput.setText(Prefs.apiKey(this))
        modelSpinner.setSelection(
            Prefs.MODELS.indexOfFirst { it.first == Prefs.model(this) }.coerceAtLeast(0)
        )
        languageSpinner.setSelection(
            Prefs.LANGUAGES.indexOfFirst { it.first == Prefs.language(this) }.coerceAtLeast(0)
        )
        showModeSpinner.setSelection(
            Prefs.SHOW_MODES.indexOfFirst { it.first == Prefs.showMode(this) }.coerceAtLeast(0)
        )
    }

    private fun saveSettings() {
        val key = apiKeyInput.text?.toString().orEmpty().replace(Regex("\\s"), "")
        Prefs.setApiKey(this, key)
        Prefs.setModel(this, Prefs.MODELS[modelSpinner.selectedItemPosition.coerceAtLeast(0)].first)
        Prefs.setLanguage(
            this, Prefs.LANGUAGES[languageSpinner.selectedItemPosition.coerceAtLeast(0)].first
        )
        Prefs.setShowMode(
            this, Prefs.SHOW_MODES[showModeSpinner.selectedItemPosition.coerceAtLeast(0)].first
        )
    }

    // ---------------------------------------------------------------- UI state

    private fun refreshUi() {
        val mic = hasMic()
        btnMic.text = if (mic) "✓ Microphone allowed" else "Allow microphone"
        btnMic.isEnabled = !mic

        val overlay = Settings.canDrawOverlays(this)
        btnOverlay.text = if (overlay) "✓ Display over other apps allowed" else "Allow display over other apps"
        btnOverlay.isEnabled = !overlay

        val accessibility = isAccessibilityEnabled()
        btnAccessibility.text =
            if (accessibility) "✓ Accessibility service on (types the text)"
            else "Turn on accessibility service (types the text)"
        // Stays tappable so you can reopen the settings page and switch it off.

        btnToggle.text = if (BubbleService.running) "Stop bubble" else "Start bubble"
    }

    /** The service flag flips a moment after startService/stopService returns. */
    private fun scheduleRefresh() {
        btnToggle.postDelayed({ refreshUi() }, 400)
    }

    private fun hasMic(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun isAccessibilityEnabled(): Boolean {
        val enabled = Settings.Secure.getString(
            contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        val me = ComponentName(this, TextInsertService::class.java)
        val full = me.flattenToString()
        val short = me.flattenToShortString()
        return enabled.split(':').any {
            it.equals(full, ignoreCase = true) || it.equals(short, ignoreCase = true)
        }
    }

    private fun openOverlaySettings() {
        startActivity(
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
        )
    }

    private fun openAppSettings() {
        startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
        )
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }
}
