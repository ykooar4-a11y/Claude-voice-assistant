package com.claudy.voice

import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import android.view.KeyEvent
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Calendar
import kotlin.math.roundToInt

/** Things Claude can do on the phone. */
class Tools(private val ctx: Context, private val prefs: Prefs) {

    companion object {
        val SCHEMAS: JSONArray = JSONArray(
            """
[
 {"name":"media_control","description":"Control whatever music or video is playing on the phone (Spotify, YouTube, podcasts...), or nudge the media volume.",
  "input_schema":{"type":"object","properties":{"action":{"type":"string","enum":["play","pause","play_pause","next","previous","stop","volume_up","volume_down"]}},"required":["action"]}},
 {"name":"set_volume","description":"Set the phone's media volume to a percentage.",
  "input_schema":{"type":"object","properties":{"percent":{"type":"integer","minimum":0,"maximum":100}},"required":["percent"]}},
 {"name":"play_music","description":"Play a song, artist, album, playlist or genre by name in a music app (default: the user's preferred app, usually Spotify).",
  "input_schema":{"type":"object","properties":{"query":{"type":"string","description":"e.g. 'Bohemian Rhapsody by Queen' or 'lofi beats'"},"app":{"type":"string","enum":["default","spotify","youtube_music","any"]}},"required":["query"]}},
 {"name":"open_app","description":"Open an installed app by name (e.g. WhatsApp, Spotify, Camera, Clock, Maps, Instagram, Settings).",
  "input_schema":{"type":"object","properties":{"name":{"type":"string"}},"required":["name"]}},
 {"name":"google","description":"Open a Google, YouTube, Google Maps, Images or News search on screen. Only for when the user wants to see results, not for questions you can just answer.",
  "input_schema":{"type":"object","properties":{"query":{"type":"string"},"where":{"type":"string","enum":["web","youtube","maps","images","news"]}},"required":["query"]}},
 {"name":"open_website","description":"Open a website URL.",
  "input_schema":{"type":"object","properties":{"url":{"type":"string"}},"required":["url"]}},
 {"name":"set_timer","description":"Start a countdown timer in the phone's Clock app.",
  "input_schema":{"type":"object","properties":{"seconds":{"type":"integer","minimum":1},"label":{"type":"string"}},"required":["seconds"]}},
 {"name":"set_alarm","description":"Set an alarm or reminder in the phone's Clock app (local time, 24-hour). For repeating alarms give days.",
  "input_schema":{"type":"object","properties":{"hour":{"type":"integer","minimum":0,"maximum":23},"minute":{"type":"integer","minimum":0,"maximum":59},"label":{"type":"string"},"days":{"type":"array","items":{"type":"string","enum":["mon","tue","wed","thu","fri","sat","sun"]}}},"required":["hour","minute"]}},
 {"name":"show_alarms","description":"Open the Clock app's alarm list (to review or cancel alarms).",
  "input_schema":{"type":"object","properties":{}}},
 {"name":"flashlight","description":"Turn the phone's flashlight on or off.",
  "input_schema":{"type":"object","properties":{"on":{"type":"boolean"}},"required":["on"]}}
]
"""
        )
    }

    private val am = ctx.getSystemService(AudioManager::class.java)

    fun run(name: String, a: JSONObject): String = when (name) {
        "media_control" -> media(a.getString("action"))
        "set_volume" -> setVolume(a.getInt("percent"))
        "play_music" -> playMusic(a.getString("query"), a.optString("app", "default"))
        "open_app" -> openApp(a.getString("name"))
        "google" -> google(a.getString("query"), a.optString("where", "web"))
        "open_website" -> {
            var url = a.getString("url")
            if (!url.startsWith("http")) url = "https://$url"
            launch(Intent(Intent.ACTION_VIEW, Uri.parse(url)), "Opened $url.")
        }
        "set_timer" -> {
            val i = Intent(AlarmClock.ACTION_SET_TIMER)
                .putExtra(AlarmClock.EXTRA_LENGTH, a.getInt("seconds"))
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            if (a.has("label")) i.putExtra(AlarmClock.EXTRA_MESSAGE, a.getString("label"))
            launch(i, "Timer started in the Clock app.")
        }
        "set_alarm" -> setAlarm(a)
        "show_alarms" -> launch(Intent(AlarmClock.ACTION_SHOW_ALARMS), "Opened the alarm list.")
        "flashlight" -> flashlight(a.getBoolean("on"))
        else -> "Unknown tool $name"
    }

    // ------------------------------------------------------------ helpers

    private fun canLaunchFromBackground() = MainActivity.visible || Settings.canDrawOverlays(ctx)

