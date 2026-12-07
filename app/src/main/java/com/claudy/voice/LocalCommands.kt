package com.claudy.voice

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Built-in commands that work without internet and don't use any API credit.
 * handle() returns a short reply if it understood the request, otherwise null
 * (then the request goes to Claude when online).
 */
object LocalCommands {

    const val OFFLINE_REPLY = "I'm offline right now, so I can only do simple things: timers, alarms and " +
        "reminders, music, volume, the flashlight, opening apps, and telling you the time."

    private val ONES = mapOf(
        "zero" to 0, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6,
        "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10, "eleven" to 11, "twelve" to 12,
        "thirteen" to 13, "fourteen" to 14, "fifteen" to 15, "sixteen" to 16, "seventeen" to 17,
        "eighteen" to 18, "nineteen" to 19
    )
    private val TENS = mapOf(
        "twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50,
        "sixty" to 60, "seventy" to 70, "eighty" to 80, "ninety" to 90
    )
    private val FILLER = Regex(
        "^(?:(?:hey|ok|okay|so|um|uh|claude|can you|could you|would you|will you|please|" +
            "i want you to|i'd like you to|go ahead and|just)[\\s,]+)+"
    )

    fun normalize(text: String): String {
        var t = text.lowercase(Locale.ROOT).trim()
        t = t.replace(Regex("\\ba\\.m\\.?"), "am").replace(Regex("\\bp\\.m\\.?"), "pm")
        t = t.replace(Regex("[!?,;\"]"), " ").replace("-", " ")
        t = t.replace(Regex("\\.(?=\\s|$)"), " ")
        t = t.replace(Regex("\\s+"), " ").trim()
        t = t.replace(FILLER, "")
        t = t.replace(Regex("\\s+please$"), "")
        return wordsToDigits(t)
    }

    private fun wordsToDigits(t: String): String {
        val toks = t.split(" ")
        val out = mutableListOf<String>()
        var i = 0
        while (i < toks.size) {
            val w = toks[i]
            val tens = TENS[w]
            val one = ONES[w]
            if (tens != null) {
                var n = tens
                val next = if (i + 1 < toks.size) ONES[toks[i + 1]] else null
                if (next != null && next in 1..9) {
                    n += next
                    i++
                }
                out.add(n.toString())
            } else if (one != null) {
                out.add(one.toString())
            } else {
                out.add(w)
            }
            i++
        }
        return out.joinToString(" ")
    }

    // ------------------------------------------------------------------ durations

    private val DUR = Regex("(\\d+(?:\\.\\d+)?)( and a half)? ?(hours?|hrs?|minutes?|mins?|seconds?|secs?)( and a half)?")
    private val HALF_HOUR = Regex("\\bhalf (an|a|1) hour\\b")
    private val QUARTER_HOUR = Regex("\\bquarter of (an|a|1) hour\\b")

    fun parseDuration(t0: String): Int? {
        var t = t0.replace(Regex("\\b(a|an)\\b(?= (hour|hr|minute|min|second|sec))"), "1")
        var total = 0.0
        var found = false
        if (HALF_HOUR.containsMatchIn(t)) { total += 1800; found = true; t = t.replace(HALF_HOUR, " ") }
        if (QUARTER_HOUR.containsMatchIn(t)) { total += 900; found = true; t = t.replace(QUARTER_HOUR, " ") }
        for (m in DUR.findAll(t)) {
            val unit = m.groupValues[3]
            val sec = if (unit.startsWith("h")) 3600 else if (unit.startsWith("m")) 60 else 1
            val half = m.groupValues[2].isNotEmpty() || m.groupValues[4].isNotEmpty()
            total += (m.groupValues[1].toDouble() + if (half) 0.5 else 0.0) * sec
            found = true
        }
        Regex("(hours?|hrs?) (?:and )?(\\d+)\\b(?! ?(?:minutes?|mins?|seconds?|secs?))").find(t)?.let {
            total += it.groupValues[2].toInt() * 60
        }
        return if (found && total > 0) total.toInt() else null
    }

