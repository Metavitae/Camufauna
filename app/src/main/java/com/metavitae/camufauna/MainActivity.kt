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
    private lateinit var step: TextView
    private lateinit var top: TextView
    private lateinit var sub: TextView
    private lateinit var bar: LinearLayout
    private lateinit var hint: View
    private lateinit var squareView: View
    private lateinit var topBox: LinearLayout
    private lateinit var help: TextView
    private lateinit var cover: LinearLayout
    private lateinit var big: TextView
    /** the setup cards: one question each, before the camera screen (founder Nov 28: UI too crowded) */
    private lateinit var card: LinearLayout
    private val prefs by lazy { getSharedPreferences("lab", MODE_PRIVATE) }
    private val tone by lazy { runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 70) }.getOrNull() }

    /** sizes are a share of each animal's real size (HuntGL.KINDS: Sombra sitting 1.3 m with her tail, Tapón 2 m); 1 = real */
    private val REAL = 1f
    private var huntMinutes = 3
    private var huntEndsAt = 0L
    private var blendLevel = 0   // 0 easy, 1 medium, 2 hard, 3 lines only
    private val blendValues = floatArrayOf(0f, 0.5f, 0.82f, 1f)
    /** solo = the app hides them (founder Nov 27: "when the app hides them itself, my hunt = any person's test") */
    private var solo = true
    private var soloCount = 5
    private var lastScanShown = 0L
    /** solo: the app hides them by itself once the scan has seen enough places (founder Nov 28: no "Hide them" button) */
    private var hidingAsked = false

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
        blendLevel = prefs.getInt("blendLevel", 0); g.blend = blendValues[blendLevel]
        solo = prefs.getBoolean("solo", true); soloCount = prefs.getInt("soloCount", 5); huntMinutes = prefs.getInt("huntMinutes", 3)
        root.addView(g.view, 0, FrameLayout.LayoutParams(-1, -1))
        g.view.setOnTouchListener { _, e -> if (e.action == MotionEvent.ACTION_UP) g.tapAt(e.x, e.y); true }
        if (!g.resume()) { message(say("Google AR could not start", "Google AR no pudo iniciar"), g.failed ?: ""); return }
        setupCard(1)
        // never again a silent blank: if the animal's drawing code would not build, say so on screen
        ui.postDelayed({ g.shaderError?.let { message(say("Drawing error: tell CC", "Error de dibujo: avisa a CC"), it.take(120)) } }, 2500)
    }

    // 0.9.11: the round's clock stands still while the player is away from the app and while the room is being found
    private var away = false; private var lastClockAt = 0L
    override fun onResume() { super.onResume(); away = false; gl?.let { if (hasCam() && !it.resume()) message(say("Google AR could not start", "Google AR no pudo iniciar"), it.failed ?: "") } }
    override fun onPause() { super.onPause(); if (gl?.mode == HuntGL.Mode.HUNT) { away = true; Diary.note("left the app during the hunt · clock stopped") }; gl?.pause() }
    override fun onDestroy() { super.onDestroy(); gl?.close(); tone?.release() }

    // ------------------------------------------------------------------ phases
    // ------------------------------------------------------------------ setup cards: one question per card
    private val hardNames get() = listOf(
        say("Easy", "Fácil") to say("They keep their own colours", "Conservan sus propios colores"),
        say("Medium", "Medio") to say("Half their colours, half the room's", "Mitad sus colores, mitad los del cuarto"),
        say("Hard", "Difícil") to say("They take the room's colours", "Toman los colores del cuarto"),
        say("Lines only", "Solo líneas") to say("Only their ink lines show", "Solo se ven sus líneas de tinta"))
    private val cardCount get() = if (solo) 3 else 2

    /** n = 1 who hides, 2 how hard, 3 (solo) how many and how long, 0 = animal size */
    private fun setupCard(n: Int) {
        val g = gl ?: return
        g.mode = HuntGL.Mode.HIDE; g.clearAll()
        if (markScreen != 0) leaveMarks()
        cover.visibility = View.GONE; bar.removeAllViews(); topBox.visibility = View.GONE; help.visibility = View.GONE
        card.removeAllViews(); card.visibility = View.VISIBLE
        fun head(q: String) {
            if (n > 0) card.addView(small(say("Step $n of $cardCount · before you play", "Paso $n de $cardCount · antes de jugar")))
            card.addView(text(q, 26f, true), wide(0, 24))
        }
        fun option(title: String, line: String, chosen: Boolean, on: () -> Unit) =
            card.addView(choice(title, line, chosen, on), wide(0, 12))
        fun back(to: Int) = card.addView(btn(say("Back", "Atrás"), quiet = true) { setupCard(to) }, wide(24, 0))
        when (n) {
            1 -> {
                head(say("Who hides the animals?", "¿Quién esconde a los animales?"))
                option(say("The app hides them", "La app los esconde"), say("You look around the room, then hunt them", "Miras el cuarto y luego los buscas"), solo) { setMode(true); setupCard(2) }
                option(say("A friend hides them", "Un amigo los esconde"), say("One person hides, then passes the phone", "Uno esconde y luego pasa el teléfono"), !solo) { setMode(false); setupCard(2) }
                card.addView(btn(say("Animal size · ", "Tamaño de los animales · ") + sizeText(g.sizeScale), quiet = true) { setupCard(0) }, wide(24, 0))
            }
            2 -> {
                head(say("How hard to spot?", "¿Qué tan difíciles de ver?"))
                hardNames.forEachIndexed { i, (t, l) -> option(t, l, i == blendLevel) {
                    blendLevel = i; g.blend = blendValues[i]; prefs.edit().putInt("blendLevel", i).apply()
                    if (solo) setupCard(3) else hidePhase() } }
                back(1)
            }
            3 -> {
                head(say("How many, and how long?", "¿Cuántos y cuánto tiempo?"))
                card.addView(small(say("Animals to find", "Animales por encontrar")))
                card.addView(row(*listOf(3, 5, 7, 10).map { c -> chip("$c", soloCount == c) { soloCount = c; prefs.edit().putInt("soloCount", c).apply(); setupCard(3) } }.toTypedArray()), wide(0, 16))
                card.addView(small(say("Time to find them", "Tiempo para encontrarlos")))
                card.addView(row(chip("3 min", huntMinutes == 3) { huntMinutes = 3; prefs.edit().putInt("huntMinutes", 3).apply(); setupCard(3) },
                    chip("5 min", huntMinutes == 5) { huntMinutes = 5; prefs.edit().putInt("huntMinutes", 5).apply(); setupCard(3) }), wide(0, 24))
                card.addView(btn(say("Next", "Siguiente"), primary = true) { scanPhase() }, wide(0, 0))
                back(2)
            }
            0 -> {
                head(say("How big are the animals?", "¿Qué tan grandes son los animales?"))
                card.addView(text(say("Real size is how big they are in nature", "Tamaño real es como son en la naturaleza"), 16f, false), wide(0, 16))
                card.addView(row(btn("−") { setSize(g.sizeScale / 1.25f) }, label(sizeText(g.sizeScale), "size"), btn("+") { setSize(g.sizeScale * 1.25f) }), wide(0, 12))
                card.addView(btn(say("Real size", "Tamaño real"), quiet = true) { setSize(REAL) }, wide(0, 24))
                card.addView(btn(say("Done", "Listo"), primary = true) { setupCard(1) }, wide(0, 0))
            }
        }
    }
    private fun startHiding() {
        val g = gl ?: return
        if (hidingAsked || g.mode != HuntGL.Mode.SCAN) return
        hidingAsked = true; Diary.note("scan: ${g.spotCount} places seen, ${g.confirmedCount} from two corners · the app hides them")
        g.autoHide(soloCount)
    }
    private fun setMode(s: Boolean) { solo = s; prefs.edit().putBoolean("solo", s).apply(); Diary.note("mode: " + if (s) "solo" else "versus") }

    /** the camera screen: a step label, one instruction, one main button; the setup cards are one "Back" away */
    private fun cameraScreen() { card.visibility = View.GONE; topBox.visibility = View.VISIBLE; help.visibility = View.VISIBLE; bar.removeAllViews() }

    private fun hidePhase() {
        val g = gl ?: return
        if (solo) { scanPhase(); return }
        cameraScreen(); cover.visibility = View.GONE
        g.mode = HuntGL.Mode.HIDE
        val k = HuntGL.KINDS[g.hideKind]
        message(say("Step 1 of 3 · hide", "Paso 1 de 3 · esconder"), say("Tap a real spot to hide ${k.label}", "Toca un lugar real para esconder a ${k.label}"),
            say("Move the phone slowly first · up to ${HuntGL.MAX_ANIMALS} animals", "Primero mueve el teléfono despacio · hasta ${HuntGL.MAX_ANIMALS} animales"))
        // the whole cast slides sideways (more animals than fit across the screen), opened at the picked one
        val names = row(*HuntGL.KINDS.mapIndexed { i, kk -> chip(kk.label, i == g.hideKind) { g.hideKind = i; prefs.edit().putInt("hideKind", i).apply(); hidePhase() } }.toTypedArray())
        bar.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(names)
            post { names.getChildAt(g.hideKind)?.let { scrollTo(it.left - (width - it.width) / 2, 0) } } }, LinearLayout.LayoutParams(-2, -2))
        bar.addView(btn(say("Done hiding", "Listo, ya escondí"), primary = true) {
            if (g.animals.isEmpty()) { sub.text = say("Hide at least one first", "Esconde al menos uno primero"); return@btn }
            coverPhase()
        }, wide(8, 0))
        bar.addView(row(btn(say("Back", "Atrás"), quiet = true) { setupCard(2) },
            btn(say("Start over", "Empezar de nuevo"), quiet = true) { g.clearAll(); Diary.note("hider cleared all"); hidePhase() }))
    }

    // ------------------------------------------------------------------ solo: look around, the app hides them
    private fun scanText(n: Int, sure: Int = gl?.confirmedCount ?: 0): String =
        say("Places seen: $n · $sure seen from two corners", "Lugares vistos: $n · $sure vistos desde dos esquinas")

    /**
     * Founder Nov 29: scan from the room's 4 furthest walls. At each one the player looks across the room, low and high, and taps
     * "Corner n of 4 done"; after the 4th the app matches what it saw from the corners and hides them (no "Hide them" button).
     */
    private fun scanPhase() {
        val g = gl ?: return
        cameraScreen()
        if (g.mode != HuntGL.Mode.SCAN) { g.clearAll(); Diary.note("scan started · ${g.spotCount} places and ${g.cornersDone} corners kept from before") }
        g.mode = HuntGL.Mode.SCAN; lastScanShown = 0L; hidingAsked = false
        if (g.cornersDone >= 4) { message(say("Step 1 of 3 · same room", "Paso 1 de 3 · mismo cuarto"), say("Hiding the animals…", "Escondiendo a los animales…"), scanText(g.spotCount)); startHiding(); return }
        if (g.cornersDone == 0 && g.roomSaved) { lookScreen(); return }
        cornerScreen(g.cornersDone + 1)
    }

    // ------------------------------------------------------------------ the room's two marks (founder Dec 29)
    /** the photo square over the camera, only while a mark is being photographed */
    private fun square(on: Boolean) { squareView.visibility = if (on) View.VISIBLE else View.GONE }
    private var markScreen = 0   // 0 none, 1-2 photographing that mark, 3 looking for the saved room
    /** after the 4 corners: photograph two things on the walls, so the game knows this room again */
    private fun photoScreen(n: Int, note: String? = null) {
        val g = gl ?: return
        markScreen = n; bar.removeAllViews(); square(true)
        message(say("Step 1 of 3 · picture $n of 2", "Paso 1 de 3 · foto $n de 2"),
            if (n == 1) say("Fill the square with a poster or picture on a wall", "Llena el cuadro con un póster o cuadro en la pared")
            else say("Now another one, more than a metre away", "Ahora otro, a más de un metro del primero"),
            note ?: say("So the game knows this room next time", "Así el juego reconoce este cuarto la próxima vez"))
        bar.addView(btn(say("Take picture $n", "Tomar foto $n"), primary = true) {
            bar.removeAllViews(); sub.text = say("Keep pointing at it, hold still…", "Sigue apuntándole, sin moverte…"); g.takeMark(n)
        }, wide(8, 0))
        bar.addView(btn(say("Play without pictures", "Jugar sin fotos"), quiet = true) {
            Diary.note("marks skipped at picture $n"); g.stopMarks(); markScreen = 0; square(false); hideNow()
        }, wide(0, 0))
    }
    /** a room from an earlier game: look at its two pictures and skip the corners */
    private fun lookScreen() {
        val g = gl ?: return
        markScreen = 3; g.lookForRoom(); bar.removeAllViews()
        message(say("Step 1 of 3 · same room?", "Paso 1 de 3 · ¿mismo cuarto?"), say("Point at these two, one then the other", "Apunta a estos dos, uno y luego el otro"),
            say("From about where you photographed them", "Más o menos desde donde les tomaste la foto"))
        fun photo(n: Int) = android.widget.ImageView(this).apply {
            contentDescription = say("Picture $n", "Foto $n")
            g.markPhoto(n)?.let { b -> setImageBitmap(android.graphics.Bitmap.createBitmap(b, 0, 0, b.width, b.height, android.graphics.Matrix().apply { postRotate(90f) }, true)) }
            background = glass(12f); setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        bar.addView(LinearLayout(this).apply { gravity = Gravity.CENTER
            for (n in 1..2) addView(photo(n), LinearLayout.LayoutParams(dp(110), dp(110)).apply { setMargins(dp(6), 0, dp(6), dp(8)) }) }, wide(0, 0))
        bar.addView(row(btn(say("Back", "Atrás"), quiet = true) { leaveMarks(); setupCard(3) },
            btn(say("New room", "Cuarto nuevo")) { leaveMarks(); g.forgetRoom(); Diary.note("new room asked"); cornerScreen(1); sub.text = scanText(0, 0) }))
    }
    private fun leaveMarks() { gl?.stopMarks(); markScreen = 0; square(false) }
    private fun hideNow() {
        bar.removeAllViews()
        message(say("Step 1 of 3 · room ready", "Paso 1 de 3 · cuarto listo"), say("Hiding the animals…", "Escondiendo a los animales…"), scanText(gl?.spotCount ?: 0)); startHiding()
    }
    override fun mark(what: String, n: Int) = ui.post {
        val g = gl ?: return@post
        if (g.mode == HuntGL.Mode.HUNT) { if (what == "seen") beep(ToneGenerator.TONE_PROP_BEEP2); return@post }   // the clock's screen says the rest
        if (g.mode != HuntGL.Mode.SCAN || markScreen == 0) return@post
        when (what) {
            "learned" -> { beep(ToneGenerator.TONE_PROP_ACK); if (n == 1) photoScreen(2) else { markScreen = 0; square(false); hideNow() } }
            "seen" -> if (markScreen == 3) { if (n > 0) beep(ToneGenerator.TONE_PROP_BEEP2)
                sub.text = if (n > 0) say("One found ✓ · now the other", "Uno listo ✓ · ahora el otro") else say("Those two don't match this room · try again", "Esos dos no coinciden con el cuarto · intenta otra vez") }
            "room" -> { beep(ToneGenerator.TONE_PROP_ACK); markScreen = 0; hideNow() }
            "nofile" -> { markScreen = 0; cornerScreen(1) }
            else -> { beep(ToneGenerator.TONE_PROP_NACK); photoScreen(n, when (what) {
                "detail" -> say("Too plain. Pick one with more detail", "Muy liso. Elige uno con más detalle")
                "surface" -> say("Can't measure it: move slowly, then try again", "No puedo medirlo: muévete despacio e intenta otra vez")
                "close" -> say("Too close to the first. Pick one farther away", "Muy cerca del primero. Elige uno más lejos")
                "unseen" -> say("I couldn't recognise it. Try another one", "No pude reconocerlo. Prueba con otro")
                else -> say("Move slowly, then try again", "Muévete despacio e intenta otra vez") }) }
        }
    }.let { }
    private fun cornerScreen(n: Int) {
        val g = gl ?: return
        bar.removeAllViews()
        message(say("Step 1 of 3 · corner $n of 4", "Paso 1 de 3 · esquina $n de 4"),
            if (n == 1) say("Stand by a far wall, look across the whole room", "Párate junto a una pared lejana y mira todo el cuarto")
            else say("Walk to another far wall, look across the room", "Camina a otra pared lejana y mira todo el cuarto"),
            scanText(g.spotCount))
        bar.addView(text(say("Look low and high: floor, tables, chairs, shelves", "Mira abajo y arriba: piso, mesas, sillas, repisas"), 14f, false), wide(0, 4))
        bar.addView(btn(say("Corner $n of 4 done", "Esquina $n de 4 lista"), primary = true) { g.cornerDone() }, wide(8, 0))
        bar.addView(row(btn(say("Back", "Atrás"), quiet = true) { setupCard(3) },
            btn(say("New room", "Cuarto nuevo"), quiet = true) { g.forgetRoom(); Diary.note("new room asked"); cornerScreen(1); sub.text = scanText(0, 0) }))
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
        cover.addView(small(say("Step 2 of 3 · pass the phone", "Paso 2 de 3 · pasar el teléfono")))
        cover.addView(text(say("Give the phone to the hunter", "Dale el teléfono al cazador"), 28f, true), wide(0, 8))
        cover.addView(text(say("${g.animals.size} hidden. Hunter, how long do you want?", "${g.animals.size} escondidos. Cazador, ¿cuánto tiempo quieres?"), 17f, false), wide(0, 16))
        cover.addView(row(
            chip("3 min", huntMinutes == 3) { huntMinutes = 3; coverPhase() },
            chip("5 min", huntMinutes == 5) { huntMinutes = 5; coverPhase() }))
        cover.addView(btn(say("Start the hunt", "Empezar a buscar"), primary = true) { countdown() }, wide(24, 0))
    }

    private fun countdown() {
        cover.removeAllViews(); cover.visibility = View.GONE
        cameraScreen()
        message(say("Step 2 of 3 · get ready", "Paso 2 de 3 · prepárate"), say("Get ready to hunt", "Prepárate para buscar"), say("Then tap each animal when you see it", "Luego toca cada animal cuando lo veas"))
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
        // never start a hunt with nobody to find: hide them again instead
        if (solo && g.animals.isEmpty()) { Diary.note("no animals at the start of the hunt: hiding them again"); g.mode = HuntGL.Mode.SCAN; scanPhase(); return }
        g.huntStartedAt = SystemClock.uptimeMillis()
        g.mode = HuntGL.Mode.HUNT
        huntEndsAt = g.huntStartedAt + huntMinutes * 60_000L; g.huntEndsAt = huntEndsAt
        beep(ToneGenerator.TONE_PROP_ACK)
        Diary.note("hunt started · $huntMinutes min · ${g.animals.size} hidden")
        lastClockAt = g.huntStartedAt
        bar.removeAllViews()
        bar.addView(btn(say("Give up", "Rendirse"), quiet = true) { endHunt(say("Given up", "Se rindió")) }, wide(0, 0))
        clock()
    }

    private fun clock() {
        val g = gl ?: return
        if (g.mode != HuntGL.Mode.HUNT) return
        val now = SystemClock.uptimeMillis(); val dt = now - lastClockAt; lastClockAt = now
        if (away || g.findingRoom) {   // stopped: push the end (and the start, so find times leave the gap out) forward
            huntEndsAt += dt; g.huntEndsAt = huntEndsAt; g.huntStartedAt += dt
            if (!away && !roomAskShown) message(say("Finding the room · clock stopped", "Buscando el cuarto · reloj detenido"),
                if (!g.marksHelp) say("Point the phone at where you were playing", "Apunta el teléfono a donde estabas jugando")
                else if (g.marksSeen == 1) say("One found ✓ · now the other picture", "Uno listo ✓ · ahora la otra foto")
                else say("Point at your two pictures, one then the other", "Apunta a tus dos fotos, una y luego la otra"),
                say("Move slowly · the animals come back when it knows the room", "Muévete despacio · los animales vuelven cuando reconozca el cuarto"))
            ui.postDelayed({ clock() }, 250); return
        }
        val left = ((huntEndsAt - now) / 1000).coerceAtLeast(0)
        val n = g.animals.count { it.found }
        message(say("Step 3 of 3 · find them", "Paso 3 de 3 · encuéntralos"),
            say("Found $n of ${g.animals.size}", "Encontrados $n de ${g.animals.size}") + String.format(Locale.US, "  ·  %d:%02d", left / 60, left % 60),
            say("Tap an animal when you see it · watch for shining eyes", "Toca un animal cuando lo veas · busca ojos que brillan"))
        if (left <= 0) { endHunt(say("Time's up", "Se acabó el tiempo")); return }
        ui.postDelayed({ clock() }, 250)
    }

    private fun endHunt(why: String) {
        val g = gl ?: return
        if (g.mode != HuntGL.Mode.HUNT) return
        // the missed ones are marked before the drawing thread sees the round end (else it can count them as found)
        g.animals.filter { !it.found }.forEach { it.missed = true }
        g.mode = HuntGL.Mode.DONE
        hint(null)
        val secs = (SystemClock.uptimeMillis() - g.huntStartedAt) / 1000
        val n = g.animals.count { it.found }
        Diary.note("hunt ended: $why · found $n of ${g.animals.size} in $secs s")
        beep(ToneGenerator.TONE_PROP_PROMPT)
        // show everyone where they were: the ones nobody found glow orange and the dot at the edge points to them
        // (founder test 0.9.5: "the reveal at the end has to make more noticeable the ones we missed")
        val missed = g.animals.filter { it.missed }
        g.animals.forEach { it.found = true }
        if (missed.isNotEmpty()) Diary.note("end: missed " + missed.joinToString { "#${it.id} ${it.kind.label}" })
        message(say("Game over · $why", "Fin · $why"), say("You found $n of ${g.animals.size}", "Encontraste $n de ${g.animals.size}"),
            if (missed.isEmpty()) say("Every animal found!", "¡Encontraste a todos!")
            else say("Missed: ", "Te faltaron: ") + missed.joinToString(", ") { it.kind.label } +
                say(" · they glow orange · follow the dot", " · brillan en naranja · sigue el punto"))
        bar.removeAllViews()
        bar.addView(btn(say("Play again", "Jugar otra vez"), primary = true) { hint(null); g.clearAll(); Diary.note("play again"); hidePhase() }, wide(0, 0))
        bar.addView(btn(say("Change the game", "Cambiar el juego"), quiet = true) { hint(null); Diary.note("change the game"); setupCard(1) }, wide(8, 0))
    }

    // ------------------------------------------------------------------ HuntGL callbacks (GL thread)
    override fun placed(count: Int, ok: Boolean, why: String) = ui.post {
        if (ok) { beep(ToneGenerator.TONE_PROP_BEEP2); sub.text = say("Hidden: $count of ${HuntGL.MAX_ANIMALS} · tap another spot, or Done hiding", "Escondidos: $count de ${HuntGL.MAX_ANIMALS} · toca otro lugar o Listo") }
        else sub.text = when (why) {
            "full" -> say("That's all ${HuntGL.MAX_ANIMALS}", "Ya son ${HuntGL.MAX_ANIMALS}")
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
    override fun scanned(spots: Int, confirmed: Int) = ui.post {
        val now = SystemClock.uptimeMillis()
        if (gl?.mode == HuntGL.Mode.SCAN && !hidingAsked && now - lastScanShown > 700) { lastScanShown = now; sub.text = scanText(spots, confirmed) }
    }.let { }
    override fun corner(done: Int) = ui.post {
        val g = gl ?: return@post
        if (g.mode != HuntGL.Mode.SCAN) return@post
        beep(ToneGenerator.TONE_PROP_ACK)
        if (done < 4) cornerScreen(done + 1)
        else if (!g.marksKnown) photoScreen(1)
        else { bar.removeAllViews(); message(say("Step 1 of 3 · all 4 corners", "Paso 1 de 3 · las 4 esquinas"), say("Matching the corners · hiding the animals…", "Juntando las esquinas · escondiendo a los animales…"), scanText(g.spotCount)); startHiding() }
    }.let { }
    override fun autoHidden(count: Int, why: String) = ui.post {
        // none fitted yet: keep looking, try again after 5 more places
        if (count == 0) { hidingAsked = false; gl?.forgetRoom(); cornerScreen(1); sub.text = say("No good places found: scan the 4 corners again", "No hubo buenos lugares: vuelve a escanear las 4 esquinas"); return@post }
        lastScanShown = SystemClock.uptimeMillis() + 60_000   // keep the scan count off the screen during the countdown
        Diary.note("solo: ${count} hidden by the app${if (why.isNotEmpty()) " ($why)" else ""} · blend level $blendLevel · $huntMinutes min")
        bar.removeAllViews()
        countdown()
    }.let { }
    private var roomAskShown = false
    override fun roomBack(ok: Boolean, back: Int, of: Int) = ui.post {
        val g = gl ?: return@post
        if (g.mode != HuntGL.Mode.HUNT) return@post
        if (ok) { roomAskShown = false; beep(ToneGenerator.TONE_PROP_ACK); giveUpBar(); return@post }
        roomAskShown = true
        message(say("Room not found yet", "Aún no reconoce el cuarto"),
            say("$back of $of animals are back · the clock is still stopped", "$back de $of animales volvieron · el reloj sigue detenido"),
            say("Go back to where you were playing, or hide them again", "Vuelve a donde estabas jugando, o escóndelos de nuevo"))
        bar.removeAllViews()
        bar.addView(btn(say("Keep looking", "Seguir buscando"), primary = true) { roomAskShown = false; g.keepLooking(); giveUpBar() }, wide(0, 0))
        bar.addView(btn(say("Hide them again", "Esconderlos de nuevo"), quiet = true) {
            roomAskShown = false; Diary.note("room: hide them again (round dropped, new scan)")
            g.stopFinding(); g.mode = HuntGL.Mode.DONE; hint(null); g.clearAll()
            if (solo) g.forgetRoom()
            hidePhase()
        }, wide(8, 0))
    }.let { }
    private fun giveUpBar() {
        bar.removeAllViews()
        bar.addView(btn(say("Give up", "Rendirse"), quiet = true) { endHunt(say("Given up", "Se rindió")) }, wide(0, 0))
    }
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
            say("Animals hide in your real room. You find them with the phone's camera.", "Los animales se esconden en tu cuarto real. Los encuentras con la cámara del teléfono."),
            say("The app hides them: walk slowly and look all around. They hide by themselves when the phone has seen enough.", "La app los esconde: camina despacio y mira todo alrededor. Se esconden solos cuando el teléfono ha visto suficiente."),
            say("Photograph two pictures on your walls, and the game knows the room next time.", "Toma foto a dos cuadros de tus paredes y el juego reconocerá el cuarto la próxima vez."),
            say("A friend hides them: they tap real spots, then pass you the phone.", "Un amigo los esconde: toca lugares reales y te pasa el teléfono."),
            say("To find one, tap it. Watch for eyes catching the light.", "Para encontrar uno, tócalo. Fíjate en el brillo de los ojos.")
        ).forEach { box.addView(text(it, 17f, false), wide(0, 12)) }
        box.addView(btn(say("Got it", "Entendido"), primary = true) { root.removeView(box) }, wide(16, 0))
        root.addView(box, FrameLayout.LayoutParams(-1, -1))
    }

    // ------------------------------------------------------------------ the look: see-through glass, thin edge
    private fun build() {
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        topBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            background = glass(22f); setPadding(dp(18), dp(12), dp(18), dp(12))
        }
        step = small(""); top = text("Camufauna Lab", 21f, true); sub = text("", 15f, false)
        topBox.addView(step); topBox.addView(top); topBox.addView(sub)
        // under the texts and buttons: the square a mark must fill (HuntGL.SQUARE of the width, in the middle)
        squareView = View(this).apply { visibility = View.GONE
            background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(0); setStroke(dp(3), 0xFFE58F55.toInt()) } }
        val sq = (resources.displayMetrics.widthPixels * HuntGL.SQUARE).toInt()
        root.addView(squareView, FrameLayout.LayoutParams(sq, sq, Gravity.CENTER))
        root.addView(topBox, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply { setMargins(dp(12), dp(34), dp(12), 0) })
        help = btn("?") { showHowTo() }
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
        card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(24), dp(28), dp(24), dp(28))
            setBackgroundColor(0xF0141219.toInt()); visibility = View.GONE; isClickable = true
        }
        root.addView(card, FrameLayout.LayoutParams(-1, -1))
        big = text("", 120f, true).apply { gravity = Gravity.CENTER; visibility = View.GONE }
        root.addView(big, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
    }

    private fun message(a: String, b: String) { step.visibility = View.GONE; top.text = a; sub.text = b }
    private fun message(st: String, a: String, b: String) { step.text = st; step.visibility = View.VISIBLE; top.text = a; sub.text = b }
    /** small orange label: "Step 2 of 3 · ..." */
    private fun small(s: String) = text(s, 13f, true).apply { setTextColor(0xFFE58F55.toInt()); letterSpacing = 0.04f }
    /** full width inside the margins, with space above / below in dp */
    private fun wide(above: Int, below: Int) = LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(8), dp(above), dp(8), dp(below)) }
    /** a big answer button: bold title, one plain line under it; the remembered answer is filled */
    private fun choice(title: String, line: String, chosen: Boolean, on: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(14), dp(20), dp(14)); minimumHeight = dp(64)
        background = GradientDrawable().apply { cornerRadius = dp(18).toFloat(); setColor(if (chosen) 0xFFE58F55.toInt() else 0xB8202028.toInt()); setStroke(dp(1), 0x88E58F55.toInt()) }
        val ink = if (chosen) 0xFF1D1B24.toInt() else Color.WHITE
        addView(TextView(context).apply { text = title; textSize = 19f; typeface = Typeface.DEFAULT_BOLD; setTextColor(ink) })
        addView(TextView(context).apply { text = line; textSize = 14f; setTextColor(ink); alpha = 0.85f })
        isClickable = true; setOnClickListener { on() }
    }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun glass(r: Float) = GradientDrawable().apply {
        cornerRadius = r * resources.displayMetrics.density; setColor(0xB8202028.toInt()); setStroke(dp(1), 0x88E58F55.toInt())
    }
    private fun text(s: String, size: Float, bold: Boolean) = TextView(this).apply {
        text = s; textSize = size; setTextColor(Color.WHITE); gravity = Gravity.CENTER
        if (bold) typeface = Typeface.DEFAULT_BOLD; setPadding(0, dp(6), 0, dp(6))
    }
    private fun label(s: String, tag: String) = text(s, 16f, true).apply { this.tag = tag; minWidth = dp(110) }
    /** primary = the one main action (filled); quiet = a small text button (Back, Start over) */
    private fun btn(s: String, primary: Boolean = false, quiet: Boolean = false, on: () -> Unit) = TextView(this).apply {
        text = s; textSize = if (quiet) 15f else if (primary) 18f else 16f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
        setTextColor(if (primary) 0xFF1D1B24.toInt() else Color.WHITE)
        if (quiet) { alpha = 0.85f; setShadowLayer(6f, 0f, 1f, Color.BLACK) }
        else background = GradientDrawable().apply { cornerRadius = dp(24).toFloat(); setColor(if (primary) 0xFFE58F55.toInt() else 0xB8202028.toInt()); setStroke(dp(1), 0x88E58F55.toInt()) }
        minHeight = dp(if (primary) 56 else 48); minWidth = dp(48); setPadding(dp(16), dp(10), dp(16), dp(10))
        setOnClickListener { on() }
    }
    private fun chip(s: String, on: Boolean, f: () -> Unit) = btn(s, primary = on, on = f)
    private fun row(vararg v: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
        v.forEach { addView(it, LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) }) }
    }
    private fun beep(t: Int) { runCatching { tone?.startTone(t, 150) } }
}
