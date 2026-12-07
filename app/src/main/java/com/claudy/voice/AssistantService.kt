package com.claudy.voice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.media.MediaRecorder
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors
import java.util.zip.ZipInputStream

/**
 * Runs in the background with a permanent notification:
 * offline wake word ("Hey Claude") -> speech recognition -> Claude -> spoken reply.
 */
class AssistantService : Service(), TextToSpeech.OnInitListener {

    interface Listener {
        fun onState(state: String)
        fun onChat(who: String, text: String)
    }

    companion object {
        @Volatile var instance: AssistantService? = null
        @Volatile var listener: Listener? = null
        @Volatile var state = "off"
        @Volatile var level = 0f
        val chatLog = mutableListOf<Pair<String, String>>()

        const val ACTION_TALK = "talk"
        const val ACTION_MUTE = "mute"
        const val ACTION_QUIT = "quit"
        private const val SMALL_MODEL = "vosk-model-small-en-us-0.15"
        private const val BIG_MODEL = "vosk-model-en-us-0.22-lgraph"
        private const val NOTIF_ID = 7
        // Words missing from a model's vocabulary are skipped by Vosk, so we list a few sound-alikes too.
        private const val GRAMMAR = "[\"hey claude\", \"okay claude\", \"hi claude\", \"hey cloud\", " +
            "\"okay cloud\", \"hey clyde\", \"hey clod\", \"hey claud\", \"hey clawed\", \"claude\", " +
            "\"hey\", \"okay\", \"[unk]\"]"
        private val WAKE = Regex("\\b(hey|hay|okay|ok|hi)[\\s,]+(claude|cloud|clod|claud|clyde|clawed)\\b", RegexOption.IGNORE_CASE)
        private val STOP_WORDS = setOf("stop", "never mind", "nevermind", "cancel", "nothing", "forget it",
            "thanks", "thank you", "that's all", "go to sleep")
    }

    private enum class Mode { NONE, WAKE, COMMAND, BUSY }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var prefs: Prefs
    private lateinit var claude: Claude
    private lateinit var tools: Tools
    private lateinit var audio: AudioManager
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var model: Model? = null
    private var vosk: SpeechService? = null
    private var recognizer: SpeechRecognizer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var focus: AudioFocusRequest? = null
    private var mode = Mode.NONE
    var muted = false
        private set
    private var micBusy = false
    private var afterSpeak: (() -> Unit)? = null
    private var heardSomething = false

    override fun onBind(intent: Intent?): IBinder? = null