    private fun stripDuration(t0: String): String {
        var t = t0.replace(Regex("\\b(half (an|a|1) hour|quarter of (an|a|1) hour)\\b"), " ")
        t = t.replace(Regex("\\b(an|a|\\d+(?:\\.\\d+)?)( and a half)? ?(hours?|hrs?|minutes?|mins?|seconds?|secs?)( and a half)?\\b"), " ")
        return t.replace(Regex("\\s+"), " ").trim()
    }

    // ------------------------------------------------------------------ clock times

    /** (hour 0-23, minute, am/pm was clear) */
    fun parseClock(t: String): Triple<Int, Int, Boolean>? {
        if (Regex("\\b(noon|midday)\\b").containsMatchIn(t)) return Triple(12, 0, true)
        if (Regex("\\bmidnight\\b").containsMatchIn(t)) return Triple(0, 0, true)
        val hp = Regex("\\b(half|quarter) (past|after|to) (\\d{1,2})\\b").find(t)
        if (hp != null) {
            var h = hp.groupValues[3].toInt()
            var mins = if (hp.groupValues[1] == "half") 30 else 15
            if (hp.groupValues[2] == "to") {
                h = (h + 23) % 24
                mins = 60 - mins
            }
            val clear = Regex("\\b(am|pm|morning|evening|tonight|afternoon)\\b").containsMatchIn(t) || h > 12
            return Triple(h, mins, clear)
        }
        val m = Regex("\\b(?:at|for|by|until|till) (\\d{1,2})(?:[:.](\\d{2})| (\\d{2})(?!\\d))?(?: ?o'?clock)?(?: ?(am|pm))?\\b").find(t)
            ?: Regex("\\b(\\d{1,2})[:.](\\d{2})(?: ?(am|pm))?\\b").find(t)
            ?: Regex("\\b(\\d{1,2}) ?(am|pm)\\b").find(t)
            ?: return null
        val g = m.groupValues.drop(1)
        var h = g[0].toInt()
        var mins = 0
        var ampm: String? = null
        for (x in g.drop(1)) {
            if (x.isEmpty()) continue
            if (x == "am" || x == "pm") ampm = x
            else if (x.all { it.isDigit() }) mins = x.toInt()
        }
        if (h > 23 || mins > 59) return null
        if (ampm == "pm" && h < 12) {
            h += 12
        } else if (ampm == "am" && h == 12) {
            h = 0
        }
        var clear = ampm != null || h > 12 || h == 0
        if (!clear) {
            if (Regex("\\b(evening|tonight|at night|afternoon)\\b").containsMatchIn(t) && h < 12) {
                h += 12
                clear = true
            } else if (Regex("\\bmorning\\b").containsMatchIn(t)) {
                clear = true
            }
        }
        return Triple(h, mins, clear)
    }

    private fun nextTime(h: Int, m: Int, clear: Boolean, preferMorning: Boolean): Calendar {
        val now = Calendar.getInstance()
        val opts = if (clear || h >= 12 || preferMorning) listOf(h) else listOf(h, h + 12)
        var best: Calendar? = null
        for (hh in opts) {
            val c = Calendar.getInstance()
            c.set(Calendar.HOUR_OF_DAY, hh % 24)
            c.set(Calendar.MINUTE, m)
            c.set(Calendar.SECOND, 0)
            c.set(Calendar.MILLISECOND, 0)
            if (!c.after(now)) c.add(Calendar.DAY_OF_YEAR, 1)
            val b = best
            if (b == null || c.before(b)) best = c
        }
        return best ?: now
    }

