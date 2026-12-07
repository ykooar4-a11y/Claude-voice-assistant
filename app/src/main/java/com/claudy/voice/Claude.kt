package com.claudy.voice

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Talks to Claude over the Anthropic API and runs tools when Claude asks. Call from a background thread. */
class Claude(private val prefs: Prefs, private val tools: Tools, private val log: (String) -> Unit) {

    private val turns = mutableListOf<JSONArray>()
    private var last = 0L
    private var webOk = true

    fun reset() { turns.clear() }

    private fun system(chat: Boolean): String {
        val now = SimpleDateFormat("EEEE d MMMM yyyy, HH:mm", Locale.getDefault()).format(Date())
        if (chat) return """You are Claude, made by Anthropic, chatting by text with this person inside the Claude Voice app on their Android phone. Be your normal helpful, thoughtful, warm and witty self, and answer as fully as the question deserves. The chat shows plain text only: short paragraphs and simple "-" bullet lines are fine, but no markdown headings, bold, tables or code fences.

You also have tools to act on the phone: play music, control playback and volume, open apps, open Google, YouTube or Maps searches and websites, set timers and alarms in the Clock app, and toggle the flashlight. Use them when asked, and use web search for current info.
Current local date and time: $now."""
        return """You are Claude, made by Anthropic, living on this person's Android phone as their personal voice assistant, like a smart speaker but much cleverer. Everything you write is read aloud by text-to-speech, so answer in plain spoken English, usually one to three short sentences. No markdown, lists, emoji, URLs or code unless asked. Write numbers, times and units the way they'd be said aloud. If a request is unclear, ask one short question.

You can act on the phone with your tools: play music (Spotify by default), control playback and volume, open apps, open Google, YouTube or Maps searches, open websites, set timers and alarms in the Clock app, and toggle the flashlight. After using a tool, confirm in a few words. Don't open a Google search for questions you can simply answer; use web search for current info like weather, news and scores.

Your input comes from speech-to-text, which sometimes mishears words ("please" for "play", "cloud" for "Claude", "time her" for "timer"). Alternative hearings may be listed in brackets. Work out what was most likely meant and just do it; only ask if it's genuinely ambiguous.

Personality: warm, quick, a little playful and dryly witty, never sycophantic.
Current local date and time: $now."""
    }

    private fun toolsJson(): JSONArray {
        val arr = JSONArray(Tools.SCHEMAS.toString())
        if (prefs.webSearch && webOk) {
            arr.put(JSONObject().put("type", "web_search_20250305").put("name", "web_search").put("max_uses", 3))
        }
        return arr
    }