    // ================================================================ lifecycle

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = Prefs(this)
        audio = getSystemService(AudioManager::class.java)
        tools = Tools(this, prefs)
        claude = Claude(prefs, tools) { msg -> main.post { info(msg) } }
        startForegroundNow()
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "claude:listening").apply { acquire() }
        tts = TextToSpeech(this, this)
        setState("loading")
        loadModel()
        main.postDelayed(guard, 1500)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TALK -> talkNow()
            ACTION_MUTE -> toggleMute()
            ACTION_QUIT -> {
                quit()
                return START_NOT_STICKY
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        releaseListenFocus()
        stopVosk()
        recognizer?.destroy()
        recognizer = null
        tts?.shutdown()
        model?.close()
        wakeLock?.let { if (it.isHeld) it.release() }
        worker.shutdownNow()
        instance = null
        setState("off")
        super.onDestroy()
    }

    fun quit() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    // ================================================================ notification

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("claude", "Claude listening", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        fun svc(action: String, code: Int) = PendingIntent.getService(
            this, code, Intent(this, AssistantService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE
        )
        val text = when {
            muted -> "Mic off"
            micBusy -> "Paused while another app uses the mic"
            state == "loading" -> "Getting ready..."
            else -> "Say \"Hey Claude\""
        }
        return Notification.Builder(this, "claude")
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Claude")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null as Icon?, "Talk", svc(ACTION_TALK, 1)).build())
            .addAction(Notification.Action.Builder(null as Icon?, if (muted) "Unmute" else "Mute", svc(ACTION_MUTE, 2)).build())
            .addAction(Notification.Action.Builder(null as Icon?, "Quit", svc(ACTION_QUIT, 3)).build())
            .build()
    }

    private fun startForegroundNow() {
        val n = notification()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    private fun refreshNotification() {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification())
    }

    // ================================================================ state + chat

    private fun setState(s: String) {
        if (s == state) return
        state = s
        if (s != "listening") level = 0f
        listener?.onState(s)
    }

    private fun chat(who: String, text: String) {
        synchronized(chatLog) {
            chatLog.add(who to text)
            if (chatLog.size > 200) chatLog.removeAt(0)
        }
        listener?.onChat(who, text)
    }

    private fun info(text: String) = chat("info", text)

    // ================================================================ model

    private fun loadModel() {
        val name = if (prefs.bigWakeModel) BIG_MODEL else SMALL_MODEL
        val size = if (prefs.bigWakeModel) "about 130 MB" else "about 40 MB"
        setState("loading")
        Thread {
            try {
                val dir = File(filesDir, name)
                val done = File(dir, ".ready")
                if (!done.exists()) {
                    main.post { info("Downloading the offline wake-word model ($size, one time only - Wi-Fi recommended)...") }
                    download(name)
                    done.createNewFile()
                    // tidy up the other model so it doesn't waste space
                    File(filesDir, if (name == BIG_MODEL) SMALL_MODEL else BIG_MODEL).deleteRecursively()
                }
                val m = Model(dir.absolutePath)
                main.post {
                    model = m
                    info("Ready! Say \"Hey Claude\", tap Talk, or type below.")
                    startWake()
                    refreshNotification()
                }
            } catch (e: Exception) {
                main.post {
                    info("Couldn't load the speech model: ${e.message}. Check your internet and reopen the app.")
                    setState("error")
                }
            }
        }.start()
    }

    /** Switch wake-word model after the setting changes. */
    fun reloadModel() = main.post {
        stopVosk()
        model?.close()
        model = null
        loadModel()
    }

    private fun download(name: String) {
        val conn = URL("https://alphacephei.com/vosk/models/$name.zip").openConnection() as HttpURLConnection
        conn.connectTimeout = 20000
        conn.readTimeout = 60000
        ZipInputStream(conn.inputStream.buffered()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                val out = File(filesDir, entry.name)
                if (!out.canonicalPath.startsWith(filesDir.canonicalPath)) throw SecurityException("bad zip")
                if (entry.isDirectory) out.mkdirs() else {
                    out.parentFile?.mkdirs()
                    out.outputStream().use { zip.copyTo(it) }
                }
                entry = zip.nextEntry
            }
        }
        conn.disconnect()
    }

    // ================================================================ wake word

    private fun parse(json: String?, key: String): String =
        runCatching { JSONObject(json ?: "{}").optString(key, "") }.getOrDefault("")

    private fun stopVosk() {
        vosk?.let {
            runCatching { it.stop() }
            runCatching { it.shutdown() }
        }
        vosk = null
        wakeThread?.let {
            it.running = false
            if (Thread.currentThread() != it) runCatching { it.join(400) }
        }
        wakeThread = null
    }

    /**
     * Reads the mic itself and runs Vosk with a tiny grammar: it only has to decide between
     * "hey claude"-style phrases and [unk] (anything else). Far more reliable than transcribing
     * everything with the small offline model. It also keeps the audio of the current utterance,
     * so "Hey Claude, play X" said in one breath isn't lost.
     */
    private inner class WakeThread(private val m: Model) : Thread("claude-wake") {
        @Volatile var running = true

        override fun run() {
            var result: ByteArray? = null
            var fired = false
            val rate = 16000
            val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = try {
                // VOICE_COMMUNICATION turns on the phone's call-quality echo cancelling + noise
                // suppression, which removes music playing from the phone's own speaker.
                val source = if (prefs.noiseReduction) MediaRecorder.AudioSource.VOICE_COMMUNICATION
                             else MediaRecorder.AudioSource.VOICE_RECOGNITION
                AudioRecord(source, rate, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, 6400))
            } catch (e: SecurityException) {
                main.post { info("Microphone permission is missing."); setState("error") }
                return
            }
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                rec.release()
                main.post {
                    info("Couldn't open the microphone (another app may be holding it). Retrying...")
                    if (wakeThread === this) { wakeThread = null; main.postDelayed({ startWake() }, 4000) }
                }
                return
            }
            val effects = mutableListOf<android.media.audiofx.AudioEffect>()
            if (prefs.noiseReduction) {
                runCatching { if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(rec.audioSessionId)?.let { it.setEnabled(true); effects.add(it) } }
                runCatching { if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(rec.audioSessionId)?.let { it.setEnabled(true); effects.add(it) } }
                runCatching { if (AutomaticGainControl.isAvailable()) AutomaticGainControl.create(rec.audioSessionId)?.let { it.setEnabled(true); effects.add(it) } }
            }
            val wakeRec = Recognizer(m, rate.toFloat(), GRAMMAR)
            val buf = ShortArray(1600)
            val bytes = ByteArray(3200)
            val utter = ByteArrayOutputStream()
            var spottedAt = 0L
            try {
                rec.startRecording()
                while (running) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n <= 0) { Thread.sleep(20); continue }
                    var sum = 0.0
                    for (i in 0 until n) {
                        val v = buf[i].toInt()
                        sum += (v * v).toDouble()
                        bytes[2 * i] = (v and 0xff).toByte()
                        bytes[2 * i + 1] = ((v shr 8) and 0xff).toByte()
                    }
                    level = (Math.sqrt(sum / n) / 3000.0).toFloat().coerceIn(0f, 1f)
                    if (utter.size() > rate * 2 * 15) utter.reset()
                    utter.write(bytes, 0, n * 2)

                    if (wakeRec.acceptWaveForm(buf, n)) {
                        val text = parse(wakeRec.result, "text")
                        if (prefs.debugWake && text.isNotBlank() && text.replace("[unk]", "").isNotBlank()) {
                            main.post { info("👂 heard: $text") }
                        }
                        val audio = utter.toByteArray()
                        utter.reset()
                        val hit = WAKE.find(text)
                        if (hit != null || spottedAt > 0) {
                            // more words after the wake phrase -> keep this audio and transcribe it
                            val after = if (hit != null) text.substring(hit.range.last + 1) else text
                            result = if (after.contains("[unk]")) audio else null
                            fired = true
                            break
                        }
                    } else if (spottedAt == 0L) {
                        if (WAKE.containsMatchIn(parse(wakeRec.partialResult, "partial"))) {
                            spottedAt = System.currentTimeMillis()
                            main.post { beep(); grabListenFocus(followUp = false); setState("listening") }
                        }
                    } else if (System.currentTimeMillis() - spottedAt > 6000) {
                        result = utter.toByteArray()
                        fired = true
                        break
                    }
                }
            } catch (e: Exception) {
                main.post { info("Mic error: ${e.message}") }
            } finally {
                runCatching { rec.stop() }
                effects.forEach { runCatching { it.release() } }
                rec.release()
                wakeRec.close()
            }
            if (fired) {
                val heardBeep = spottedAt > 0
                val audio = result
                main.post { if (wakeThread === this) onWake(audio, heardBeep) }
            }
        }
    }

    private var wakeThread: WakeThread? = null

    private fun onWake(audio: ByteArray?, alreadyBeeped: Boolean) {
        wakeThread = null
        mode = Mode.BUSY
        if (!alreadyBeeped) beep()
        grabListenFocus(followUp = false)
        val m = model
        if (audio == null || m == null) {
            listenCommand(first = true)
            return
        }
        // said it in one go: transcribe the whole utterance with the full offline vocabulary
        setState("thinking")
        worker.execute {
            val text = runCatching {
                val r = Recognizer(m, 16000f)
                try {
                    r.acceptWaveForm(audio, audio.size)
                    parse(r.finalResult, "text")
                } finally {
                    r.close()
                }
            }.getOrDefault("").replace("[unk]", "").trim()
            main.post { onCommandText(text, first = true) }
        }
    }

    private var listenFocus: AudioFocusRequest? = null

    /** Pause (or lower) music etc. while we listen. Follow-up listening only lowers it. */
    private fun grabListenFocus(followUp: Boolean) {
        if (prefs.focusMode == "off" || listenFocus != null) return
        val type = if (prefs.focusMode == "pause" && !followUp) AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
                   else AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
        val req = AudioFocusRequest.Builder(type)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .build()
        if (audio.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) listenFocus = req
    }

    private fun releaseListenFocus() {
        listenFocus?.let { audio.abandonAudioFocusRequest(it) }
        listenFocus = null
    }

    private fun startWake() {
        releaseListenFocus()
        stopVosk()
        val m = model ?: return
        if (muted) { mode = Mode.NONE; setState("muted"); return }
        if (micBusy) { mode = Mode.NONE; setState("paused"); return }
        mode = Mode.WAKE
        setState("idle")
        wakeThread = WakeThread(m).also { it.start() }
    }

    // ================================================================ command listening

    private fun listenCommand(first: Boolean) {
        stopVosk()
        if (muted) { startWake(); return }
        mode = Mode.COMMAND
        setState("listening")
        grabListenFocus(followUp = !first)
        if (prefs.offlineCommands || !isOnline() || !SpeechRecognizer.isRecognitionAvailable(this)) voskCommand(first)
        else googleCommand(first)
    }

    private fun googleCommand(first: Boolean) {
        val sr = recognizer ?: SpeechRecognizer.createSpeechRecognizer(this).also { recognizer = it }
        sr.setRecognitionListener(object : android.speech.RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) { level = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f) }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { setState("thinking") }
            override fun onError(error: Int) {
                if (mode != Mode.COMMAND) return
                mode = Mode.BUSY
                onCommandText("", first)
            }
            override fun onResults(results: Bundle?) {
                if (mode != Mode.COMMAND) return
                mode = Mode.BUSY
                val all = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                alternatives = all.drop(1).take(2)
                onCommandText(all.firstOrNull() ?: "", first)
            }
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            .putExtra("android.speech.extra.BIASING_STRINGS", arrayListOf(
                "play", "pause", "skip", "next song", "Spotify", "timer", "alarm", "remind me",
                "volume", "open", "flashlight", "Claude"))
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, prefs.speechLanguage)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, prefs.speechLanguage)
            .putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, true)
        sr.startListening(i)
    }

    private fun voskCommand(first: Boolean) {
        val m = model ?: return startWake()
        heardSomething = false
        try {
            vosk = SpeechService(Recognizer(m, 16000f), 16000f).also {
                it.startListening(object : RecognitionListener {
                    override fun onPartialResult(hypothesis: String?) {
                        if (parse(hypothesis, "partial").isNotBlank()) { heardSomething = true; level = 0.6f }
                    }
                    override fun onResult(hypothesis: String?) {
                        val t = parse(hypothesis, "text")
                        if (mode == Mode.COMMAND && t.isNotBlank() && t != "the" && t != "huh") {
                            mode = Mode.BUSY
                            stopVosk()
                            onCommandText(t, first)
                        }
                    }
                    override fun onFinalResult(hypothesis: String?) {}
                    override fun onError(exception: Exception?) { stopVosk(); startWake() }
                    override fun onTimeout() {}
                })
            }
            main.postDelayed(object : Runnable {
                override fun run() {
                    if (mode != Mode.COMMAND) return
                    if (heardSomething) { heardSomething = false; main.postDelayed(this, 6000); return }
                    mode = Mode.BUSY
                    stopVosk()
                    onCommandText("", first)
                }
            }, 7000)
        } catch (e: Exception) {
            startWake()
        }
    }

    private fun onCommandText(raw: String, first: Boolean) {
        val m = WAKE.find(raw)
        val text = (if (m != null) raw.substring(m.range.last + 1) else raw).trim(' ', ',', '.', '!', '?', '-')
        if (text.isBlank()) {
            if (first) speak("Yes?") { listenCommand(first = false) } else startWake()
            return
        }
        if (text.lowercase().trim(' ', '.', '!') in STOP_WORDS) {
            chat("you", text)
            beep()
            startWake()
            return
        }
        answer(text, thenListen = true)
    }

    // ================================================================ Claude + speech

    private var alternatives: List<String> = emptyList()

    private fun isOnline(): Boolean = runCatching {
        val cm = getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }.getOrDefault(true)

    /** Built-in commands (free, work offline). Tries what was heard, then the alternative hearings. */
    private fun tryLocal(candidates: List<String>, online: Boolean): String? {
        if (!prefs.localCommands) return null
        for (c in candidates) {
            val r = runCatching { LocalCommands.handle(c, tools, online) }.getOrNull()
            if (r != null) return r
        }
        return null
    }

    private fun answer(text: String, thenListen: Boolean) {
        stopVosk()
        recognizer?.cancel()
        releaseListenFocus()
        mode = Mode.BUSY
        chat("you", text)
        setState("thinking")
        val alts = alternatives.filter { it.isNotBlank() && !it.equals(text, true) }
        alternatives = emptyList()
        val forClaude = if (alts.isEmpty()) text else "$text\n[other possible hearings: ${alts.joinToString(" | ")}]"
        worker.execute {
            val online = isOnline()
            val local = tryLocal(listOf(text) + alts, online)
            val reply = when {
                local != null -> local
                !online -> LocalCommands.OFFLINE_REPLY
                else -> try {
                    claude.ask(forClaude)
                } catch (e: Exception) {
                    main.post { info("Claude error: ${e.message}") }
                    "Sorry, I couldn't reach my brain just now."
                }
            }
            main.post {
                chat("claude", reply)
                speak(reply) { if (thenListen && !muted) listenCommand(first = false) else startWake() }
            }
        }
    }

    private fun speak(text: String, then: () -> Unit) {
        stopVosk()
        val t = tts
        if (t == null || !ttsReady) { then(); return }
        mode = Mode.BUSY
        setState("speaking")
        afterSpeak = then
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            ).build()
        focus = req
        audio.requestAudioFocus(req)
        applyVoice(t)
        t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "reply")
    }

    private fun finishedSpeaking() {
        focus?.let { audio.abandonAudioFocusRequest(it) }
        focus = null
        val next = afterSpeak
        afterSpeak = null
        next?.invoke()
    }

    override fun onInit(status: Int) {
        val t = tts ?: return
        if (status != TextToSpeech.SUCCESS) {
            info("Text-to-speech isn't available on this phone.")
            return
        }
        ttsReady = true
        t.setLanguage(Locale.getDefault().takeIf { it.language == "en" } ?: Locale.UK)
        applyVoice(t)
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) { if (utteranceId == "reply") main.post { finishedSpeaking() } }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { if (utteranceId == "reply") main.post { finishedSpeaking() } }
            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                if (utteranceId == "reply") main.post { finishedSpeaking() }
            }
        })
    }

    private fun applyVoice(t: TextToSpeech) {
        t.setSpeechRate(prefs.speechRate)
        if (prefs.voice.isNotBlank()) {
            runCatching { t.voices?.firstOrNull { it.name == prefs.voice }?.let { t.setVoice(it) } }
        }
    }

    /** English voices installed on the phone, as (id, label). */
    fun voiceOptions(): List<Pair<String, String>> {
        val voices = runCatching { tts?.voices?.toList() }.getOrNull() ?: return emptyList()
        return voices
            .filter { it.locale.language == "en" && !it.features.contains("notInstalled") }
            .sortedWith(compareBy({ it.locale.displayCountry }, { it.isNetworkConnectionRequired }, { it.name }))
            .groupBy { it.locale.displayCountry }
            .flatMap { (country, list) ->
                list.mapIndexed { i, v ->
                    v.name to "English ($country) - voice ${i + 1}" + if (v.isNetworkConnectionRequired) " (online)" else ""
                }
            }
    }

    fun preview(voiceName: String, rate: Float) {
        val t = tts ?: return
        if (!ttsReady) return
        runCatching { t.voices?.firstOrNull { it.name == voiceName }?.let { t.setVoice(it) } }
        t.setSpeechRate(rate)
        t.speak("Hello! This is what I'd sound like. Rather nice, isn't it?", TextToSpeech.QUEUE_FLUSH, null, "preview")
    }

    private fun beep() {
        runCatching {
            val tg = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 70)
            tg.startTone(ToneGenerator.TONE_PROP_BEEP2, 150)
            main.postDelayed({ tg.release() }, 400)
        }
    }

    // ================================================================ controls (call from main thread)

    fun talkNow() = main.post {
        if (model == null) return@post
        if (muted) { muted = false; refreshNotification() }
        tts?.stop()
        afterSpeak = null
        stopVosk()
        beep()
        grabListenFocus(followUp = false)
        listenCommand(first = false)
    }

    fun toggleMute() = main.post {
        muted = !muted
        if (muted) {
            stopVosk()
            recognizer?.cancel()
            releaseListenFocus()
            mode = Mode.NONE
            setState("muted")
        } else {
            startWake()
        }
        refreshNotification()
    }

    fun stopSpeaking() = main.post {
        tts?.stop()
    }

    /** Typed message from the chat box: full written answer, spoken only if "read aloud" is on. */
    fun submitText(text: String) = main.post {
        chat("you", text)
        setState("thinking")
        worker.execute {
            val online = isOnline()
            val local = tryLocal(listOf(text), online)
            val reply = when {
                local != null -> local
                !online -> LocalCommands.OFFLINE_REPLY
                else -> try {
                    claude.ask(text, chat = true)
                } catch (e: Exception) {
                    main.post { info("Claude error: ${e.message}") }
                    "Sorry, I couldn't reach my brain just now."
                }
            }
            main.post {
                chat("claude", reply)
                if (prefs.readTyped) {
                    speak(reply.replace(Regex("(?m)^\\s*-\\s+"), "")) { startWake() }
                } else if (mode == Mode.WAKE) {
                    setState("idle")
                } else if (mode != Mode.COMMAND) {
                    startWake()
                }
            }
        }
    }

    fun newChat() = main.post {
        worker.execute { claude.reset() }
        synchronized(chatLog) { chatLog.clear() }
    }

    // ================================================================ mic sharing

    /** Pause while another app (call, Discord, voice notes, camera video...) uses the mic. */
    private val guard = object : Runnable {
        override fun run() {
            try {
                if (!prefs.pauseForOtherApps) {
                    if (micBusy) { micBusy = false; startWake(); refreshNotification() }
                } else if (mode == Mode.WAKE || micBusy) {
                    val configs = audio.activeRecordingConfigurations
                    val listening = vosk != null || wakeThread != null
                    val ours = if (listening) 1 else 0
                    val inCall = audio.mode == AudioManager.MODE_IN_CALL ||
                        audio.mode == AudioManager.MODE_IN_COMMUNICATION
                    val silenced = Build.VERSION.SDK_INT >= 29 && listening &&
                        configs.any { it.isClientSilenced }
                    val busy = inCall || configs.size > ours || silenced
                    if (busy && !micBusy) {
                        micBusy = true
                        info("Another app is using the mic, so I'm pausing.")
                        stopVosk()
                        mode = Mode.NONE
                        setState("paused")
                        refreshNotification()
                    } else if (!busy && micBusy) {
                        micBusy = false
                        info("Mic is free again.")
                        startWake()
                        refreshNotification()
                    }
                }
            } catch (_: Exception) {
            }
            main.postDelayed(this, 1500)
        }
    }
}