    private fun stripClock(t0: String): String {
        var t = t0.replace(Regex("\\b(at|for|by) (\\d{1,2})(?:[:.]\\d{2}| \\d{2}(?!\\d))?(?: ?o'?clock)?(?: ?(am|pm))?\\b"), " ")
        t = t.replace(Regex("\\b\\d{1,2}[:.]\\d{2}( ?(am|pm))?\\b|\\b\\d{1,2} ?(am|pm)\\b"), " ")
        t = t.replace(Regex("\\b(half|quarter) (past|after|to) \\d{1,2}\\b|\\bnoon\\b|\\bmidnight\\b"), " ")
        t = t.replace(Regex("\\b(tomorrow|today|tonight|in the morning|in the evening|at night|this (morning|evening|afternoon)|" +
            "every ?day|daily|every weekday|on weekdays|weekdays)\\b"), " ")
        return t.replace(Regex("\\s+"), " ").trim()
    }

    private fun sayTime(c: Calendar): String {
        val hh = c.get(Calendar.HOUR_OF_DAY)
        val mm = c.get(Calendar.MINUTE)
        val h12 = if (hh % 12 == 0) 12 else hh % 12
        val ap = if (hh < 12) "a.m." else "p.m."
        return if (mm > 0) String.format(Locale.US, "%d:%02d %s", h12, mm, ap) else "$h12 $ap"
    }

    private fun isTomorrow(c: Calendar) =
        c.get(Calendar.DAY_OF_YEAR) != Calendar.getInstance().get(Calendar.DAY_OF_YEAR)

    private fun sayDuration(sec: Int): String {
        val h = sec / 3600
        val m = (sec % 3600) / 60
        val s = sec % 60
        val parts = mutableListOf<String>()
        if (h > 0) parts.add("$h hour" + if (h != 1) "s" else "")
        if (m > 0) parts.add("$m minute" + if (m != 1) "s" else "")
        if (s > 0 && h == 0) parts.add("$s second" + if (s != 1) "s" else "")
        return if (parts.isEmpty()) "0 seconds" else parts.joinToString(" and ")
    }

    private fun end(s: String) = if (s.endsWith(".")) s else "$s."

    private fun cleanLabel(l0: String): String {
        var l = l0.trim().replace(Regex("^(for|called|named|labelled|labeled|to|about|that|the)\\b ?"), "")
        l = l.trim().replace(Regex("^(for|called|named|to|about|the)\\b ?"), "")
        l = l.replace(Regex("\\b(a |an )?(timer|alarm|reminder)\\b"), " ")
        l = l.trim().replace(Regex("\\b(set|start|me|up|in|on|for|at)$"), "")
        return l.replace(Regex("\\s+"), " ").trim(' ', '.')
    }

    // ------------------------------------------------------------------ main entry

