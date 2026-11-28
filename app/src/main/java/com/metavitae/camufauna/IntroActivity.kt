package com.metavitae.camufauna

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.os.Bundle
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.WebView
import java.util.Locale

/**
 * "Kithe presents Camufauna" (storyboard v3, founder's go Nov 27 2026; 3D like the other Kithe openings, founder: "Yes 3D").
 * About 14 s of three.js in assets/intro/intro.html, built the Marblation way. Plays at every start of the app; one tap
 * skips it (0.3 s fade of picture and sound). Its music is an original Afrocumbia-style groove on real recorded
 * instruments (CC0, list in assets/intro/LICENSES-sounds.md), played here through SoundPool. Phone on silent or vibrate =
 * no music; Android "Remove animations" = the logo for a moment. The diary gets the frame count.
 */
class IntroActivity : Activity() {
    private var web: WebView? = null
    private lateinit var pool: SoundPool
    private val streams = ArrayList<Int>()
    /** each instrument: its recordings with their MIDI pitch (the nearest one is pitched to the note) */
    private val inst = HashMap<String, List<Pair<Int, Float>>>()
    private val hits = HashMap<String, Int>()
    private fun raw(n: String) = pool.load(this, resources.getIdentifier(n, "raw", packageName), 1)
    @Volatile private var finished = false
    /** the opening's music: a real cumbia band, Saravena, Colombia (Freesound 405031 by kyles, CC0), 14.8 s cut */
    private var band: android.media.MediaPlayer? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Diary.init(this)
        pool = SoundPool.Builder().setMaxStreams(16).setAudioAttributes(AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()).build()
        val mute = getSystemService(AudioManager::class.java).ringerMode != AudioManager.RINGER_MODE_NORMAL
        if (!mute) {
            // gaita = flute; tambora = soft bass drum; llamador = muted conga; alegre = open conga; guacharaca = maracas
            inst["flute"] = listOf("cm_flute_l_c4" to 60f, "cm_flute_l_e4" to 64f, "cm_flute_l_a4" to 69f, "cm_flute_l_e5" to 76f,
                "cm_flute_l_a5" to 81f, "cm_flute_l_c6" to 84f, "cm_flute_l_e6" to 88f).map { raw(it.first) to it.second }
            inst["bass"] = listOf("cm_ebass_e1" to 28f, "cm_ebass_b1" to 35f, "cm_ebass_d2" to 38f, "cm_ebass_ds2" to 39f).map { raw(it.first) to it.second }
            for ((k, n) in listOf("maracas" to "cm_maracas_1", "maracas2" to "cm_maracas_2", "llamador" to "cm_congamute_1", "alegre" to "cm_conga_1", "bongo" to "cm_bongo_1",
                    "tambora" to "cm_kick_2", "cajon" to "cm_cajon_1", "low" to "cm_congalow_1")) hits[k] = raw(n)
        }
        val calm = Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        val es = Locale.getDefault().language == "es"
        val w = WebView(this)
        w.setBackgroundColor(Color.parseColor("#e6e9e6"))
        w.settings.javaScriptEnabled = true
        w.settings.allowFileAccess = true
        @Suppress("DEPRECATION") w.settings.allowFileAccessFromFileURLs = true   // the page loads the animals' 3D bodies from the app
        w.settings.mediaPlaybackRequiresUserGesture = false
        w.addJavascriptInterface(object {
            /** one note of the groove: an instrument at a MIDI pitch, or a drum (midi ignored) */
            @JavascriptInterface fun note(name: String, midi: Int, vol: Float) {
                if (finished || mute) return
                if (name == "band") { runOnUiThread { band = android.media.MediaPlayer.create(this@IntroActivity, R.raw.cm_band_saravena)?.apply { start() } }; return }
                val hit = hits[name]
                val s = if (hit != null) pool.play(hit, vol, vol, 1, 0, 1f) else {
                    val set = inst[name] ?: return
                    val (id, base) = set.minByOrNull { kotlin.math.abs(it.second - midi) } ?: return
                    pool.play(id, vol, vol, 1, 0, Math.pow(2.0, (midi - base) / 12.0).toFloat().coerceIn(0.5f, 2f))
                }
                if (s != 0) synchronized(streams) { streams += s }
            }
            /** tap to skip: the sound fades with the picture (0.3 s) */
            @JavascriptInterface fun skip() {
                Thread { for (k in 5 downTo 0) { val v = k / 5f; synchronized(streams) { for (s in streams) pool.setVolume(s, v, v) }; runCatching { band?.setVolume(v, v) }; try { Thread.sleep(60) } catch (_: Exception) {} } }.start()
            }
            @JavascriptInterface fun stats(json: String) { Diary.note("OPENING $json") }
            @JavascriptInterface fun done() { runOnUiThread { close() } }
        }, "Kithe")
        web = w
        setContentView(w)
        Diary.note("opening started · music ${if (mute) "off (silent/vibrate)" else "on"}${if (calm) " · animations off" else ""}")
        w.loadUrl("file:///android_asset/intro/intro.html?es=${if (es) 1 else 0}&mute=${if (mute) 1 else 0}&calm=${if (calm) 1 else 0}")
    }

    private fun close() {
        if (finished) return
        finished = true
        setResult(RESULT_OK); finish(); overridePendingTransition(0, android.R.anim.fade_out)
    }
    override fun onPause() { super.onPause(); if (isFinishing) web?.loadUrl("about:blank") }
    // the last notes ring out for a moment after the picture fades (a skip has already faded the sound)
    override fun onDestroy() { band?.let { b -> android.os.Handler(mainLooper).postDelayed({ runCatching { b.release() } }, 1500) }; band = null; web?.destroy(); web = null; val p = pool; android.os.Handler(mainLooper).postDelayed({ p.release() }, 1500); super.onDestroy() }
    @Deprecated("Deprecated in Java") override fun onBackPressed() { close() }
}
