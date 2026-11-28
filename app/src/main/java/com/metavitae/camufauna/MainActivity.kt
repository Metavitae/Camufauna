package com.metavitae.camufauna

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.google.ar.core.ArCoreApk
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

/**
 * Camufauna Lab 0.1: the first AR test, versus on one phone (pass-and-play).
 * Hide -> pass the phone (cover) -> hunt against the clock -> result.
 */
class MainActivity : ComponentActivity(), HuntGL.Ui {
    private val ui = Handler(Looper.getMainLooper())
    private val es = Locale.getDefault().language == "es"
    private fun say(en: String, sp: String) = if (es) sp else en

    private lateinit var root: FrameLayout
    private var gl: HuntGL? = null
    private lateinit var top: TextView
    private lateinit var sub: TextView
    private lateinit var bar: LinearLayout
    private lateinit var hint: View
    private lateinit var cover: LinearLayout
    private lateinit var big: TextView
    private val prefs by lazy { getSharedPreferences("lab", MODE_PRIVATE) }
    private val tone by lazy { runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 70) }.getOrNull() }

    /** sizes are a share of each animal's real size (HuntGL.KINDS: Sombra sitting 0.8 m, Tapón 2 m); 1 = real */
    private val REAL = 1f
    private var huntMinutes = 3
    private var huntEndsAt = 0L
    private var blendLevel = 0   // 0 easy, 1 medium, 2 hard, 3 lines only
    private val blendValues = floatArrayOf(0f, 0.5f, 0.82f, 1f)
    /** solo = the app hides them (founder Nov 27: "when the app hides them itself, my hunt = any person's test") */
    private var solo = true
    private var soloCount = 5
    private var lastScanShown = 0L

    /** the Kithe opening plays at every start; Google AR and the camera question come after it */
    private val intro = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { decide(0) }
    private val askCam = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) startAr() else noCamera() }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Diary.init(this)
        Diary.note("--- Camufauna Lab ${packageManager.getPackageInfo(packageName, 0).versionName} opened")
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        build()
        if (!prefs.getBoolean("howtoSeen", false)) showHowTo()
        if (b == null) intro.launch(Intent(this, IntroActivity::class.java)) else decide(0)
    }

    // ------------------------------------------------------------------ Google AR or not
    private fun decide(tries: Int) {
        val st = runCatching { ArCoreApk.getInstance().checkAvailability(this) }.getOrDefault(ArCoreApk.Availability.UNSUPPORTED_DEVICE_NOT_CAPABLE)
        if (st.isTransient && tries < 15) { ui.postDelayed({ decide(tries + 1) }, 200); return }
        Diary.note("Google AR: $st")
        when (st) {
            ArCoreApk.Availability.SUPPORTED_INSTALLED -> if (hasCam()) startAr() else askCam.launch(Manifest.permission.CAMERA)
            ArCoreApk.Availability.SUPPORTED_APK_TOO_OLD, ArCoreApk.Availability.SUPPORTED_NOT_INSTALLED -> {
                runCatching { ArCoreApk.getInstance().requestInstall(this, true) }
                message(say("Google AR needs an update", "Google AR necesita actualizarse"), say("Update it, then open the Lab again", "Actualízalo y vuelve a abrir el Lab"))
            }
            else -> message(say("This phone has no Google AR", "Este teléfono no tiene Google AR"),
                say("Screen mode for this phone comes in the next build", "El modo pantalla para este teléfono llega en la próxima versión"))
        }
    }
    private fun hasCam() = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    private fun noCamera() = message(say("The Lab needs the camera", "El Lab necesita la cámara"), say("Allow it in Settings, then open the Lab again", "Permítela en Ajustes y vuelve a abrir el Lab"))

    private fun startAr() {
        if (gl != null) return
        val g = HuntGL(this, this); gl = g
        g.sizeScale = prefs.getFloat("sizeScale", REAL); g.hideKind = prefs.getInt("hideKind", 0)
        g.blend = blendValues[blendLevel]
        solo = prefs.getBoolean("solo", true); soloCount = prefs.getInt("soloCount", 5); huntMinutes = prefs.getInt("huntMinutes", 3)
        root.addView(g.view, 0, FrameLayout.LayoutParams(-1, -1))
        g.view.setOnTouchListener { _, e -> if (e.action == MotionEvent.ACTION_UP) g.tapAt(e.x, e.y); true }
        if (!g.resume()) { message(say("Google AR could not start", "Google AR no pudo iniciar"), g.failed ?: ""); return }
        hidePhase()
        // never again a silent blank: if the animal's drawing code would not build, say so on screen
        ui.postDelayed({ g.shaderError?.let { message(say("Drawing error: tell CC", "Error de dibujo: avisa a CC"), it.take(120)) } }, 2500)
    }

    override fun onResume() { super.onResume(); gl?.let { if (hasCam() && !it.resume()) message(say("Google AR could not start", "Google AR no pudo iniciar"), it.failed ?: "") } }
    override fun onPause() { super.onPause(); gl?.pause() }
    override fun onDestroy() { super.onDestroy(); gl?.close(); tone?.release() }

    // ------------------------------------------------------------------ phases
    /** Solo (the app hides) or Versus (a person hides), remembered */
    private fun modeRow() = row(
        chip(say("Solo · app hides", "Solo · la app esconde"), solo) { solo = true; prefs.edit().putBoolean("solo", true).apply(); Diary.note("mode: solo"); hidePhase() },
        chip(say("Versus · you hide", "Versus · tú escondes"), !solo) { solo = false; prefs.edit().putBoolean("solo", false).apply(); Diary.note("mode: versus"); hidePhase() })

    private fun sizeAndBlendRows(again: () -> Unit) {
        val g = gl ?: return
        bar.addView(row(
            btn("−") { setSize(g.sizeScale / 1.25f) },
            label(sizeText(g.sizeScale), "size"),
            btn("+") { setSize(g.sizeScale * 1.25f) },
            btn(say("Real size", "Tamaño real")) { setSize(REAL) }))
        val names = listOf(say("Easy", "Fácil"), say("Medium", "Medio"), say("Hard", "Difícil"), say("Lines", "Líneas"))
        bar.addView(row(*names.mapIndexed { i, n -> chip(n, i == blendLevel) { blendLevel = i; g.blend = blendValues[i]; again() } }.toTypedArray()))
    }

    private fun hidePhase() {
        val g = gl ?: return
        cover.visibility = View.GONE
        if (solo) { scanPhase(); return }
        g.mode = HuntGL.Mode.HIDE
        val k = HuntGL.KINDS[g.hideKind]
        message(say("Hider: tap where ${k.label} hides", "Escondedor: toca donde se esconde ${k.label}"),
            say("Move the phone slowly first so it sees the room · up to 5", "Mueve el teléfono despacio para que vea el cuarto · hasta 5"))
        bar.removeAllViews()
        bar.addView(modeRow())
        // which animal the next tap hides
        bar.addView(row(*HuntGL.KINDS.mapIndexed { i, kk -> chip(kk.label, i == g.hideKind) { g.hideKind = i; prefs.edit().putInt("hideKind", i).apply(); hidePhase() } }.toTypedArray()))
        sizeAndBlendRows { hidePhase() }
        bar.addView(row(
            btn(say("Start over", "Empezar de nuevo")) { g.clearAll(); Diary.note("hider cleared all"); hidePhase() },
            btn(say("Done hiding", "Listo"), primary = true) {
                if (g.animals.isEmpty()) { sub.text = say("Hide at least one first", "Esconde al menos uno primero"); return@btn }
                coverPhase()
            }))
    }

    // ------------------------------------------------------------------ solo: look around, the app hides them
    private fun scanText(n: Int) = say("Places seen: $n · keep looking low and high", "Lugares vistos: $n · sigue mirando abajo y arriba")

    private fun scanPhase() {
        val g = gl ?: return
        if (g.mode != HuntGL.Mode.SCAN) { g.clearAll(); Diary.note("scan started · ${g.spotCount} places kept from before") }
        g.mode = HuntGL.Mode.SCAN; lastScanShown = 0L
        message(say("Walk slowly and look all around the room", "Camina despacio y mira todo el cuarto"), scanText(g.spotCount))
        bar.removeAllViews()
        bar.addView(modeRow())
        sizeAndBlendRows { scanPhase() }
        bar.addView(row(
            chip("3", soloCount == 3) { soloCount = 3; prefs.edit().putInt("soloCount", 3).apply(); scanPhase() },
            chip("5", soloCount == 5) { soloCount = 5; prefs.edit().putInt("soloCount", 5).apply(); scanPhase() },
            chip("3 min", huntMinutes == 3) { huntMinutes = 3; prefs.edit().putInt("huntMinutes", 3).apply(); scanPhase() },
            chip("5 min", huntMinutes == 5) { huntMinutes = 5; prefs.edit().putInt("huntMinutes", 5).apply(); scanPhase() }))
        bar.addView(row(
            btn(say("New room", "Cuarto nuevo")) { g.forgetRoom(); sub.text = scanText(0); Diary.note("new room asked") },
            btn(say("Hide them · start", "Escóndelos · empezar"), primary = true) {
                if (g.spotCount < soloCount * 3) { sub.text = say("Look around a bit more first", "Mira un poco más alrededor primero"); return@btn }
                sub.text = say("Hiding…", "Escondiendo…")
                g.autoHide(soloCount)
            }))
    }

    private fun setSize(m: Float) {
        val g = gl ?: return
        g.sizeScale = m.coerceIn(0.1f, 3f); prefs.edit().putFloat("sizeScale", g.sizeScale).apply()
        bar.findViewWithTag<TextView>("size")?.text = sizeText(g.sizeScale)
        if (g.animals.isNotEmpty()) Diary.note("size changed to %.0f%% of real for all %d hidden".format(g.sizeScale * 100, g.animals.size))
    }
    /** e.g. "real size" or "80% · Sombra 64 cm" (the hider's chosen animal, or the first one) */
    private fun sizeText(r: Float): String {
        val k = HuntGL.KINDS[gl?.hideKind ?: 0]; val m = k.realM * r
        val len = if (m < 1f) "${(m * 100).toInt()} cm" else String.format(Locale.US, "%.1f m", m)
        return if (kotlin.math.abs(r - 1f) < 0.02f) say("real size", "tamaño real") else "${(r * 100).toInt()}% · ${k.label} $len"
    }

    private fun coverPhase() {
        val g = gl ?: return
        g.mode = HuntGL.Mode.COVER
        Diary.note("hiding done: ${g.animals.size} hidden · blend level $blendLevel · cover shown")
        bar.removeAllViews()
        cover.removeAllViews(); cover.visibility = View.VISIBLE
        cover.addView(text(say("Pass the phone to the hunter", "Pasa el teléfono al cazador"), 30f, true))
        cover.addView(text(say("${g.animals.size} hidden. Hunter, choose your time:", "${g.animals.size} escondidos. Cazador, elige tu tiempo:"), 17f, false))
        cover.addView(row(
            chip("3 min", huntMinutes == 3) { huntMinutes = 3; coverPhase() },
            chip("5 min", huntMinutes == 5) { huntMinutes = 5; coverPhase() }))
        cover.addView(btn(say("I'm the hunter · start", "Soy el cazador · empezar"), primary = true) { countdown() })
    }

    private fun countdown() {
        cover.removeAllViews()
        big.visibility = View.VISIBLE
        var n = 3
        fun tick() {
            if (n == 0) { big.visibility = View.GONE; huntPhase(); return }
            big.text = "$n"; beep(ToneGenerator.TONE_PROP_BEEP); n--; ui.postDelayed({ tick() }, 1000)
        }
        tick()
    }

    private fun huntPhase() {
        val g = gl ?: return
        cover.visibility = View.GONE
        g.huntStartedAt = SystemClock.uptimeMillis()
        g.mode = HuntGL.Mode.HUNT
        huntEndsAt = g.huntStartedAt + huntMinutes * 60_000L
        beep(ToneGenerator.TONE_PROP_ACK)
        Diary.note("hunt started · $huntMinutes min · ${g.animals.size} hidden")
        bar.removeAllViews()
        bar.addView(row(btn(say("Give up", "Rendirse")) { endHunt(say("Given up", "Se rindió")) }))
        clock()
    }

    private fun clock() {
        val g = gl ?: return
        if (g.mode != HuntGL.Mode.HUNT) return
        val left = ((huntEndsAt - SystemClock.uptimeMillis()) / 1000).coerceAtLeast(0)
        val n = g.animals.count { it.found }
        message(say("Found $n of ${g.animals.size}", "Encontrados $n de ${g.animals.size}"), String.format(Locale.US, "%d:%02d", left / 60, left % 60))
        if (left <= 0) { endHunt(say("Time's up", "Se acabó el tiempo")); return }
        ui.postDelayed({ clock() }, 250)
    }

    private fun endHunt(why: String) {
        val g = gl ?: return
        if (g.mode != HuntGL.Mode.HUNT) return
        g.mode = HuntGL.Mode.DONE
        hint(null)
        val secs = (SystemClock.uptimeMillis() - g.huntStartedAt) / 1000
        val n = g.animals.count { it.found }
        Diary.note("hunt ended: $why · found $n of ${g.animals.size} in $secs s")
        beep(ToneGenerator.TONE_PROP_PROMPT)
        // show everyone where they were: all animals in full colour
        g.animals.forEach { it.found = true }
        message("$why · " + say("found $n of ${g.animals.size}", "encontró $n de ${g.animals.size}"),
            say("All animals now show where they were", "Ahora se ven todos donde estaban"))
        bar.removeAllViews()
        bar.addView(row(btn(say("Play again", "Jugar otra vez"), primary = true) { g.clearAll(); Diary.note("play again"); hidePhase() }))
    }

    // ------------------------------------------------------------------ HuntGL callbacks (GL thread)
    override fun placed(count: Int, ok: Boolean, why: String) = ui.post {
        if (ok) { beep(ToneGenerator.TONE_PROP_BEEP2); sub.text = say("Hidden: $count of 5 · on $why", "Escondidos: $count de 5 · en $why") }
        else sub.text = when (why) {
            "full" -> say("That's all 5", "Ya son 5")
            "tracking" -> say("Move the phone slowly so it sees the room", "Mueve el teléfono despacio para que vea el cuarto")
            else -> say("No surface there yet: move slowly, then tap again", "Aún no hay superficie ahí: muévete despacio y toca otra vez")
        }
    }.let { }
    override fun found(id: Int, foundCount: Int) = ui.post {
        beep(ToneGenerator.TONE_PROP_ACK)
        val g = gl ?: return@post
        if (foundCount >= g.animals.size) endHunt(say("All found", "Todos encontrados"))
    }.let { }
    override fun missed() = ui.post { beep(ToneGenerator.TONE_PROP_NACK) }.let { }
    override fun tracking(ok: Boolean, why: String) = ui.post {
        if (!ok && gl?.mode == HuntGL.Mode.HIDE) sub.text = say("Move the phone slowly so it sees the room", "Mueve el teléfono despacio para que vea el cuarto")
    }.let { }
    override fun scanned(spots: Int) = ui.post {
        val now = SystemClock.uptimeMillis()
        if (gl?.mode == HuntGL.Mode.SCAN && now - lastScanShown > 700) { lastScanShown = now; sub.text = scanText(spots) }
    }.let { }
    override fun autoHidden(count: Int, why: String) = ui.post {
        if (count == 0) { sub.text = say("No good places yet: look around more", "Aún no hay buenos lugares: mira más alrededor"); return@post }
        lastScanShown = SystemClock.uptimeMillis() + 60_000   // keep the scan count off the screen during the countdown
        Diary.note("solo: ${count} hidden by the app${if (why.isNotEmpty()) " ($why)" else ""} · blend level $blendLevel · $huntMinutes min")
        bar.removeAllViews()
        countdown()
    }.let { }
    override fun hint(angle: Float?) = ui.post {
        if (angle == null) { hint.visibility = View.GONE; return@post }
        // a glowing dot at the screen edge, in the animal's direction (view y is up, screen y is down)
        val rw = root.width.toFloat(); val rh = root.height.toFloat()
        val dx = cos(angle); val dy = -sin(angle)
        val k = minOf((rw / 2 - 40) / kotlin.math.abs(dx).coerceAtLeast(1e-3f), (rh / 2 - 40) / kotlin.math.abs(dy).coerceAtLeast(1e-3f))
        hint.x = rw / 2 + dx * k - hint.width / 2; hint.y = rh / 2 + dy * k - hint.height / 2
        hint.visibility = View.VISIBLE
    }.let { }

    // ------------------------------------------------------------------ how-to (opens once, reopen with ?)
    private fun showHowTo() {
        prefs.edit().putBoolean("howtoSeen", true).apply()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(28), dp(28), dp(28), dp(28))
            setBackgroundColor(0xEE141219.toInt()); isClickable = true
        }
        box.addView(text("Camufauna Lab", 30f, true))
        listOf(
            say("Solo: walk around and look at the whole room. Press start: the app hides the animals, then you hunt.", "Solo: camina y mira todo el cuarto. Toca empezar: la app esconde a los animales y tú los buscas."),
            say("Versus:", "Versus:"),
            say("1 · The hider picks an animal, walks around and taps real spots. It hides there at its real size.", "1 · El escondedor elige un animal, camina y toca lugares reales. Se esconde ahí a su tamaño real."),
            say("2 · Pass the phone. The hunter picks 3 or 5 minutes.", "2 · Pasa el teléfono. El cazador elige 3 o 5 minutos."),
            say("3 · Hunter: tap an animal when you spot it. Watch for eyes catching the light.", "3 · Cazador: toca un animal cuando lo veas. Fíjate en el brillo de los ojos.")
        ).forEach { box.addView(text(it, 17f, false)) }
        box.addView(btn(say("Got it", "Entendido"), primary = true) { root.removeView(box) })
        root.addView(box, FrameLayout.LayoutParams(-1, -1))
    }

    // ------------------------------------------------------------------ the look: see-through glass, thin edge
    private fun build() {
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val topBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            background = glass(22f); setPadding(dp(18), dp(12), dp(18), dp(12))
        }
        top = text("Camufauna Lab", 20f, true); sub = text("", 14f, false)
        topBox.addView(top); topBox.addView(sub)
        root.addView(topBox, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply { setMargins(dp(12), dp(34), dp(12), 0) })
        val help = btn("?") { showHowTo() }
        root.addView(help, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.TOP or Gravity.END).apply { setMargins(0, dp(118), dp(14), 0) })
        bar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        root.addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(10), 0, dp(10), dp(28)) })
        hint = View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xFFFFD27A.toInt(), 0x00FFD27A))
                .apply { gradientType = GradientDrawable.RADIAL_GRADIENT; gradientRadius = dp(40).toFloat() }
            visibility = View.GONE
        }
        root.addView(hint, FrameLayout.LayoutParams(dp(80), dp(80)))
        cover = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(28), dp(28), dp(28), dp(28))
            setBackgroundColor(0xFF141219.toInt()); visibility = View.GONE; isClickable = true
        }
        root.addView(cover, FrameLayout.LayoutParams(-1, -1))
        big = text("", 120f, true).apply { gravity = Gravity.CENTER; visibility = View.GONE }
        root.addView(big, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
    }

    private fun message(a: String, b: String) { top.text = a; sub.text = b }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun glass(r: Float) = GradientDrawable().apply {
        cornerRadius = r * resources.displayMetrics.density; setColor(0xB8202028.toInt()); setStroke(dp(1), 0x88E58F55.toInt())
    }
    private fun text(s: String, size: Float, bold: Boolean) = TextView(this).apply {
        text = s; textSize = size; setTextColor(Color.WHITE); gravity = Gravity.CENTER
        if (bold) typeface = Typeface.DEFAULT_BOLD; setPadding(0, dp(6), 0, dp(6))
    }
    private fun label(s: String, tag: String) = text(s, 16f, true).apply { this.tag = tag; minWidth = dp(110) }
    private fun btn(s: String, primary: Boolean = false, on: () -> Unit) = TextView(this).apply {
        text = s; textSize = 16f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
        setTextColor(if (primary) 0xFF1D1B24.toInt() else Color.WHITE)
        background = GradientDrawable().apply { cornerRadius = dp(24).toFloat(); setColor(if (primary) 0xFFE58F55.toInt() else 0xB8202028.toInt()); setStroke(dp(1), 0x88E58F55.toInt()) }
        minHeight = dp(48); minWidth = dp(48); setPadding(dp(16), dp(10), dp(16), dp(10))
        setOnClickListener { on() }
    }
    private fun chip(s: String, on: Boolean, f: () -> Unit) = btn(s, primary = on, on = f)
    private fun row(vararg v: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
        v.forEach { addView(it, LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) }) }
    }
    private fun beep(t: Int) { runCatching { tone?.startTone(t, 150) } }
}