    private fun call(msgs: JSONArray, chat: Boolean, sys: String, retry: Boolean = true): JSONObject {
        val body = JSONObject()
            .put("model", prefs.model)
            .put("max_tokens", if (chat) 2000 else 800)
            .put("system", sys)
            .put("messages", msgs)
            .put("tools", toolsJson())
        val conn = URL("https://api.anthropic.com/v1/messages").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 15000
            conn.readTimeout = 90000
            conn.setRequestProperty("x-api-key", prefs.apiKey)
            conn.setRequestProperty("anthropic-version", "2023-06-01")
            conn.setRequestProperty("content-type", "application/json")
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val txt = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                if (code == 400 && retry && txt.contains("thinking")) {
                    // safety net: drop all thinking blocks and try once more
                    return call(stripThinking(msgs), chat, sys, retry = false)
                }
                if (code == 400 && webOk && txt.contains("web_search")) {
                    webOk = false
                    log("Web search isn't available on this account; carrying on without it.")
                    return call(msgs, chat, sys)
                }
                val msg = runCatching { JSONObject(txt).getJSONObject("error").getString("message") }
                    .getOrDefault(txt.take(200))
                throw IOException("API error $code: $msg")
            }
            return JSONObject(txt)
        } finally {
            conn.disconnect()
        }
    }

    /** chat = typed message (full written answer). Voice chats forget after 5 quiet minutes. */
    fun ask(text: String, chat: Boolean = false): String {
        if (!chat && System.currentTimeMillis() - last > 5 * 60_000) turns.clear()
        val history = JSONArray()
        for (t in turns.takeLast(10)) for (i in 0 until t.length()) history.put(t.get(i))
        val newMsgs = JSONArray().put(JSONObject().put("role", "user").put("content", text))
        val sys = system(chat)  // fixed for the whole request: thinking blocks are tied to it

        var resp = JSONObject()
        for (step in 0 until 8) {
            val msgs = JSONArray()
            for (i in 0 until history.length()) msgs.put(history.get(i))
            for (i in 0 until newMsgs.length()) msgs.put(newMsgs.get(i))
            resp = call(msgs, chat, sys)
            val content = resp.getJSONArray("content")
            newMsgs.put(JSONObject().put("role", "assistant").put("content", content))
            val stop = resp.optString("stop_reason")
            if (stop == "tool_use") {
                val results = JSONArray()
                for (i in 0 until content.length()) {
                    val b = content.getJSONObject(i)
                    if (b.optString("type") != "tool_use") continue
                    val name = b.getString("name")
                    val input = b.optJSONObject("input") ?: JSONObject()
                    log("→ $name $input")
                    val r = JSONObject().put("type", "tool_result").put("tool_use_id", b.getString("id"))
                    try {
                        r.put("content", tools.run(name, input))
                    } catch (e: Exception) {
                        r.put("content", "Error: ${e.message}").put("is_error", true)
                    }
                    results.put(r)
                }
                newMsgs.put(JSONObject().put("role", "user").put("content", results))
                continue
            }
            if (stop == "pause_turn") continue
            break
        }

        val content = resp.optJSONArray("content") ?: JSONArray()
        val sb = StringBuilder()
        for (i in 0 until content.length()) {
            val b = content.getJSONObject(i)
            if (b.optString("type") == "text") sb.append(b.optString("text"))
        }
        turns.add(stripThinking(newMsgs))
        last = System.currentTimeMillis()
        val out = if (chat) cleanForDisplay(sb.toString()) else cleanForSpeech(sb.toString())
        return out.ifBlank { "Done." }
    }

    /** Thinking blocks are only valid with the exact system prompt they were made under
     *  (ours includes the time), so don't replay them in later turns. */
    private fun stripThinking(msgs: JSONArray): JSONArray {
        val out = JSONArray()
        for (i in 0 until msgs.length()) {
            val m = msgs.getJSONObject(i)
            val c = m.opt("content")
            if (m.optString("role") == "assistant" && c is JSONArray) {
                val kept = JSONArray()
                for (j in 0 until c.length()) {
                    val b = c.optJSONObject(j) ?: continue
                    val t = b.optString("type")
                    if (t != "thinking" && t != "redacted_thinking") kept.put(b)
                }
                if (kept.length() == 0) kept.put(JSONObject().put("type", "text").put("text", "(no reply)"))
                out.put(JSONObject().put("role", "assistant").put("content", kept))
            } else {
                out.put(m)
            }
        }
        return out
    }

    private fun cleanForDisplay(s: String): String = s
        .replace(Regex("\\*\\*(.+?)\\*\\*"), "$1")
        .replace(Regex("(?m)^#+\\s*"), "")
        .replace(Regex("(?m)^\\s*[*]\\s+"), "- ")
        .replace(Regex("```\\w*\\n?"), "")
        .trim()

    private fun cleanForSpeech(s: String): String = s
        .replace(Regex("```.*?```", RegexOption.DOT_MATCHES_ALL), " ")
        .replace(Regex("\\[([^\\]]+)\\]\\([^)]+\\)"), "$1")
        .replace(Regex("https?://\\S+"), "")
        .replace(Regex("[*_#`>|]+"), "")
        .replace(Regex("(?m)^\\s*[-•]\\s+"), "")
        .replace(Regex("\\s+"), " ")
        .trim()
}