    private fun launch(i: Intent, ok: String): String {
        if (!canLaunchFromBackground()) {
            return "Couldn't do that: Android blocks Claude from opening things while it's in the background. " +
                "Tell the user to open the Claude app and tap 'Allow opening apps' once."
        }
        return try {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(i)
            ok
        } catch (e: ActivityNotFoundException) {
            "No app on this phone can handle that."
        }
    }

    private fun key(code: Int) {
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    private fun media(action: String): String {
        when (action) {
            "play" -> key(KeyEvent.KEYCODE_MEDIA_PLAY)
            "pause" -> key(KeyEvent.KEYCODE_MEDIA_PAUSE)
            "play_pause" -> key(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            "next" -> key(KeyEvent.KEYCODE_MEDIA_NEXT)
            "previous" -> key(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            "stop" -> key(KeyEvent.KEYCODE_MEDIA_STOP)
            "volume_up" -> repeat(2) { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI) }
            "volume_down" -> repeat(2) { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI) }
            else -> return "Unknown action"
        }
        return "Done: $action"
    }

    private fun setVolume(percent: Int): String {
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val v = (max * percent.coerceIn(0, 100) / 100f).roundToInt()
        am.setStreamVolume(AudioManager.STREAM_MUSIC, v, AudioManager.FLAG_SHOW_UI)
        return "Media volume set to $percent%."
    }

    private fun playMusic(query: String, appArg: String): String {
        val app = if (appArg == "default" || appArg.isBlank()) prefs.musicApp else appArg
        val pkg = when (app) {
            "spotify" -> "com.spotify.music"
            "youtube_music" -> "com.google.android.apps.youtube.music"
            else -> null
        }
        val i = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
            .putExtra(SearchManager.QUERY, query)
            .putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
        if (pkg != null) i.setPackage(pkg)
        val res = launch(i, "Asked ${pkg ?: "the music app"} to play '$query'.")
        if (res.startsWith("No app") && app == "spotify") {
            return launch(Intent(Intent.ACTION_VIEW, Uri.parse("spotify:search:" + Uri.encode(query))),
                "Opened a Spotify search for '$query'; the user may need to tap play.")
        }
        return res
    }

    private fun openApp(name: String): String {
        val pm = ctx.packageManager
        val apps = pm.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0
        ).map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
        val q = name.lowercase().trim()
        val pick = apps.firstOrNull { it.first.lowercase() == q }
            ?: apps.filter { it.first.lowercase().contains(q) }.minByOrNull { it.first.length }
            ?: apps.minByOrNull { distance(it.first.lowercase(), q) }
                ?.takeIf { distance(it.first.lowercase(), q) <= maxOf(2, q.length / 3) }
            ?: return "Couldn't find an app called '$name'."
        val i = pm.getLaunchIntentForPackage(pick.second) ?: return "Couldn't open ${pick.first}."
        return launch(i, "Opened ${pick.first}.")
    }

    private fun google(query: String, where: String): String {
        val q = URLEncoder.encode(query, "UTF-8")
        val url = when (where) {
            "youtube" -> "https://www.youtube.com/results?search_query=$q"
            "maps" -> "https://www.google.com/maps/search/$q"
            "images" -> "https://www.google.com/search?tbm=isch&q=$q"
            "news" -> "https://news.google.com/search?q=$q"
            else -> "https://www.google.com/search?q=$q"
        }
        return launch(Intent(Intent.ACTION_VIEW, Uri.parse(url)), "Opened $where search for '$query'.")
    }

    private fun setAlarm(a: JSONObject): String {
        val i = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, a.getInt("hour"))
            .putExtra(AlarmClock.EXTRA_MINUTES, a.getInt("minute"))
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        if (a.has("label")) i.putExtra(AlarmClock.EXTRA_MESSAGE, a.getString("label"))
        val days = a.optJSONArray("days")
        if (days != null && days.length() > 0) {
            val map = mapOf(
                "sun" to Calendar.SUNDAY, "mon" to Calendar.MONDAY, "tue" to Calendar.TUESDAY,
                "wed" to Calendar.WEDNESDAY, "thu" to Calendar.THURSDAY, "fri" to Calendar.FRIDAY,
                "sat" to Calendar.SATURDAY
            )
            val list = ArrayList<Int>()
            for (k in 0 until days.length()) map[days.getString(k)]?.let { list.add(it) }
            i.putIntegerArrayListExtra(AlarmClock.EXTRA_DAYS, list)
        }
        return launch(i, "Alarm set in the Clock app.")
    }

    private fun flashlight(on: Boolean): String {
        val cm = ctx.getSystemService(CameraManager::class.java)
        val id = cm.cameraIdList.firstOrNull {
            cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return "This phone has no flashlight."
        cm.setTorchMode(id, on)
        return if (on) "Flashlight on." else "Flashlight off."
    }

    private fun distance(a: String, b: String): Int {
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..b.length) {
                val tmp = dp[j]
                dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = tmp
            }
        }
        return dp[b.length]
    }
}
