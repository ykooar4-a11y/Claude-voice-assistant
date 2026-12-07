package com.claudy.voice

import android.content.Context

class Prefs(ctx: Context) {
    private val p = ctx.getSharedPreferences("claude_voice", Context.MODE_PRIVATE)

    var apiKey: String
        get() = p.getString("api_key", "") ?: ""
        set(v) = p.edit().putString("api_key", v).apply()

    var model: String
        get() = p.getString("model", "claude-haiku-5-5") ?: "claude-haiku-5-5"
        set(v) = p.edit().putString("model", v).apply()

    var voice: String
        get() = p.getString("voice", "") ?: ""
        set(v) = p.edit().putString("voice", v).apply()

    var speechRate: Float
        get() = p.getFloat("rate", 1.05f)
        set(v) = p.edit().putFloat("rate", v).apply()

    var musicApp: String
        get() = p.getString("music_app", "spotify") ?: "spotify"
        set(v) = p.edit().putString("music_app", v).apply()

    var webSearch: Boolean
        get() = p.getBoolean("web_search", true)
        set(v) = p.edit().putBoolean("web_search", v).apply()

    var pauseForOtherApps: Boolean
        get() = p.getBoolean("pause_other", true)
        set(v) = p.edit().putBoolean("pause_other", v).apply()

    var bigWakeModel: Boolean
        get() = p.getBoolean("big_wake", true)
        set(v) = p.edit().putBoolean("big_wake", v).apply()

    var debugWake: Boolean
        get() = p.getBoolean("debug_wake", false)
        set(v) = p.edit().putBoolean("debug_wake", v).apply()

    /** Language Google speech recognition listens for (BCP-47, e.g. en-US, en-GB). */
    var speechLanguage: String
        get() = p.getString("speech_lang", "en-US") ?: "en-US"
        set(v) = p.edit().putString("speech_lang", v).apply()

    var noiseReduction: Boolean
        get() = p.getBoolean("noise_reduction", true)
        set(v) = p.edit().putBoolean("noise_reduction", v).apply()

    /** What happens to music when you say "Hey Claude": pause, duck (lower) or off. */
    var focusMode: String
        get() = p.getString("focus_mode", "pause") ?: "pause"
        set(v) = p.edit().putString("focus_mode", v).apply()

    var localCommands: Boolean
        get() = p.getBoolean("local_cmds", true)
        set(v) = p.edit().putBoolean("local_cmds", v).apply()

    var readTyped: Boolean
        get() = p.getBoolean("read_typed", false)
        set(v) = p.edit().putBoolean("read_typed", v).apply()

    var offlineCommands: Boolean
        get() = p.getBoolean("offline_cmd", false)
        set(v) = p.edit().putBoolean("offline_cmd", v).apply()
}