    fun handle(text: String, tools: Tools, online: Boolean): String? {
        val t = normalize(text)
        if (t.isEmpty()) return null

        fun run(name: String, vararg p: Pair<String, Any>): String {
            val o = JSONObject()
            for ((k, v) in p) o.put(k, v)
            return tools.run(name, o)
        }
        /** Tools return an explanation for Claude when Android blocks them; turn it into something to say. */
        fun ok(res: String, reply: String): String = when {
            res.startsWith("Couldn't do that: Android blocks") ->
                "I need permission to open things in the background. Open the Claude app and tap Allow opening apps."
            res.startsWith("No app") || res.startsWith("Couldn't") -> res
            else -> reply
        }

        // "pause spotify", "skip on youtube" -> plain media commands
        var tm = t.replace(Regex("^(pause|stop|resume|unpause|skip|next|previous) (spotify|youtube music|youtube|the music app)$"), "$1")
        if (Regex("^(pause|stop|resume|unpause|skip|next|previous|go back|volume)").containsMatchIn(tm)) {
            tm = tm.replace(Regex(" (on|in) (spotify|youtube music|youtube)$"), "")
        }

        // ---- time / date
        if (Regex("(what time is it|what's the time|what is the time|tell me the time|time)( now| right now)?").matches(t)) {
            return end("It's " + sayTime(Calendar.getInstance()))
        }
        if (Regex("what's the date|what is the date|what's today's date|what day is it( today)?|what's the date today|what is today|what's today").matches(t)) {
            return "It's " + SimpleDateFormat("EEEE MMMM d", Locale.US).format(Date()) + "."
        }

        // ---- reminders
        Regex("^(remind me|set a reminder|make a reminder)\\b(.*)").find(t)?.let { m ->
            val rest = m.groupValues[2]
            val dur = parseDuration(rest)
            if (dur != null && Regex("\\bin\\b").containsMatchIn(rest)) {
                val label = cleanLabel(stripDuration(rest.replace(Regex("\\bin\\b"), " "))).ifEmpty { "reminder" }
                return ok(run("set_timer", "seconds" to dur, "label" to label),
                    "Okay, I'll remind you in ${sayDuration(dur)}.")
            }
            val ck = parseClock(rest) ?: return null
            val c = nextTime(ck.first, ck.second, ck.third, false)
            val label = cleanLabel(stripClock(rest)).ifEmpty { "reminder" }
            return ok(run("set_alarm", "hour" to c.get(Calendar.HOUR_OF_DAY), "minute" to ck.second, "label" to label),
                end("Okay, I'll remind you at ${sayTime(c)}" + if (isTomorrow(c)) " tomorrow" else ""))
        }

        // ---- alarms
        if (Regex("\\b(alarm|wake me( up)?)\\b").containsMatchIn(t) &&
            !Regex("\\b(cancel|delete|remove|stop|turn off|what|list|show)\\b").containsMatchIn(t)) {
            val ck = parseClock(t)
            if (ck != null) {
                val c = nextTime(ck.first, ck.second, ck.third, true)
                val weekdays = Regex("\\b(every weekday|on weekdays|weekdays)\\b").containsMatchIn(t)
                val daily = Regex("\\b(every ?day|daily|every morning)\\b").containsMatchIn(t)
                val label = cleanLabel(stripClock(t.replace(Regex("\\b(set|an|alarm|wake me( up)?)\\b"), " "))).ifEmpty { "Alarm" }
                val args = mutableListOf<Pair<String, Any>>(
                    "hour" to c.get(Calendar.HOUR_OF_DAY), "minute" to ck.second, "label" to label)
                if (weekdays) args.add("days" to JSONArray(listOf("mon", "tue", "wed", "thu", "fri")))
                else if (daily) args.add("days" to JSONArray(listOf("mon", "tue", "wed", "thu", "fri", "sat", "sun")))
                val res = run("set_alarm", *args.toTypedArray())
                val whenTxt = when {
                    weekdays -> " on weekdays"
                    daily -> " every day"
                    isTomorrow(c) -> " tomorrow"
                    else -> ""
                }
                return ok(res, end("Alarm set for ${sayTime(c)}$whenTxt"))
            }
        }

        // ---- timers
        if (Regex("\\btimer\\b").containsMatchIn(t) &&
            !Regex("\\b(cancel|delete|remove|stop|how|what|left|list)\\b").containsMatchIn(t)) {
            val dur = parseDuration(t)
            if (dur != null) {
                val label = cleanLabel(stripDuration(t).replace(Regex("\\b(set|start|make|put on|a|timer)\\b"), " ")).ifEmpty { "timer" }
                val res = run("set_timer", "seconds" to dur, "label" to label)
                return ok(res, if (label != "timer") "${label.replaceFirstChar { it.uppercase() }} timer set for ${sayDuration(dur)}."
                else "${sayDuration(dur).replaceFirstChar { it.uppercase() }}, starting now.")
            }
        }
        if (Regex("(cancel|delete|remove|stop|clear) (the |my |all |all my |all the )?(timers?|alarms?|reminders?)").matches(t) ||
            Regex("\\b(how (long|much time)|what's left|time left)\\b.*\\b(timer|left)\\b|\\b(what|list|show)( are)?( my| the)? (timers|alarms)\\b").containsMatchIn(t)) {
            return ok(run("show_alarms"), "Here are your alarms and timers in the Clock app.")
        }

        // ---- flashlight
        if (Regex("(turn |switch )?(on|off) (the )?(flash ?light|torch)|(turn |switch )?(the )?(flash ?light|torch)( on| off)?").matches(t)) {
            val on = !Regex("\\boff\\b").containsMatchIn(t)
            return run("flashlight", "on" to on)
        }

        // ---- media
        val media = listOf(
            Triple("(pause|pause (the )?(music|song|it|this|playback)|stop (the )?(music|song|playback))", "pause", "Paused."),
            Triple("(resume|unpause|continue|play|resume (the )?(music|song|playback)|play (the )?music( again)?|keep playing)", "play", "Playing."),
            Triple("(next|skip|next (song|track|one)|skip (this|this song|the song|track|this track|it)|skip song)", "next", "Skipping."),
            Triple("(previous|go back|back|previous (song|track)|last (song|track)|play the (last|previous) (song|track))", "previous", "Going back."),
            Triple("(volume up|turn (it|the volume|the music) up|louder|turn up (the )?(volume|music)|increase (the )?volume)", "volume_up", "Louder."),
            Triple("(volume down|turn (it|the volume|the music) down|quieter|lower (the )?volume|turn down (the )?(volume|music)|decrease (the )?volume)", "volume_down", "Quieter.")
        )
        for ((pat, action, reply) in media) {
            if (Regex(pat).matches(tm)) {
                run("media_control", "action" to action)
                return reply
            }
        }
        Regex("(?:set |turn |change )?(?:the )?volume (?:to |at )?(\\d{1,3})(?: ?%| percent)?|(?:turn|set) (?:it|the volume) (?:to )?(\\d{1,3})(?: ?%| percent)?")
            .matchEntire(t)?.let { m ->
                val p = (m.groupValues[1].ifEmpty { m.groupValues[2] }).toInt()
                if (p <= 100) {
                    run("set_volume", "percent" to p)
                    return "Volume $p percent."
                }
            }

        // ---- play something by name (works offline too: it just asks the music app)
        Regex("(?:play|put on|start playing)(?: me)? (?:some |the song |the album |the playlist |songs by |music by )?(.+?)(?: on (spotify|youtube music))?")
            .matchEntire(t)?.let { m ->
                if (!Regex("\\b(game|games|with me|pretend|role ?play|trivia|quiz|questions|along)\\b").containsMatchIn(t)) {
                    val app = when (m.groupValues[2]) { "spotify" -> "spotify"; "youtube music" -> "youtube_music"; else -> "default" }
                    val q = m.groupValues[1]
                    return ok(run("play_music", "query" to q, "app" to app), "Playing $q.")
                }
            }

        // ---- open apps / websites / searches
        Regex("(?:open|launch|start|run)(?: up)?(?: the)? (.+?)(?: app| application)?").matchEntire(t)?.let { m ->
            if (!Regex("\\b(timer|alarm|music)\\b").containsMatchIn(t)) {
                val name = m.groupValues[1]
                if (name.startsWith("http") || name.startsWith("www") || Regex("\\.(com|org|net|io|co)\\b").containsMatchIn(name)) {
                    return ok(run("open_website", "url" to name.replace(" ", "")), "Opening $name.")
                }
                val res = run("open_app", "name" to name)
                if (res.startsWith("Couldn't find") && online) return null
                return ok(res, res)
            }
        }
        Regex("(?:google|search (?:google )?for|search|look up)( on youtube| youtube for)? (.+?)( on youtube)?").matchEntire(t)?.let { m ->
            val yt = m.groupValues[1].isNotEmpty() || m.groupValues[3].isNotEmpty()
            val res = run("google", "query" to m.groupValues[2], "where" to if (yt) "youtube" else "web")
            return ok(res, if (online) "Here you go." else "Opened the search, but you're offline so it may not load.")
        }
        return null
    }
}
