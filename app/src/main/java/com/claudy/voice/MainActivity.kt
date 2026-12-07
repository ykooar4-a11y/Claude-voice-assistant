package com.claudy.voice

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView

class MainActivity : Activity(), AssistantService.Listener {

    companion object {
        @Volatile var visible = false
        private val BG = Color.parseColor("#1B1A18")
        private val PANEL = Color.parseColor("#262421")
        private val FG = Color.parseColor("#ECE8E1")
        private val DIM = Color.parseColor("#8F8A82")
        private val ACCENT = Color.parseColor("#D97757")
        private val YOU = Color.parseColor("#8AB4F8")
        private val STATUS = mapOf(
            "off" to "Not running", "loading" to "Waking up...", "idle" to "Say \"Hey Claude\"",
            "listening" to "Listening...", "thinking" to "Thinking...", "speaking" to "Speaking",
            "paused" to "Paused - another app is using the mic", "muted" to "Mic off",
            "error" to "Something went wrong - see below"
        )
    }

    private lateinit var prefs: Prefs
    private lateinit var status: TextView
    private lateinit var chatBox: LinearLayout
    private lateinit var chatScroll: ScrollView
    private lateinit var setupBox: LinearLayout
    private lateinit var muteBtn: Button
    private lateinit var input: EditText

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, radius: Int = 14) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
    }

    private fun button(text: String, bg: Int = PANEL, fg: Int = FG, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        setTextColor(fg)
        background = rounded(bg, 20)
        setPadding(dp(16), dp(6), dp(16), dp(6))
        minHeight = 0
        minimumHeight = 0
        setOnClickListener { onClick() }
    }

    // ================================================================ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        window.statusBarColor = BG
        window.navigationBarColor = BG
        buildUi()
        if (prefs.apiKey.isBlank()) openSettings(firstRun = true) else ensurePermissionsAndStart()
    }

    override fun onResume() {
        super.onResume()
        visible = true
        AssistantService.listener = this
        renderChat()
        onState(AssistantService.state)
        refreshSetup()
    }

    override fun onPause() {
        visible = false
        AssistantService.listener = null
        super.onPause()
    }

    // ================================================================ UI

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            setPadding(dp(16), dp(8), dp(16), dp(12))
            fitsSystemWindows = true
        }

        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(TextView(this).apply {
            text = "Claude"; textSize = 22f; setTextColor(FG); typeface = Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        top.addView(button("⚙", BG, DIM) { openSettings(false) })
        root.addView(top)

        root.addView(OrbView(this), LinearLayout.LayoutParams(MATCH_PARENT, dp(210)))
        status = TextView(this).apply { setTextColor(DIM); gravity = Gravity.CENTER; textSize = 14f }
        root.addView(status, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val controls = LinearLayout(this).apply { gravity = Gravity.CENTER; setPadding(0, dp(10), 0, dp(6)) }
        val lp = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { setMargins(dp(4), 0, dp(4), 0) }
        controls.addView(button("🎙 Talk", ACCENT, BG) { withService { it.talkNow() } }, lp)
        muteBtn = button("Mute", PANEL, FG) { withService { it.toggleMute() } }
        controls.addView(muteBtn, lp)
        controls.addView(button("■ Stop", PANEL, FG) { withService { it.stopSpeaking() } }, lp)
        root.addView(controls)

        setupBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(setupBox)

        val chatHead = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(8), 0, 0) }
        chatHead.addView(Switch(this).apply {
            text = "Read typed replies aloud"; textSize = 12f; setTextColor(DIM); isChecked = prefs.readTyped
            setOnCheckedChangeListener { _, on -> prefs.readTyped = on }
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        chatHead.addView(button("＋ New chat", BG, DIM) {
            AssistantService.instance?.newChat()
            synchronized(AssistantService.chatLog) { AssistantService.chatLog.clear() }
            chatBox.removeAllViews()
            thinking = null
            addChatView("info", "New chat started - Claude has forgotten the previous conversation.")
        })
        root.addView(chatHead)

        chatBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(8), dp(8), dp(8)) }
        chatScroll = ScrollView(this).apply { background = rounded(PANEL); addView(chatBox) }
        root.addView(chatScroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = dp(4) })

        val bottom = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(8), 0, 0) }
        input = EditText(this).apply {
            hint = "Type to Claude..."
            setHintTextColor(DIM); setTextColor(FG)
            background = rounded(PANEL, 20)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            imeOptions = EditorInfo.IME_ACTION_SEND
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_SEND) { send(); true } else false }
        }
        bottom.addView(input, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        bottom.addView(button("Send", ACCENT, BG) { send() },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = dp(8) })
        root.addView(bottom)

        setContentView(root)
    }

    private fun refreshSetup() {
        setupBox.removeAllViews()
        fun row(text: String, action: String, onClick: () -> Unit) {
            val r = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL; background = rounded(PANEL)
                setPadding(dp(12), dp(6), dp(6), dp(6))
            }
            r.addView(TextView(this).apply { this.text = text; setTextColor(FG); textSize = 13f },
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            r.addView(button(action, ACCENT, BG, onClick))
            setupBox.addView(r, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) })
        }
        if (!Settings.canDrawOverlays(this)) {
            row("Let Claude open apps, music & alarms while you're in other apps", "Allow opening apps") {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
        }
        val pm = getSystemService(PowerManager::class.java)
        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            row("Stop Android from killing Claude in the background", "Allow") {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            }
        }
        if (AssistantService.instance == null && prefs.apiKey.isNotBlank()) {
            row("Claude isn't running", "Start") { ensurePermissionsAndStart() }
        }
    }

    private fun renderChat() {
        chatBox.removeAllViews()
        val items = synchronized(AssistantService.chatLog) { AssistantService.chatLog.toList() }
        thinking = null
        items.forEach { addChatView(it.first, it.second) }
        scrollDown()
    }

    private var thinking: TextView? = null

    private fun setThinking(on: Boolean) {
        if (on && thinking == null) {
            val tv = TextView(this).apply {
                text = "Claude is thinking…"; setTextColor(DIM); textSize = 13f
                setTypeface(typeface, Typeface.ITALIC); setPadding(dp(6), dp(4), 0, dp(4))
            }
            thinking = tv
            chatBox.addView(tv)
            scrollDown()
        } else if (!on) {
            thinking?.let { chatBox.removeView(it) }
            thinking = null
        }
    }

    private fun addChatView(who: String, text: String) {
        if (who != "info") setThinking(false)
        if (who == "info") {
            chatBox.addView(TextView(this).apply {
                this.text = text; setTextColor(DIM); textSize = 11f; gravity = Gravity.CENTER
                setPadding(dp(8), dp(2), dp(8), dp(6))
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            return
        }
        val mine = who == "you"
        val bubble = TextView(this).apply {
            this.text = text
            setTextColor(FG)
            textSize = 15f
            background = rounded(if (mine) Color.parseColor("#34486B") else Color.parseColor("#36322D"), 16)
            setPadding(dp(14), dp(9), dp(14), dp(9))
            setTextIsSelectable(true)
            maxWidth = (resources.displayMetrics.widthPixels * 0.78).toInt()
        }
        val lp = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
            gravity = if (mine) Gravity.END else Gravity.START
            topMargin = dp(4); bottomMargin = dp(4)
        }
        chatBox.addView(bubble, lp)
    }

    private fun scrollDown() = chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }

    private fun send() {
        val text = input.text.toString().trim()
        if (text.isEmpty()) return
        input.setText("")
        withService { it.submitText(text) }
    }

    private fun withService(f: (AssistantService) -> Unit) {
        val s = AssistantService.instance
        if (s != null) f(s) else ensurePermissionsAndStart()
    }

    // ================================================================ service callbacks (main thread)

    override fun onState(state: String) {
        runOnUiThread {
            status.text = STATUS[state] ?: state
            setThinking(state == "thinking")
            muteBtn.text = if (state == "muted") "Unmute" else "Mute"
            if (state != "off") refreshSetupIfStarted()
        }
    }

    private var lastRunning = false
    private fun refreshSetupIfStarted() {
        val running = AssistantService.instance != null
        if (running != lastRunning) { lastRunning = running; refreshSetup() }
    }

    override fun onChat(who: String, text: String) {
        runOnUiThread { addChatView(who, text); scrollDown() }
    }

    // ================================================================ permissions + start

    private fun ensurePermissionsAndStart() {
        val needed = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            needed += Manifest.permission.RECORD_AUDIO
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            needed += Manifest.permission.POST_NOTIFICATIONS
        if (needed.isEmpty()) startService() else requestPermissions(needed.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) startService()
        else status.text = "Claude needs the microphone to hear you."
    }

    private fun startService() {
        if (AssistantService.instance == null) {
            startForegroundService(Intent(this, AssistantService::class.java))
        }
        status.postDelayed({ refreshSetup() }, 800)
    }

    // ================================================================ settings

    private fun openSettings(firstRun: Boolean) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(8)) }
        fun label(t: String, small: Boolean = false) = box.addView(TextView(this).apply {
            text = t; setTextColor(if (small) DIM else FG); textSize = if (small) 12f else 14f
            if (!small) typeface = Typeface.DEFAULT_BOLD
            setPadding(0, if (small) 0 else dp(14), 0, dp(4))
        })

        if (firstRun) {
            label("Welcome! Paste your Anthropic API key to get started.")
            label("console.anthropic.com → Billing (add a little credit) → API Keys → Create Key. " +
                "You can use the same key as on your PC.", small = true)
        }
        label("Anthropic API key")
        val key = EditText(this).apply {
            setText(prefs.apiKey); setTextColor(FG)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        box.addView(key)

        label("Voice")
        val voices = AssistantService.instance?.voiceOptions().orEmpty()
        val voiceIds = listOf("") + voices.map { it.first }
        val voiceSpin = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("Phone's default voice") + voices.map { it.second })
            setSelection(voiceIds.indexOf(prefs.voice).coerceAtLeast(0))
        }
        box.addView(voiceSpin)
        if (voices.isEmpty()) label("Start Claude first to see every voice on your phone. More voices: " +
            "Settings → Text-to-speech → Speech Services by Google → Install voice data.", small = true)

        label("Talking speed")
        val rate = SeekBar(this).apply { max = 150; progress = ((prefs.speechRate - 0.5f) * 100).toInt() }
        box.addView(rate)
        box.addView(button("▶ Preview voice") {
            AssistantService.instance?.preview(voiceIds[voiceSpin.selectedItemPosition], 0.5f + rate.progress / 100f)
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(6) })

        label("Speech language")
        val langs = listOf("en-US", "en-GB", "en-AU", "en-IN", "en-CA", "es-419")
        val langSpin = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("English (US)", "English (UK)", "English (Australia)", "English (India)",
                    "English (Canada)", "Español (Latinoamérica)"))
            setSelection(langs.indexOf(prefs.speechLanguage).coerceAtLeast(0))
        }
        box.addView(langSpin)
        label("The language you speak your requests in. (The wake word is always \"Hey Claude\".)", small = true)

        label("When you say \"Hey Claude\" while music is playing")
        val focusModes = listOf("pause", "duck", "off")
        val focusSpin = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("Pause it while I listen", "Turn it down while I listen", "Leave it alone"))
            setSelection(focusModes.indexOf(prefs.focusMode).coerceAtLeast(0))
        }
        box.addView(focusSpin)

        label("Brain")
        val models = listOf("claude-haiku-5-5", "claude-sonnet-5-5", "claude-opus-5-5")
        val modelSpin = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("Haiku - fastest, cheapest", "Sonnet - smarter", "Opus - smartest, slower"))
            setSelection(models.indexOf(prefs.model).coerceAtLeast(0))
        }
        box.addView(modelSpin)

        label("Music app")
        val apps = listOf("spotify", "youtube_music", "any")
        val musicSpin = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("Spotify", "YouTube Music", "Whatever's installed"))
            setSelection(apps.indexOf(prefs.musicApp).coerceAtLeast(0))
        }
        box.addView(musicSpin)

        fun toggle(t: String, v: Boolean) = Switch(this).apply {
            text = t; isChecked = v; setTextColor(FG); setPadding(0, dp(10), 0, 0)
        }.also { box.addView(it) }
        val web = toggle("Search the web (weather, news, scores)", prefs.webSearch)
        val noise = toggle("Noise reduction (hear me over music and background noise)", prefs.noiseReduction)
        val bigWake = toggle("High-accuracy wake word (one-time 130 MB download, a bit more battery)", prefs.bigWakeModel)
        val debug = toggle("Show what the wake-word listener hears (for troubleshooting)", prefs.debugWake)
        val local = toggle("Do simple commands on the phone (free, works offline)", prefs.localCommands)
        val pause = toggle("Pause while other apps use the mic", prefs.pauseForOtherApps)
        val offline = toggle("Offline speech recognition (more private, less accurate)", prefs.offlineCommands)

        val dialog = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(if (firstRun) "Set up Claude" else "Settings")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Save", null)
            .setNegativeButton(if (firstRun) "Later" else "Cancel", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val k = key.text.toString().trim()
                if (k.isEmpty()) { key.error = "I need a key to think!"; return@setOnClickListener }
                prefs.apiKey = k
                prefs.voice = voiceIds[voiceSpin.selectedItemPosition]
                prefs.speechRate = 0.5f + rate.progress / 100f
                prefs.model = models[modelSpin.selectedItemPosition]
                prefs.musicApp = apps[musicSpin.selectedItemPosition]
                prefs.webSearch = web.isChecked
                prefs.pauseForOtherApps = pause.isChecked
                prefs.localCommands = local.isChecked
                prefs.debugWake = debug.isChecked
                prefs.focusMode = focusModes[focusSpin.selectedItemPosition]
                val noiseChanged = prefs.noiseReduction != noise.isChecked
                prefs.noiseReduction = noise.isChecked
                prefs.speechLanguage = langs[langSpin.selectedItemPosition]
                if (bigWake.isChecked != prefs.bigWakeModel) {
                    prefs.bigWakeModel = bigWake.isChecked
                    AssistantService.instance?.reloadModel()
                } else if (noiseChanged) {
                    AssistantService.instance?.reloadModel()  // restarts the mic with the new setting
                }
                prefs.offlineCommands = offline.isChecked
                dialog.dismiss()
                ensurePermissionsAndStart()
            }
        }
        dialog.show()
    }
}

