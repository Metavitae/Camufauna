package com.metavitae.camufauna

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.opengl.Matrix
import android.os.SystemClock
import com.google.ar.core.Anchor
import com.google.ar.core.AugmentedImage
import com.google.ar.core.AugmentedImageDatabase
import com.google.ar.core.Config
import com.google.ar.core.Coordinates2d
import com.google.ar.core.DepthPoint
import com.google.ar.core.Frame
import com.google.ar.core.HitResult
import com.google.ar.core.LightEstimate
import com.google.ar.core.Plane
import com.google.ar.core.Point
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CopyOnWriteArrayList
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** One kind of animal in the cast: its 3D body, its sheet (paint) and its numbers, from assets/animals/<name>.* (art/glb_to_mesh.py). */
/** [lowM]..[highM] = how high above the floor it goes, like in nature (founder Nov 29: "they go as far high as they do in nature";
 *  tapirs and caimans on the floor, jaguars anywhere, the ones that fly or climb never on the floor) */
class Kind(val name: String, val label: String, val realM: Float, val lowM: Float, val highM: Float,
           /** how far above its surface it flies (0 = it stands on it) */ val hoverM: Float = 0f,
           /** the little ones (founder Jan 1, real pictures: 4 mm on the glass): keep their own colour, stand only where a surface is seen under them now */
           val little: Boolean = false) {
    val floorOnly get() = highM < 0.2f
    var body: FloatBuffer? = null; var verts = 0; var tex = 0
    /** the body kept in graphics memory (sent once, not every frame: founder test 0.9.4 still 13 fps) */
    var vbo = 0
    var h = 1f; var w = 0.5f                                   // body height and width, its length = 1
    var side = FloatArray(4); var front = FloatArray(4); var back = FloatArray(4)
    var eyeA = FloatArray(3); var eyeB = FloatArray(3)
    /** painted = it brings its own paint (Hunyuan3D-2.1, art/painted_to_mesh.py): x y z nx ny nz u v, 32 bytes a vertex */
    var painted = false
    val stride get() = if (painted) 32 else 24
}

/** A hidden animal: a 3D body pinned to the room at its feet, turned to [yawDeg] (it stays put: walk around it). widthM = its length in metres. */
class Animal(val id: Int, val kind: Kind, @Volatile var anchor: Anchor, @Volatile var widthM: Float, val blend: Float, val period: Float, val phase: Float, var yawDeg: Float) {
    @Volatile var found = false
    /** a flier's height above its pin right now: it hangs in the air and bobs about 1.5 cm (founder Jan 1: "I like Zum, make it hover"); 0 = it stands */
    val lift: Float get() = if (kind.hoverM <= 0f) 0f else {
        val t = (SystemClock.uptimeMillis() % 25_200L) / 1000f * 2f * Math.PI.toFloat()
        kind.hoverM + 0.012f * sin(t / 1.8f + phase) + 0.004f * sin(t / 0.7f)
    }
    /** the round ended and nobody found it: the reveal makes it stand out (founder test 0.9.5) */
    @Volatile var missed = false
    /** when its pin went on hold (0 = tracking) */
    var pausedSince = 0L; var waitLong = false
    /** 0.9.18: where it stands in the room's own numbers (from the two marks), and whether it was checked against the surface under it */
    var inRoom: FloatArray? = null; var settled = true
    // what the hunter could see of it (founder test 0.9.6: "I walked around these places a couple of times and never saw them")
    var onScreenS = 0f; var nearS = 0f; var closestM = 99f
    /** the longest it ever was on screen, in pixels, with its middle in the picture (founder Dec 30: "on screen 19 s" said nothing about being visible) */
    var biggestPx = 0f
    /**
     * 0.9.21 (founder Dec 30: "I never saw neither azulita. They truly never showed up"): the smallest animals borrow less of the room's
     * colour: 40% of the level's blend at 8 cm or less, all of it from 20 cm up. "Lines only" stays as the player chose it.
     */
    val blendNow get() = if (blend >= 0.85f) blend else if (kind.little) blend * 0.4f else blend * (0.4f + 0.6f * ((widthM - 0.08f) / 0.12f).coerceIn(0f, 1f))
    var depthLooks = 0; var hidOld = 0; var hidNew = 0
    /** 0.9.23: the real pictures kept of it this round (see [proofOf]) */
    var proofs = 0; var proofNear = 99f; var proofAt = 0L; var proofsEnd = 0
    /** 0.9.12: how much of it real things cover now (0..1, smoothed); almost all covered = it hides completely (no slivers) */
    var cover = 0f; var allHidden = false; var hideFade = 0f; var allHiddenS = 0f; var wallLooks = 0
}

/**
 * Google AR picture with the hidden animals drawn inside it.
 * - Hiding: a tap pins an animal at real size on the real surface under the finger.
 * - Hunting: a tap on an animal finds it.
 * The animals hide behind real things (Google AR depth), take the room's light, follow the blend dial,
 * and flash their eye-shine now and then (their tell).
 */
class HuntGL(private val a: Activity, private val ui: Ui) : GLSurfaceView.Renderer {
    interface Ui {
        fun placed(count: Int, ok: Boolean, why: String)
        fun found(id: Int, foundCount: Int)
        fun missed()
        fun tracking(ok: Boolean, why: String)
        /** angle of the nearest unfound animal on screen (radians, 0 = right, counter-clockwise), or null = none to show */
        fun hint(angle: Float?)
        /** solo: how many hiding spots the scan has found so far */
        fun scanned(spots: Int, confirmed: Int)
        /** solo: the four-corner scan has this many corners done (1..4) */
        fun corner(done: Int)
        /** solo: the app hid this many (0 = it could not) */
        fun autoHidden(count: Int, why: String)
        /** after leaving the app mid-hunt: the room was found again (ok) or not yet after 20 s (back of all pins came back) */
        fun roomBack(ok: Boolean, back: Int, of: Int)
        /** the two marks: "learned" (n), "seen" (n of 2 seen), "room" (the saved room is back), or why a photo was refused:
         *  "detail", "surface", "tracking", "unseen", "close" */
        fun mark(what: String, n: Int)
    }

    /** SCAN = solo: the player looks around the room, the app collects spots and hides the animals itself */
    enum class Mode { HIDE, SCAN, COVER, HUNT, DONE }

    /** a place an animal could stand: upward-facing, seen from where the player walked */
    private class Spot(var pose: com.google.ar.core.Pose, var trackable: com.google.ar.core.Trackable?, val kind: String,
                       val seenFrom: MutableSet<Int> = HashSet()) {
        /** seen from two or more corners of the room = really there (founder Nov 29: scan from the 4 furthest walls, then match) */
        val confirmed get() = seenFrom.size >= 2
        // what the games taught about this place (founder Nov 29: "every search becomes a way to improve the levels of difficulty")
        var found = 0; var missed = 0; var findSecs = 0f
        /** a remembered room: the surface it stands on, until Google AR sees that surface again */
        var surf: Surf? = null
        /** Google AR sees a surface right under it now (not only one at its height) */
        var solid = false
        /** from where it was out of sight behind something real */
        var looks = Looks()
        /** 0 = found at once, 1 = took long or never found; null = no game yet */
        val hardness: Float? get() = if (found + missed == 0) null else (missed + min(findSecs / 90f, found.toFloat())) / (found + missed)
    }

    companion object {
        /** the cast in this Lab (real sizes = length, sheet poses): Sombra sits (1.3 m with her tail), Tapón stands (2 m, floor only) */
        val KINDS = listOf(Kind("sombra", "Sombra", 1.3f, 0f, 2.2f),   // jaguar: anywhere ("they do anyhow"); 1.3 m with her tail out behind, 87 cm tall as before (Hunyuan 2.1 painted body Dec 31)
            Kind("tapon", "Tapón", 2.0f, 0f, 0.1f),                      // tapir: floor
            Kind("pico", "Pico", 0.5f, 0.4f, 2.5f),   // Pico: a toucan on his branch, 50 cm beak to tail (painted, Nov 28); flies = never the floor
            Kind("trasto", "Trasto", 0.385f, 0f, 2.5f),   // capuchin sitting, 42 cm tall, 38.5 cm with its tail curled in front (Hunyuan 2.1 painted body Dec 23: height = 1.09 x length)
            // Nov 29, from Leonardo three-view sheets + Hunyuan3D-2mv: the ones that fly or climb never go on the floor
            Kind("lupa", "Lupa", 0.31f, 0.4f, 2.5f),     // spectacled owl, about 45 cm tall
            Kind("rizo", "Rizo", 0.45f, 0.4f, 2.5f),     // emerald tree boa, coiled about 45 cm across (Hunyuan 2.1 painted body Dec 20: one face from every side)
            Kind("vitral", "Vitral", 0.3f, 0.4f, 2.5f),  // veiled chameleon, 30 cm with its tail rolled (Hunyuan 2.1 painted body Dec 24)
            // Nov 29 evening, new Leonardo sheets (founder: "we still have Leonardo for the missing"), painted by art/bake_paint.py
            Kind("caiman", "Caimán", 1.6f, 0f, 0.1f),     // yacare caiman lying flat: the floor only
            Kind("lento", "Lento", 0.39f, 0.6f, 2.5f),    // three-toed sloth sitting, about 50 cm tall (Hunyuan 2.1 painted body Dec 2: height = 1.27 x depth): up high, never the floor
            Kind("azulita", "Azulita", 0.2f, 0.3f, 2.5f, little = true), // blue morpho resting, wings half open; twice life size since Jan 1 (16 cm in the usual 80% game) and she flutters: never the floor (Hunyuan 2.1 painted body Dec 27)
            Kind("cuernos", "Cuernos", 0.16f, 0.4f, 2.5f),  // Hercules beetle male, 16 cm with its horn (real ones reach 18): tables, shelves and bar tops, never the floor (Hunyuan 2.1 painted body Dec 29)
            Kind("ajolote", "Ajolote", 0.25f, 0f, 1.2f),  // axolotl, 25 cm nose to tail: the floor up to table height, it does not climb (Hunyuan 2.1 painted body Dec 30)
            Kind("zum", "Zum", 0.2f, 0.4f, 2.0f, hoverM = 0.15f, little = true))   // rufous-tailed hummingbird, bigger than life like Azulita (16 cm in the usual 80% game), hovering 15 cm above tables and shelves (Hunyuan 2.1 painted body Jan 1)
        private const val PROOF_KEY = "azulita"   // whose real pictures are kept (0.9.23)
        const val SQUARE = 0.92f     // the mark photo square, as a share of the screen width
        const val MAX_ANIMALS = 10   // founder Nov 28: "Why do we need to use only 5 animals?" -> up to 10, lighter bodies
    }

    val view: GLSurfaceView = GLSurfaceView(a).apply {
        preserveEGLContextOnPause = true; setEGLContextClientVersion(2); setEGLConfigChooser(8, 8, 8, 8, 16, 0)
        setRenderer(this@HuntGL); renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
    }

    private var session: Session? = null; private var arConfig: Config? = null
    var failed: String? = null; private set
    var depthOn = false; private set
    /** set when a shader would not build: the screen says so instead of silently showing nothing */
    @Volatile var shaderError: String? = null

    @Volatile var mode = Mode.HIDE
    /** one size for every animal, as a share of its real size (1 = real): changing it resizes the hidden ones too, live
     *  (founder test Nov 27: he hid 5, then pressed − expecting them to shrink) */
    @Volatile var sizeScale = 1f
        set(v) { field = v; animals.forEach { it.widthM = it.kind.realM * v } }
    /** versus: which animal the next hider tap places */
    @Volatile var hideKind = 0
    @Volatile var blend = 0f
    @Volatile private var tap: FloatArray? = null
    @Volatile private var clearAsked = false
    val animals = CopyOnWriteArrayList<Animal>()
    private var nextId = 1
    var huntStartedAt = 0L
    /** when the hunt's time runs out (the last minute makes the hidden ones move) */
    @Volatile var huntEndsAt = 0L
    private var lastMinuteNoted = false
    private var lastFindAt = 0L
    private var lastTrackOk = true

    // GL
    private var camTex = 0; private var camProg = 0; private var aniProg = 0; private var shadowProg = 0
    private val aniLoc = HashMap<String, Int>(); private val shLoc = HashMap<String, Int>()
    private val modelM = FloatArray(16)
    private var depthTex = 0
    private var w = 1; private var h = 1
    @Volatile private var geoSet = false
    private val quad: FloatBuffer = buf(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
    private val camUvBuf: FloatBuffer = buf(FloatArray(8))
    private val camUv = FloatArray(8)
    private val viewM = FloatArray(16); private val proj = FloatArray(16); private val vp = FloatArray(16)
    private val light = floatArrayOf(1f, 1f, 1f, 1f)
    private var lightNoted = 0L

    fun tapAt(x: Float, y: Float) { tap = floatArrayOf(x, y) }
    fun clearAll() { clearAsked = true }

    // solo: spots seen while scanning (GL thread only), kept between rounds in the same room
    private val spots = ArrayList<Spot>()
    private var scanFrame = 0
    @Volatile private var forgetAsked = false
    @Volatile private var autoHideAsk = 0
    val spotCount get() = spots.size
    val confirmedCount get() = spots.count { it.confirmed }
    // the four-corner scan: where the player stood and looked across the room (x, z), kept with the room
    private val stations = ArrayList<FloatArray>()
    val cornersDone get() = stations.size
    private var standSeen = 0
    private var huntNew = 0; private var huntConfirmed = 0
    /** where each hidden animal sits, so its place learns how hard it was */
    private val hiddenAt = HashMap<Int, Spot>()
    @Volatile private var cornerAsked = false
    fun cornerDone() { cornerAsked = true }
    fun forgetRoom() { forgetAsked = true }
    /** pickSpots clears the old animals itself, so a clear still waiting is dropped here: if both arrived in the middle of a frame,
     *  the hiding ran first and the late clear wiped the new animals (founder Dec 30, second round: "hunt started · 0 hidden") */
    fun autoHide(count: Int) { clearAsked = false; autoHideAsk = count }

    fun resume(): Boolean {
        if (session == null) {
            try {
                session = Session(a).also { s ->
                    val c = Config(s)
                    c.focusMode = Config.FocusMode.AUTO
                    c.planeFindingMode = Config.PlaneFindingMode.HORIZONTAL_AND_VERTICAL
                    c.updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
                    c.lightEstimationMode = Config.LightEstimationMode.AMBIENT_INTENSITY
                    c.instantPlacementMode = Config.InstantPlacementMode.DISABLED
                    depthOn = s.isDepthModeSupported(Config.DepthMode.AUTOMATIC)
                    c.depthMode = if (depthOn) Config.DepthMode.AUTOMATIC else Config.DepthMode.DISABLED
                    s.configure(c); arConfig = c
                    Diary.note("Google AR started · depth ${if (depthOn) "ON" else "not supported"} · light: ambient intensity")
                }
            } catch (e: Exception) { failed = e.javaClass.simpleName; Diary.note("Google AR failed to start: $failed"); return false }
            geoSet = false
        }
        try { session?.resume() } catch (e: Exception) { failed = e.javaClass.simpleName; Diary.note("Google AR failed to resume: $failed"); return false }
        if (leftHunt) {
            leftHunt = false
            if (mode == Mode.HUNT) { findingSince = 0L; roomAsked = false; animals.forEach { it.pausedSince = 0L }; freshLook(); findingRoom = true
                Diary.note("came back to the hunt: finding the room again · clock stopped") }
        }
        view.onResume()
        return true
    }
    // 0.9.11 (founder Dec 2: "had to leave the game and when I returned the animals were all moved"; picked route 2):
    // after leaving, Google AR starts a new map with new numbers, so the old "last spot" re-pin put every animal in the wrong
    // place. Now, back from a hunt, the app waits for Google AR to find the old pins again (the clock stops meanwhile) and
    // the animals stay out of sight until their pins are back; after 20 s it asks: keep looking, or hide them again.
    @Volatile var findingRoom = false; private set
    private var findingSince = 0L; private var roomAsked = false; @Volatile private var leftHunt = false
    fun keepLooking() { findingSince = 0L; roomAsked = false; freshLook(); Diary.note("room: keep looking") }
    fun stopFinding() { findingRoom = false }
    fun pause() { if (mode == Mode.HUNT) leftHunt = true; view.onPause(); session?.pause() }
    fun close() { session?.close(); session = null }

    // ------------------------------------------------------------------ GL setup
    override fun onSurfaceCreated(g: GL10?, c: EGLConfig?) {
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        val t = IntArray(2 + KINDS.size); GLES20.glGenTextures(t.size, t, 0)
        camTex = t[0]; depthTex = t[1]
        KINDS.forEachIndexed { i, k -> k.tex = t[2 + i] }
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, camTex)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        for (k in KINDS) {
            loadPicture(k.tex, "animals/${k.name}.webp")
            runCatching {
                a.assets.open("animals/${k.name}.txt").bufferedReader().readLines().forEach { line ->
                    val w = line.trim().split(Regex("\\s+")); val v = w.drop(1).map { it.toFloat() }.toFloatArray()
                    when (w[0]) {
                        "height" -> k.h = v[0]
                        "width" -> k.w = v[0]
                        "side" -> k.side = v
                        "front" -> k.front = v
                        "back" -> k.back = v
                        "eyes" -> { k.eyeA = floatArrayOf(v[0], v[1], -v[2]); k.eyeB = floatArrayOf(v[0], v[1], v[2]) }
                        "eyes2" -> { k.eyeA = v.copyOfRange(0, 3); k.eyeB = v.copyOfRange(3, 6) }   // a head turned to one side
                        "painted" -> k.painted = v[0] > 0.5f
                    }
                }
            }.onFailure { Diary.note("${k.label} numbers failed: ${it.message}") }
        }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, depthTex)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        camProg = program(
            "attribute vec2 p; attribute vec2 t; varying vec2 v; void main(){ v=t; gl_Position=vec4(p,0.0,1.0); }",
            "#extension GL_OES_EGL_image_external : require\nprecision mediump float; varying vec2 v; uniform samplerExternalOES s; void main(){ gl_FragColor=vec4(texture2D(s,v).rgb,1.0); }")
        aniProg = program(asset("shaders/animal.vert"), asset("shaders/animal.frag"))
        aniLoc.clear(); shLoc.clear()   // a new GL context = new places
        shadowProg = program(asset("shaders/shadow.vert"), asset("shaders/shadow.frag"))
        // the 3D bodies: x y z nx ny nz per vertex (art/glb_to_mesh.py)
        for (k in KINDS) runCatching {
            val bytes = a.assets.open("animals/${k.name}.mesh").use { it.readBytes() }
            k.body = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()); position(0) }
            k.verts = bytes.size / k.stride
            val ids = IntArray(1); GLES20.glGenBuffers(1, ids, 0); k.vbo = ids[0]
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, k.vbo)
            k.body!!.position(0); GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, bytes.size, k.body, GLES20.GL_STATIC_DRAW)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
            Diary.note("${k.label} 3D body loaded: ${k.verts / 3} triangles")
        }.onFailure { shaderError = "3D body ${k.label}: ${it.message}"; Diary.note("${k.label} 3D body failed: ${it.message}") }
    }

    private fun loadPicture(tex: Int, name: String) {
        val bmp = a.assets.open(name).use { BitmapFactory.decodeStream(it) }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR_MIPMAP_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
        GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
        bmp.recycle()
    }

    override fun onSurfaceChanged(g: GL10?, width: Int, height: Int) {
        w = width; h = height; GLES20.glViewport(0, 0, w, h); geoSet = false
    }

    // ------------------------------------------------------------------ every frame
    // smoothness meter for the founder's tests (10 animals on the 8T and the POCO): every 10 s of a hunt, one diary line
    private var spT0 = 0L; private var spFrames = 0; private var spLast = 0L; private var spWorst = 0L
    private var tAr = 0L; private var tRead = 0L; private var tDraw = 0L
    private fun speedMeter() {
        val now = SystemClock.uptimeMillis()
        if (mode != Mode.HUNT) { spT0 = 0L; return }
        if (spT0 == 0L) { spT0 = now; spFrames = 0; spWorst = 0L; spLast = now; return }
        spFrames++; spWorst = max(spWorst, now - spLast); spLast = now
        if (now - spT0 >= 10_000) {
            // where the time goes (founder test 0.9.4: still 13 fps after smaller paints): Google AR's update, room reading, drawing
            val f = spFrames.coerceAtLeast(1)
            Diary.note("SPEED ${animals.size} animals · %.0f fps · slowest frame $spWorst ms · per frame: AR %.1f ms, reading the room %.1f ms, drawing %.1f ms · depth steady $depthSteadyPct%%".format(
                spFrames * 1000f / (now - spT0), tAr / 1e6f / f, tRead / 1e6f / f, tDraw / 1e6f / f))
            spT0 = now; spFrames = 0; spWorst = 0L; tAr = 0L; tRead = 0L; tDraw = 0L
        }
    }

    private var lostEye: FloatArray? = null   // where the camera was when it last tracked
    override fun onDrawFrame(g: GL10?) {
        speedMeter()
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        val s = session ?: return
        try {
            if (!geoSet) { @Suppress("DEPRECATION") s.setDisplayGeometry(a.windowManager.defaultDisplay.rotation, w, h); geoSet = true }
            s.setCameraTextureName(camTex)
            val t0 = System.nanoTime()
            val frame = s.update()
            tAr += System.nanoTime() - t0
            if (frame.hasDisplayGeometryChanged()) {
                quad.position(0); camUvBuf.position(0)
                frame.transformCoordinates2d(Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, quad, Coordinates2d.TEXTURE_NORMALIZED, camUvBuf)
                camUvBuf.position(0); camUvBuf.get(camUv); camUvBuf.position(0)
            }
            if (frame.timestamp == 0L) return
            drawCamera()
            val cam = frame.camera

            if (clearAsked) { clearAsked = false; animals.forEach { it.anchor.detach() }; animals.clear(); nextId = 1 }

            val ok = cam.trackingState == TrackingState.TRACKING
            if (ok != lastTrackOk) {
                lastTrackOk = ok
                val why = if (ok) "" else cam.trackingFailureReason.name
                Diary.note(if (ok) "tracking back" else "tracking lost: $why")
                ui.tracking(ok, why)
                if (ok) lostEye?.let { e -> Diary.note("the camera jumped %.1f m while tracking was lost".format(dist(cam.pose.tx() - e[0], cam.pose.ty() - e[1], cam.pose.tz() - e[2]))) }
            }

            if (ok) lostEye = floatArrayOf(cam.pose.tx(), cam.pose.ty(), cam.pose.tz())
            readLight(frame)
            val haveDepth = depthOn && uploadDepth(frame)

            cam.getViewMatrix(viewM, 0); cam.getProjectionMatrix(proj, 0, 0.05f, 60f)
            Matrix.multiplyMM(vp, 0, proj, 0, viewM, 0)
            val eye = cam.pose

            tap?.let { t -> tap = null; handleTap(frame, t[0], t[1], ok, eye) }

            if (forgetAsked) { forgetAsked = false; spots.clear(); stations.clear(); dropMarks(); Diary.note("room forgotten: scan spots and corners cleared") }
            watchMarks(frame, cam, ok)
            if (mode == Mode.SCAN && ok) { collectSpots(frame, eye); if (haveDepth) noteLooks(eye); cornerCheck(eye) }
            // founder Nov 29: "every game as a new reading for places on the room" -> the hunt keeps reading it too (lighter: every 12th frame)
            if (mode == Mode.HUNT && ok) { val t1 = System.nanoTime(); collectSpots(frame, eye, hunting = true); if (haveDepth) noteLooks(eye); tRead += System.nanoTime() - t1 }
            val ask = autoHideAsk
            if (ask > 0) { autoHideAsk = 0; pickSpots(ask, eye) }

            val proof = if (ok && !findingRoom) proofOf(eye) else null
            val bare = proof?.let { grab(it.top) }
            val t2 = System.nanoTime(); drawAnimals(eye, haveDepth); tDraw += System.nanoTime() - t2
            if (proof != null && bare != null) keepProof(proof, bare, grab(proof.top))
            if (mode == Mode.HUNT && ok && !findingRoom) { if (sightFrame % 6 == 0) sightCheck(eye, haveDepth); sightFrame++ } else lastSightMs = 0L
            if (ok && !findingRoom) coverCheck(eye, haveDepth) else lastCoverMs = 0L
            if ((mode == Mode.HUNT || mode == Mode.DONE) && ok && !findingRoom) hintCheck()
            pinCheck(eye)
        } catch (e: Exception) {
            Diary.note("frame error: ${e.javaClass.simpleName} ${e.message}")
        }
    }

    // ------------------------------------------------------------------ the proof pictures (0.9.23)
    // Founder Jan 1, after three Azulitas in the open that were never in sight: "It's about being drawn... I'm almost sure". The diary
    // only works out where she should be. So while she is hunted and in the picture, the same camera frame is kept twice, before and
    // after the animals are drawn, and the pixels that changed where she stands are counted. Nothing about her changes.
    // The pictures stay on the phone: files/proof/
    private class Proof(val an: Animal, val top: Int, val box: IntArray, val far: Float, val say: String, val end: Boolean)
    private val proofPen = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val proofH get() = min(w, h)

    private fun proofOf(eye: com.google.ar.core.Pose): Proof? {
        val end = mode == Mode.DONE
        if (mode != Mode.HUNT && !end) return null
        val now = SystemClock.uptimeMillis()
        for (an in animals) {
            if (an.kind.name != PROOF_KEY || an.found || (end && !an.missed)) continue
            if (now - an.proofAt < 1500L || (if (end) an.proofsEnd >= 3 else an.proofs >= 25)) continue
            val p = an.anchor.pose; val midY = p.ty() + an.lift + an.widthM * an.kind.h * 0.5f
            val mid = toScreen(floatArrayOf(p.tx(), midY, p.tz())) ?: continue
            if (mid[0] < w * 0.05f || mid[0] > w * 0.95f || mid[1] < h * 0.05f || mid[1] > h * 0.95f) continue
            val far = dist(p.tx() - eye.tx(), midY - eye.ty(), p.tz() - eye.tz())
            // nearer than ever this round, or 10 s since the last one (at most 12 of those)
            if (!end && far > an.proofNear * 0.85f && (now - an.proofAt < 10_000L || an.proofs >= 12)) continue
            val pts = corners(an).mapNotNull { toScreen(it) }; if (pts.size < 8) continue
            val top = (mid[1] - proofH / 2f).toInt().coerceIn(0, h - proofH)
            val box = intArrayOf((pts.minOf { it[0] } - 4f).toInt().coerceIn(0, w - 1), (pts.minOf { it[1] } - 4f).toInt().coerceIn(top, top + proofH - 1),
                (pts.maxOf { it[0] } + 4f).toInt().coerceIn(0, w - 1), (pts.maxOf { it[1] } + 4f).toInt().coerceIn(top, top + proofH - 1))
            val enc = encAt(mid[0] / w * 2f - 1f, 1f - mid[1] / h * 2f)
            val real = if (enc < 0 || enc and 0x7FFF == 0) "none" else "%.2f m%s".format((enc and 0x7FFF) / 1000f, if (enc and 0x8000 != 0) " (unsure)" else "")
            an.proofAt = now; if (end) an.proofsEnd++ else { an.proofs++; an.proofNear = min(an.proofNear, far) }
            return Proof(an, top, box, far, "room's depth there $real · covered %.0f%% · hidden whole %.0f%% · pin ${an.anchor.trackingState}".format(an.cover * 100f, an.hideFade * 100f), end)
        }
        return null
    }

    /** the screen as it is now, full width, from [top] down */
    private fun grab(top: Int): ByteBuffer {
        val b = ByteBuffer.allocateDirect(w * proofH * 4).order(ByteOrder.LITTLE_ENDIAN)
        GLES20.glPixelStorei(GLES20.GL_PACK_ALIGNMENT, 4)
        GLES20.glReadPixels(0, h - top - proofH, w, proofH, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, b)
        return b
    }

    private fun keepProof(p: Proof, bare: ByteBuffer, drawn: ByteBuffer) {
        val pw = w; val ph = proofH; val id = p.an.id; val label = p.an.kind.label
        proofPen.execute { runCatching {
            fun pixels(b: ByteBuffer): IntArray {   // bottom row first, R G B A -> top row first, A R G B
                val src = IntArray(pw * ph); b.position(0); b.asIntBuffer().get(src); val out = IntArray(pw * ph)
                for (y in 0 until ph) for (x in 0 until pw) { val c = src[(ph - 1 - y) * pw + x]
                    out[y * pw + x] = (0xFF shl 24) or ((c and 0xFF) shl 16) or (c and 0xFF00) or ((c shr 16) and 0xFF) }
                return out
            }
            val before = pixels(bare); val after = pixels(drawn); var changed = 0; var all = 0
            val x0 = p.box[0]; val x1 = p.box[2]; val y0 = p.box[1] - p.top; val y1 = p.box[3] - p.top
            for (y in y0..y1) for (x in x0..x1) { all++
                val m = before[y * pw + x]; val n = after[y * pw + x]
                if (abs((m shr 16 and 255) - (n shr 16 and 255)) + abs((m shr 8 and 255) - (n shr 8 and 255)) + abs((m and 255) - (n and 255)) > 24) changed++ }
            // a box around her place, only on the picture without her
            val red = 0xFFFF2020.toInt()
            for (x in x0..x1) { before[y0 * pw + x] = red; before[y1 * pw + x] = red }
            for (y in y0..y1) { before[y * pw + x0] = red; before[y * pw + x1] = red }
            val bmp = Bitmap.createBitmap(pw * 2, ph, Bitmap.Config.ARGB_8888)
            bmp.setPixels(before, 0, pw, 0, 0, pw, ph); bmp.setPixels(after, 0, pw, pw, 0, pw, ph)
            val dir = File(a.getExternalFilesDir(null) ?: a.filesDir, "proof").apply { mkdirs() }
            dir.listFiles()?.sortedBy { it.name }?.dropLast(80)?.forEach { it.delete() }
            val name = java.text.SimpleDateFormat("yyyyMMdd-HHmmss-SSS", java.util.Locale.US).format(java.util.Date()) + "-$id${if (p.end) "-end" else ""}.jpg"
            File(dir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }; bmp.recycle()
            Diary.note("PROOF #$id $label${if (p.end) " (after the end)" else ""}: ${"%.2f".format(p.far)} m away · $changed of $all pixels drawn at her place · ${p.say} · $name")
        }.onFailure { Diary.note("proof picture failed: ${it.javaClass.simpleName} ${it.message}") } }
    }

    private fun readLight(frame: Frame) {
        val le = frame.lightEstimate
        if (le.state == LightEstimate.State.VALID) {
            val cc = FloatArray(4); le.getColorCorrection(cc, 0)
            // Founder test 0.8.2: black silhouettes. One brightness for the whole room made them black in dim rooms, and dark when
            // looking from a dark part into a lit part. Now only the room's colour tint comes from here; the brightness comes from
            // the camera picture right around each animal (animal.frag, uCtr), so each one matches its own corner of the room.
            val mx = max(cc[0], max(cc[1], cc[2])).coerceAtLeast(0.01f)
            for (i in 0..2) light[i] += ((cc[i] / mx).coerceIn(0.75f, 1f) - light[i]) * 0.1f
            val now = SystemClock.uptimeMillis()
            if (now - lightNoted > 15_000) { lightNoted = now; Diary.note("room light: r %.2f g %.2f b %.2f · intensity %.2f".format(cc[0], cc[1], cc[2], cc[3])) }
        }
    }

    // a copy of the room's depth now and then, so the diary can say whether it hid an animal (0.9.7 measuring)
    private var depthCopy: ByteArray? = null; private var depthW = 0; private var depthH = 0; private var depthStride = 0
    private var sightFrame = 0; private var lastSightMs = 0L
    // 0.9.10 (founder Dec 2: "I could see through the furniture"; picked routes 1+2): a STEADIER room depth. Each depth
    // pixel keeps an average over about half a second and how much it jumps. Steady pixels hide with their average;
    // jumpy ones (noise, edges while turning) are marked "unsure" (top bit) and the shader asks twice the gap of them.
    private var dMean = FloatArray(0); private var dDev = FloatArray(0); private var dEnc = ShortArray(0)
    private var dBuf: ByteBuffer? = null; private var lastDepthTs = 0L; private var dW = 0; private var dH = 0
    var depthSteadyPct = 0; private set
    private fun uploadDepth(frame: Frame): Boolean {
        return try {
            frame.acquireDepthImage16Bits().use { img ->
                val p = img.planes[0]; val w = img.width; val h = img.height; val stride = p.rowStride
                val b = p.buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
                if (mode == Mode.HUNT && sightFrame % 6 == 0) {
                    val c0 = b.duplicate(); c0.position(0)
                    val n = c0.remaining(); val c = depthCopy?.takeIf { it.size == n } ?: ByteArray(n).also { depthCopy = it }
                    c0.get(c); depthW = w; depthH = h; depthStride = stride
                }
                dW = w; dH = h
                if (dMean.size != w * h) { dMean = FloatArray(w * h); dDev = FloatArray(w * h) { 300f }; dEnc = ShortArray(w * h)
                    dBuf = ByteBuffer.allocateDirect(w * h * 2).order(ByteOrder.LITTLE_ENDIAN) }
                if (img.timestamp != lastDepthTs) {   // a new depth picture (it comes slower than the screen)
                    lastDepthTs = img.timestamp; var steady = 0
                    for (y in 0 until h) for (x in 0 until w) {
                        val i = y * w + x
                        val r = (b.getShort(y * stride + x * 2).toInt() and 0xFFFF).toFloat()
                        var m = dMean[i]; var dv = dDev[i]
                        if (r <= 0f) { dv += 0.12f * (1000f - dv) }                         // no reading: grow unsure
                        else if (m <= 0f || abs(r - m) > 600f) { m = r; dv = 300f }         // new or jumped (a hand, a person)
                        else { val df = abs(r - m); m += 0.12f * (r - m); dv += 0.12f * (df - dv) }
                        dMean[i] = m; dDev[i] = dv
                        val sure = m > 0f && dv < 40f + 0.04f * m
                        if (sure) steady++
                        val mm = if (sure) m else if (r > 0f) r else 0f
                        dEnc[i] = (min(mm, 32767f).toInt() or (if (sure || mm == 0f) 0 else 0x8000)).toShort()
                    }
                    depthSteadyPct = steady * 100 / (w * h)
                    val ob = dBuf!!; ob.clear(); ob.asShortBuffer().put(dEnc); ob.position(0)
                }
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, depthTex)
                GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 2)
                GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_LUMINANCE_ALPHA, w, h, 0,
                    GLES20.GL_LUMINANCE_ALPHA, GLES20.GL_UNSIGNED_BYTE, dBuf)
            }
            true
        } catch (e: Exception) { false }   // no depth yet (first second, or too dark)
    }

    /** the same rule as animal.frag and shadow.frag: hide where something real is in front by a gap that grows with distance.
     *  0.9.17 (founder Dec 29: "animals keep on being seen even behind furnitures"): the 0.9.10 gap (25 cm + 12 %, twice when
     *  unsure = 1.2 m at 3 m) let animals right behind a sofa through; now 15 cm + 5 %, and 1.6 x where the depth is unsure */
    private fun hidesNew(enc: Int, animalM: Float): Boolean {
        val unsure = enc and 0x8000 != 0; val realM = (enc and 0x7FFF) / 1000f
        val gap = (0.15f + 0.05f * animalM) * (if (unsure) 1.6f else 1f)
        return realM > 0.05f && realM < animalM - gap
    }

    /** the room's depth (encoded, see uploadDepth) at a point on screen (-1..1), or -1 = none */
    private fun encAt(nx: Float, ny: Float): Int {
        if (dW == 0 || dEnc.size != dW * dH) return -1
        val sx = nx * 0.5f + 0.5f; val sy = ny * 0.5f + 0.5f
        val u = (camUv[0] + (camUv[2] - camUv[0]) * sx) * (1 - sy) + (camUv[4] + (camUv[6] - camUv[4]) * sx) * sy
        val vv = (camUv[1] + (camUv[3] - camUv[1]) * sx) * (1 - sy) + (camUv[5] + (camUv[7] - camUv[5]) * sx) * sy
        val px = (u * dW).toInt().coerceIn(0, dW - 1); val py = (vv * dH).toInt().coerceIn(0, dH - 1)
        return dEnc[py * dW + px].toInt() and 0xFFFF
    }

    /** 0.9.12 (founder Dec 2: "there's a shimmering that allows me to find them behind things"; picked route 2): an animal
     *  that real things cover almost completely (over 75 %, measured at 14 points of its body box, smoothed) hides completely,
     *  shadow too, and comes back below 55 %. Partly covered = the part in view still shows. */
    private var coverFrame = 0; private var lastCoverMs = 0L
    // 0.9.17: Google AR's upright surfaces (walls, wardrobe and sofa fronts), read again every second
    // 0.9.18: kept as plain outlines, so a remembered room's walls count too before Google AR has seen them again
    private var walls: List<Surf> = emptyList(); private var wallsAt = 0L
    private var remembered: List<Surf> = emptyList()
    private fun surfOf(p: Plane): Surf { val c = p.centerPose; val b = p.polygon.duplicate(); b.rewind()
        return Surf(floatArrayOf(c.tx(), c.ty(), c.tz()), c.xAxis, c.yAxis, c.zAxis, FloatArray(b.remaining()).also { b.get(it) }, p.type == Plane.Type.VERTICAL) }
    private fun livePlanes(): List<Plane> = runCatching { session?.getAllTrackables(Plane::class.java)?.filter {
        it.trackingState == TrackingState.TRACKING && it.subsumedBy == null } }.getOrNull() ?: emptyList()
    private fun freshWalls() {
        val now = SystemClock.uptimeMillis(); if (now - wallsAt < 1000L) return; wallsAt = now
        walls = livePlanes().filter { it.type == Plane.Type.VERTICAL && it.extentX * it.extentZ > 0.25f }.map { surfOf(it) } + remembered.filter { it.upright }
    }
    /** how far along a -> b (metres) the first real upright surface stands, or null = nothing in between */
    private fun wallBetween(ax: Float, ay: Float, az: Float, bx: Float, by: Float, bz: Float): Float? {
        val len = dist(bx - ax, by - ay, bz - az); var best: Float? = null
        for (wl in walls) {
            val da = wl.off(ax, ay, az); val db = wl.off(bx, by, bz)
            if (da * db >= 0f) continue
            val t = da / (da - db); val d = t * len
            if (best != null && d >= best) continue
            if (wl.has(ax + (bx - ax) * t, ay + (by - ay) * t, az + (bz - az) * t)) best = d
        }
        return best
    }
    private fun coverCheck(eye: com.google.ar.core.Pose, haveDepth: Boolean) {
        val now = SystemClock.uptimeMillis(); val dt = if (lastCoverMs == 0L) 0f else ((now - lastCoverMs) / 1000f).coerceAtMost(0.2f); lastCoverMs = now
        val measure = haveDepth && coverFrame++ % 3 == 0
        if (measure) freshWalls()
        for (an in animals) {
            if (an.found || mode != Mode.HUNT) { an.allHidden = false; an.hideFade = 0f; an.cover = 0f; continue }
            if (measure) {
                val m = model(an); var seen = 0; var hid = 0; var byWall = 0
                val pts = ArrayList<FloatArray>(14)
                for (x in floatArrayOf(-0.45f, 0.45f)) for (y in floatArrayOf(0.1f, an.kind.h * 0.9f)) for (z in floatArrayOf(-an.kind.w * 0.4f, an.kind.w * 0.4f)) pts.add(floatArrayOf(x, y, z, 1f))
                for (x in floatArrayOf(-0.3f, 0f, 0.3f)) for (y in floatArrayOf(an.kind.h * 0.35f, an.kind.h * 0.65f)) pts.add(floatArrayOf(x, y, 0f, 1f))
                for (q in pts) {
                    val w = FloatArray(4); Matrix.multiplyMV(w, 0, m, 0, q, 0)
                    val c = FloatArray(4); Matrix.multiplyMV(c, 0, vp, 0, w, 0)
                    if (c[3] <= 0.05f) continue
                    val nx = c[0] / c[3]; val ny = c[1] / c[3]
                    if (abs(nx) > 1f || abs(ny) > 1f) continue
                    val enc = encAt(nx, ny); if (enc < 0) continue
                    seen++
                    val far = dist(w[0] - eye.tx(), w[1] - eye.ty(), w[2] - eye.tz())
                    if (hidesNew(enc, far)) { hid++; continue }
                    // a wall in between hides it even where the depth is blind; an open doorway in that wall does not (sure depth goes on past it)
                    val wall = wallBetween(eye.tx(), eye.ty(), eye.tz(), w[0], w[1], w[2]) ?: continue
                    val open = enc and 0x8000 == 0 && (enc and 0x7FFF) / 1000f > wall + 0.4f
                    if (wall < far - 0.15f && !open) { hid++; byWall++ }
                }
                if (byWall > 0) an.wallLooks++
                if (seen >= 4) an.cover += 0.35f * (hid.toFloat() / seen - an.cover)
                if (!an.allHidden && an.cover > 0.75f) an.allHidden = true else if (an.allHidden && an.cover < 0.55f) an.allHidden = false
            }
            an.hideFade = (an.hideFade + (if (an.allHidden) 4f else -4f) * dt).coerceIn(0f, 1f)
            if (an.allHidden) an.allHiddenS += dt
        }
    }

    /** For each animal not found yet: was it on screen, how near, and did the room's depth hide it (the old rule:
     *  anything 25 cm in front at any distance, raw depth; the 0.9.10 rule: steadier depth, gap grows with distance). */
    private fun sightCheck(eye: com.google.ar.core.Pose, haveDepth: Boolean) {
        val now = SystemClock.uptimeMillis(); val dt = if (lastSightMs == 0L) 0f else ((now - lastSightMs) / 1000f).coerceAtMost(0.5f); lastSightMs = now
        val d = depthCopy
        for (an in animals) {
            if (an.found) continue
            val p = an.anchor.pose
            // on screen = any part of its body box in view (0.9.7 diary: Trasto and Caimán found but "on screen 0 s", because
            // only the middle of the body was checked and they were found by a head or tail at the screen edge)
            val bodySeen = corners(an).any { c -> val q = FloatArray(4); Matrix.multiplyMV(q, 0, vp, 0, c, 0)
                q[3] > 0.05f && abs(q[0] / q[3]) <= 1f && abs(q[1] / q[3]) <= 1f }
            if (bodySeen) {
                val dist0 = dist(p.tx() - eye.tx(), p.ty() + an.lift + an.widthM * an.kind.h * 0.3f - eye.ty(), p.tz() - eye.tz())
                an.onScreenS += dt; if (dist0 < 4f) an.nearS += dt; an.closestM = min(an.closestM, dist0)
                val mid = FloatArray(4); Matrix.multiplyMV(mid, 0, vp, 0, floatArrayOf(p.tx(), p.ty() + an.lift + an.widthM * an.kind.h * 0.5f, p.tz(), 1f), 0)
                if (mid[3] > 0.05f && abs(mid[0] / mid[3]) <= 1f && abs(mid[1] / mid[3]) <= 1f) an.biggestPx = max(an.biggestPx, an.widthM * proj[5] * h / 2f / mid[3])
            }
            for (k in floatArrayOf(0.3f, 0.6f)) {
                val wx = p.tx(); val wy = p.ty() + an.lift + an.widthM * an.kind.h * k; val wz = p.tz()
                val v = floatArrayOf(wx, wy, wz, 1f); val c = FloatArray(4); Matrix.multiplyMV(c, 0, vp, 0, v, 0)
                if (c[3] <= 0.05f) continue
                val nx = c[0] / c[3]; val ny = c[1] / c[3]
                if (abs(nx) > 0.95f || abs(ny) > 0.95f) continue
                val dist = dist(wx - eye.tx(), wy - eye.ty(), wz - eye.tz())
                if (!haveDepth || d == null || depthW == 0) continue
                val sx = nx * 0.5f + 0.5f; val sy = ny * 0.5f + 0.5f
                val u = (camUv[0] + (camUv[2] - camUv[0]) * sx) * (1 - sy) + (camUv[4] + (camUv[6] - camUv[4]) * sx) * sy
                val vv = (camUv[1] + (camUv[3] - camUv[1]) * sx) * (1 - sy) + (camUv[5] + (camUv[7] - camUv[5]) * sx) * sy
                val px = (u * depthW).toInt().coerceIn(0, depthW - 1); val py = (vv * depthH).toInt().coerceIn(0, depthH - 1)
                val i = py * depthStride + px * 2
                if (i + 1 >= d.size) continue
                val realM = ((d[i].toInt() and 255) or ((d[i + 1].toInt() and 255) shl 8)) / 1000f
                an.depthLooks++
                if (realM > 0.05f && realM < dist - 0.25f) an.hidOld++
                val di = py * depthW + px
                if (di < dEnc.size && hidesNew(dEnc[di].toInt() and 0xFFFF, dist)) an.hidNew++
            }
        }
    }

    // ------------------------------------------------------------------ the room's two marks (0.9.18, founder Dec 29: "yes please")
    // The player photographs two flat, detailed things on the walls. Google AR then knows them again, and together they give the room
    // its own numbers (Room.kt): a lost room comes back, and the next game in this room needs no four-corner scan.
    private val roomDir get() = File(a.filesDir, "room")
    /** is there a room from an earlier game? */
    val roomSaved get() = File(roomDir, "room.json").exists()
    fun markPhoto(n: Int): Bitmap? = runCatching { BitmapFactory.decodeFile(File(roomDir, "mark$n.png").path) }.getOrNull()
    private val markPic = arrayOfNulls<Bitmap>(2); private val markWide = FloatArray(2)
    /** pinned where each mark hangs, so the room's numbers follow Google AR's own small corrections */
    private val markPin = arrayOfNulls<Anchor>(2)
    private var roomFrame: RoomFrame? = null
    /** both marks are learned and their place in this room is known */
    @Volatile var marksKnown = false; private set
    // what the camera sees of them now: centre, first and last sighting of an unbroken look
    private val seenAt = arrayOfNulls<FloatArray>(2); private val seenPose = arrayOfNulls<com.google.ar.core.Pose>(2)
    private val seenRun = IntArray(2); private val seenLast = LongArray(2); private val steady = BooleanArray(2)
    /** how many of the two were seen steadily since the last [freshLook] */
    @Volatile var marksSeen = 0; private set
    @Volatile private var photoAsk = 0; @Volatile private var lookAsk = false; @Volatile private var stopAsk = false
    private var learning = 0; private var learnSince = 0L; private var saved: SavedRoom? = null; private var wrongNoted = 0L


    /** photograph what is in the square as mark [n] (1 or 2) */
    fun takeMark(n: Int) { photoAsk = n }
    /** watch for the saved room's marks */
    fun lookForRoom() { lookAsk = true }
    fun stopMarks() { stopAsk = true }

    /** the marks can bring this round's animals back */
    val marksHelp get() = marksKnown && animals.any { it.inRoom != null }
    private fun freshLook() { for (i in 0..1) { seenRun[i] = 0; steady[i] = false }; marksSeen = 0 }
    private fun dropMarks() {
        val had = markPic.any { it != null }
        for (i in 0..1) { markPic[i] = null; markPin[i]?.detach(); markPin[i] = null }
        roomFrame = null; marksKnown = false; learning = 0; saved = null; remembered = emptyList(); wallsAt = 0L; freshLook()
        if (had) loadPictures()
    }
    /** tell Google AR which pictures to look for; false = it refused one (not enough detail) */
    private fun loadPictures(): Boolean {
        val s = session ?: return false; val c = arConfig ?: return false; var ok = true
        val db = AugmentedImageDatabase(s)
        for (i in 0..1) markPic[i]?.let { b -> try { db.addImage("mark${i + 1}", b, markWide[i]) } catch (e: Exception) { ok = false; Diary.note("mark ${i + 1} refused by Google AR: ${e.javaClass.simpleName}") } }
        if (!ok) return false
        return try { c.augmentedImageDatabase = db; s.configure(c); true } catch (e: Exception) { Diary.note("marks: Google AR would not take the pictures: ${e.javaClass.simpleName}"); false }
    }

    private fun watchMarks(frame: Frame, cam: com.google.ar.core.Camera, ok: Boolean) {
        val now = SystemClock.uptimeMillis()
        if (stopAsk) { stopAsk = false; photoAsk = 0; lookAsk = false; saved = null; if (learning > 0) { markPic[learning - 1] = null; learning = 0 } }
        if (lookAsk) { lookAsk = false; openSaved() }
        if (photoAsk > 0) { val n = photoAsk; photoAsk = 0; if (ok) photograph(frame, cam, n) else ui.mark("tracking", n) }
        if (markPic.all { it == null }) return
        if (!ok) { freshLook(); return }
        for (img in frame.getUpdatedTrackables(AugmentedImage::class.java)) {
            if (img.trackingState != TrackingState.TRACKING || img.trackingMethod != AugmentedImage.TrackingMethod.FULL_TRACKING) continue
            val i = when (img.name) { "mark1" -> 0; "mark2" -> 1; else -> continue }
            if (markPic[i] == null) continue
            seenRun[i] = if (now - seenLast[i] < 300) seenRun[i] + 1 else 1
            seenLast[i] = now; val p = img.centerPose; seenPose[i] = p; seenAt[i] = floatArrayOf(p.tx(), p.ty(), p.tz())
            if (seenRun[i] >= 12 && !steady[i]) { steady[i] = true; marksSeen = steady.count { it }
                if (saved != null || findingRoom) { Diary.note("mark ${i + 1} seen"); ui.mark("seen", marksSeen) } }
        }
        when {
            learning > 0 -> learn(now)
            saved != null -> if (marksSeen == 2) roomFromFile(now)
        }
        // the room's numbers follow the pins while they hold
        val a0 = markPin[0]; val b0 = markPin[1]
        if (marksKnown && !findingRoom && a0?.trackingState == TrackingState.TRACKING && b0?.trackingState == TrackingState.TRACKING)
            roomFrame = RoomFrame.of(at(a0), at(b0))
    }
    private fun at(an: Anchor) = an.pose.let { floatArrayOf(it.tx(), it.ty(), it.tz()) }

    /** the middle of the camera picture, inside the square on screen, with its real width */
    private fun photograph(frame: Frame, cam: com.google.ar.core.Camera, n: Int) {
        try {
            // the square's corners on screen -> the same corners in the camera's own picture (it lies on its side)
            val half = w * SQUARE / 2; val out = FloatArray(4)
            frame.transformCoordinates2d(Coordinates2d.VIEW, floatArrayOf(w / 2f - half, h / 2f - half, w / 2f + half, h / 2f + half), Coordinates2d.IMAGE_PIXELS, out)
            val hit = surfaceHit(frame.hitTest(w / 2f, h / 2f)); val enc = encAt(0f, 0f)
            val deep = if (enc > 0 && enc and 0x8000 == 0) (enc and 0x7FFF) / 1000f else 0f
            val far = hit?.distance ?: deep
            if (far < 0.2f || far > 4f) { Diary.note("mark $n photo refused: no surface measured there"); ui.mark("surface", n); return }
            val (bmp, side) = frame.acquireCameraImage().use { img ->
                val x0 = min(out[0], out[2]).toInt().coerceIn(0, img.width - 2); val y0 = min(out[1], out[3]).toInt().coerceIn(0, img.height - 2)
                val side = min(abs(out[2] - out[0]), abs(out[3] - out[1])).toInt().coerceAtMost(min(img.width - x0, img.height - y0))
                val pl = img.planes[0]; val b = pl.buffer; val px = IntArray(side * side)
                for (y in 0 until side) for (x in 0 until side) { val g = b.get((y0 + y) * pl.rowStride + (x0 + x) * pl.pixelStride).toInt() and 255
                    px[y * side + x] = (255 shl 24) or (g shl 16) or (g shl 8) or g }
                Bitmap.createBitmap(px, side, side, Bitmap.Config.ARGB_8888) to side
            }
            val i = n - 1; val wide = (side * far / cam.imageIntrinsics.focalLength[0]).coerceIn(0.05f, 4f)
            markPic[i] = bmp; markWide[i] = wide; markPin[i]?.detach(); markPin[i] = null; marksKnown = false
            if (!loadPictures()) { markPic[i] = null; loadPictures(); ui.mark("detail", n); return }
            freshLook(); learning = n; learnSince = SystemClock.uptimeMillis()
            Diary.note("mark $n photographed: %d px · %.2f m wide · %.2f m away (surface %.2f, depth %.2f)".format(side, wide, far, hit?.distance ?: 0f, deep))
        } catch (e: Exception) { Diary.note("mark $n photo failed: ${e.javaClass.simpleName} ${e.message}"); ui.mark("tracking", n) }
    }
    /** the photo counts once Google AR has known it again in the live picture for 12 frames */
    private fun learn(now: Long) {
        val n = learning; val i = n - 1
        if (!steady[i]) {
            if (now - learnSince > 12_000) { learning = 0; markPic[i] = null; loadPictures(); Diary.note("mark $n not known again in 12 s: another one asked"); ui.mark("unseen", n) }
            return
        }
        learning = 0
        val here = seenAt[i]!!
        if (n == 2) { val first = markPin[0]?.let { at(it) }
            if (first == null || RoomFrame.apart(first, here) < 1f) { markPic[1] = null; loadPictures(); Diary.note("mark 2 too close to mark 1"); ui.mark("close", 2); return } }
        markPin[i] = session?.createAnchor(seenPose[i]!!)
        Diary.note("mark $n learned in %.1f s".format((now - learnSince) / 1000f))
        if (n == 2) {
            val a0 = at(markPin[0]!!); roomFrame = RoomFrame.of(a0, here); marksKnown = true
            Diary.note("both marks learned · %.2f m apart".format(RoomFrame.apart(a0, here)))
            saveRoom("new room")
        }
        ui.mark("learned", n)
    }

    /** write the room down in its own numbers: marks, corners, places (with what the games taught) and surfaces */
    private fun saveRoom(why: String) {
        val f = roomFrame ?: return; val a0 = markPin[0] ?: return; val b0 = markPin[1] ?: return
        if (!marksKnown || !lastTrackOk || stations.size < 4 || spots.isEmpty()) return
        try {
            val live = livePlanes().filter { it.type != Plane.Type.HORIZONTAL_DOWNWARD_FACING && it.extentX * it.extentZ >= 0.09f }.map { surfOf(it) }
            // a remembered surface stays unless Google AR sees the same one again now
            val old = remembered.filter { m -> live.none { it.upright == m.upright && abs(it.off(m.o[0], m.o[1], m.o[2])) < 0.15f && it.has(m.o[0], m.o[1], m.o[2]) } }
            val pa = at(a0); val pb = at(b0)
            val room = SavedRoom(markWide[0], markWide[1], RoomFrame.apart(pa, pb), pb[1] - pa[1],
                stations.map { f.toRoom(floatArrayOf(it[0], 0f, it[1])) },
                spots.map { SavedSpot(f.toRoom(floatArrayOf(it.pose.tx(), it.pose.ty(), it.pose.tz())), it.kind, it.seenFrom.toList(), it.found, it.missed, it.findSecs,
                    it.looks.list.map { l -> f.toRoom(floatArrayOf(l[0], 0f, l[1])).let { q -> floatArrayOf(q[0], q[2], l[2]) } }) },
                (live + old).sortedByDescending { it.area() }.take(60).map { it.toRoom(f) })
            val pics = markPic.map { it!! }
            Thread { try { synchronized(this) {
                val dir = roomDir; dir.mkdirs()
                pics.forEachIndexed { i, b -> File(dir, "mark${i + 1}.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
                val t = File(dir, "room.tmp"); t.writeText(room.toJson()); check(t.renameTo(File(dir, "room.json")))
                Diary.note("room saved ($why): ${room.spots.size} places · ${room.surfs.size} surfaces")
            } } catch (e: Exception) { Diary.note("room not saved: ${e.javaClass.simpleName} ${e.message}") } }.start()
        } catch (e: Exception) { Diary.note("room not saved: ${e.javaClass.simpleName} ${e.message}") }
    }

    private fun openSaved() {
        try {
            val r = SavedRoom.fromJson(File(roomDir, "room.json").readText())
            for (i in 0..1) { markPic[i] = markPhoto(i + 1) ?: error("photo ${i + 1} missing"); markPin[i]?.detach(); markPin[i] = null }
            markWide[0] = r.width1; markWide[1] = r.width2; marksKnown = false
            check(loadPictures()); freshLook(); learning = 0; saved = r
            Diary.note("looking for the saved room: ${r.spots.size} places · marks %.2f m apart".format(r.apart))
        } catch (e: Exception) { dropMarks(); Diary.note("saved room could not be opened: ${e.message}"); ui.mark("nofile", 0) }
    }
    private fun pinMarks() { val s = session ?: return; for (i in 0..1) { markPin[i]?.detach(); markPin[i] = s.createAnchor(seenPose[i]!!) } }

    /** both marks of the saved room are in sight: everything known about it goes back to where it is */
    private fun roomFromFile(now: Long) {
        val r = saved ?: return; val pa = seenAt[0]!!; val pb = seenAt[1]!!
        if (!RoomFrame.same(r.apart, r.rise, pa, pb)) {
            if (now - wrongNoted > 5_000) { wrongNoted = now; Diary.note("the marks do not match the saved room: %.2f m apart, were %.2f".format(RoomFrame.apart(pa, pb), r.apart)) }
            freshLook(); ui.mark("seen", 0); return
        }
        pinMarks(); val f = RoomFrame.of(pa, pb); roomFrame = f; saved = null; marksKnown = true
        var surfs = r.surfs.map { it.toWorld(f) }
        // heights: Google AR's floor and tables, where it already sees the same ones, are truer than the marks
        val up = livePlanes().filter { it.type == Plane.Type.HORIZONTAL_UPWARD_FACING && it.extentX * it.extentZ > 0.3f }
        val steps = up.mapNotNull { p -> val c = p.centerPose
            surfs.filter { !it.upright && it.has(c.tx(), it.o[1], c.tz()) }.map { c.ty() - it.o[1] }.filter { abs(it) < 0.2f }.minByOrNull { abs(it) } }.sorted()
        val dy = if (steps.isEmpty()) 0f else steps[steps.size / 2]
        surfs = surfs.map { it.raised(dy) }; remembered = surfs; wallsAt = 0L
        stations.clear(); r.corners.forEach { c -> f.toWorld(c).let { stations.add(floatArrayOf(it[0], it[2])) } }
        spots.clear(); hiddenAt.clear()
        for (s in r.spots) { val p = f.toWorld(s.p)
            spots.add(Spot(com.google.ar.core.Pose.makeTranslation(p[0], p[1] + dy, p[2]), null, s.kind, HashSet(s.from)).also { it.found = s.found; it.missed = s.missed; it.findSecs = s.secs
                s.looks.forEach { l -> f.toWorld(floatArrayOf(l[0], 0f, l[1])).let { q -> it.looks.list.add(floatArrayOf(q[0], q[2], l[2])) } } }) }
        Diary.note("the saved room is back: ${spots.size} places · ${surfs.size} surfaces · marks %.2f m apart, were %.2f · heights moved %.2f m by ${steps.size} surfaces".format(RoomFrame.apart(pa, pb), r.apart, dy))
        ui.mark("room", 2)
    }

    /** mid-hunt, both marks seen again: every hidden animal goes back to its place in the room. False = not these marks, or no numbers */
    private fun backByMarks(): Boolean {
        val was = roomFrame ?: return false; val s = session ?: return false; val pa = seenAt[0]!!; val pb = seenAt[1]!!
        val a0 = markPin[0]?.let { at(it) }; val b0 = markPin[1]?.let { at(it) }
        if (!marksKnown || a0 == null || b0 == null || animals.none { it.inRoom != null }) return false
        if (!RoomFrame.same(RoomFrame.apart(a0, b0), b0[1] - a0[1], pa, pb)) { Diary.note("the marks seen do not match this room"); freshLook(); return false }
        val f = RoomFrame.of(pa, pb); var far = 0f; var moved = 0
        for (an in animals) {
            val p = f.toWorld(an.inRoom ?: continue); val o = an.anchor.pose
            val fresh = runCatching { s.createAnchor(com.google.ar.core.Pose.makeTranslation(p[0], p[1], p[2])) }.getOrNull() ?: continue
            far = max(far, dist(p[0] - o.tx(), p[1] - o.ty(), p[2] - o.tz()))
            an.anchor.detach(); an.anchor = fresh; an.pausedSince = 0L; an.waitLong = false; an.settled = false
            an.yawDeg += Math.toDegrees((f.yaw - was.yaw).toDouble()).toFloat(); moved++
        }
        // the places, corners and surfaces move with the room too
        fun shift(p: FloatArray) = f.toWorld(was.toRoom(p))
        for (sp in spots) shift(floatArrayOf(sp.pose.tx(), sp.pose.ty(), sp.pose.tz())).let { sp.pose = com.google.ar.core.Pose.makeTranslation(it[0], it[1], it[2]) }
        for (sp in spots) for (l in sp.looks.list) shift(floatArrayOf(l[0], 0f, l[1])).let { l[0] = it[0]; l[1] = it[2] }
        for (st in stations) shift(floatArrayOf(st[0], 0f, st[1])).let { st[0] = it[0]; st[1] = it[2] }
        remembered = remembered.map { it.toRoom(was).toWorld(f) }; wallsAt = 0L
        pinMarks(); roomFrame = f; findingRoom = false
        Diary.note("room found again by its two marks: $moved animals put back · the numbers had moved up to %.2f m".format(far))
        ui.roomBack(true, moved, animals.size); return true
    }

    /** an animal placed from memory or from the marks stands exactly on the surface once Google AR measures it (up to 12 cm, once) */
    private var settleFrame = 0
    private fun settle() {
        if (++settleFrame % 30 != 0 || animals.none { !it.settled && !it.found }) return
        val up = livePlanes().filter { it.type == Plane.Type.HORIZONTAL_UPWARD_FACING && it.extentX * it.extentZ > 0.09f }
        for (an in animals) {
            if (an.settled || an.found || an.anchor.trackingState != TrackingState.TRACKING) continue
            val p = an.anchor.pose
            val y = up.filter { it.isPoseInPolygon(com.google.ar.core.Pose.makeTranslation(p.tx(), it.centerPose.ty(), p.tz())) }
                .map { it.centerPose.ty() }.filter { abs(it - p.ty()) < 0.12f }.minByOrNull { abs(it - p.ty()) } ?: continue
            an.settled = true
            if (abs(y - p.ty()) < 0.01f) continue
            val fresh = runCatching { session?.createAnchor(com.google.ar.core.Pose.makeTranslation(p.tx(), y, p.tz())) }.getOrNull() ?: continue
            Diary.note("#${an.id} ${an.kind.label} set on its surface: moved %.0f cm up or down".format((y - p.ty()) * 100))
            an.anchor.detach(); an.anchor = fresh
            an.inRoom = roomFrame?.toRoom(floatArrayOf(p.tx(), y, p.tz())) ?: an.inRoom
        }
    }

    // ------------------------------------------------------------------ taps
    private fun handleTap(frame: Frame, x: Float, y: Float, ok: Boolean, eye: com.google.ar.core.Pose) {
        when (mode) {
            Mode.HIDE -> {
                if (animals.size >= MAX_ANIMALS) { ui.placed(animals.size, false, "full"); return }
                if (!ok) { ui.placed(animals.size, false, "tracking"); return }
                val hit = surfaceHit(frame.hitTest(x, y))
                if (hit == null) { ui.placed(animals.size, false, "nosurface"); Diary.note("hide tap: no surface at %.0f,%.0f".format(x, y)); return }
                val anchor = runCatching { session?.createAnchor(hit.hitPose) }.getOrNull()
                if (anchor == null) { ui.placed(animals.size, false, "anchor"); return }
                val r = Math.random().toFloat()
                val p = hit.hitPose
                // head toward the hider, turned a little so she shows her three-quarter side
                val face = Math.toDegrees(atan2((eye.tz() - p.tz()).toDouble(), -(eye.tx() - p.tx()).toDouble())).toFloat()
                val k = KINDS[hideKind.coerceIn(0, KINDS.size - 1)]
                val an = Animal(nextId++, k, anchor, k.realM * sizeScale, blend, 9f + 6f * r, r * 9f, face + (if (r < 0.5f) -1 else 1) * (25f + 30f * r))
                an.inRoom = roomFrame?.toRoom(floatArrayOf(p.tx(), p.ty(), p.tz()))
                animals.add(an)
                val dist = dist(p.tx() - eye.tx(), p.ty() - eye.ty(), p.tz() - eye.tz())
                Diary.note("hidden #${an.id} ${k.label}: on ${kind(hit)} · %.2f m away · height %.2f m vs phone · size %.2f m · blend %.2f".format(dist, p.ty() - eye.ty(), an.widthM, blend))
                ui.placed(animals.size, true, kind(hit))
            }
            Mode.HUNT -> {
                if (findingRoom) return
                val hitAn = animals.filter { !it.found && it.anchor.trackingState != TrackingState.STOPPED }
                    .firstOrNull { tapInside(it, x, y, eye) }
                if (hitAn != null) {
                    hitAn.found = true
                    lastFindAt = SystemClock.uptimeMillis()
                    hiddenAt[hitAn.id]?.let { it.found++; it.findSecs += (lastFindAt - huntStartedAt) / 1000f }
                    val n = animals.count { it.found }
                    Diary.note("found #${hitAn.id} at %.1f s · %d of %d".format((lastFindAt - huntStartedAt) / 1000f, n, animals.size))
                    ui.found(hitAn.id, n)
                } else {
                    Diary.note("hunt tap: nothing there (%.0f,%.0f)".format(x, y)); ui.missed()
                }
            }
            else -> {}
        }
    }

    /** a real surface under the finger: a measured plane, a depth point, or a point with a known surface */
    private fun surfaceHit(hits: List<HitResult>): HitResult? = hits.firstOrNull { r ->
        when (val tr = r.trackable) {
            is Plane -> tr.trackingState == TrackingState.TRACKING && tr.isPoseInPolygon(r.hitPose)
            is DepthPoint -> tr.trackingState == TrackingState.TRACKING
            is Point -> tr.orientationMode == Point.OrientationMode.ESTIMATED_SURFACE_NORMAL
            else -> false
        }
    }
    private fun kind(r: HitResult): String = when (val tr = r.trackable) {
        is Plane -> when (tr.type) { Plane.Type.HORIZONTAL_UPWARD_FACING -> "floor/table"; Plane.Type.VERTICAL -> "wall"; else -> "ceiling" }
        is DepthPoint -> "depth point"
        else -> "point"
    }

    // ------------------------------------------------------------------ solo: the app hides them
    /** 0.9.19: which known places does something real hide from here? Only where the depth is sure; read about 5 times a second */
    private var lookFrame = 0
    private fun noteLooks(eye: com.google.ar.core.Pose) {
        if (++lookFrame % 12 != 0) return
        val q = FloatArray(4); val c = FloatArray(4)
        for (sp in spots) {
            q[0] = sp.pose.tx(); q[1] = sp.pose.ty() + 0.12f; q[2] = sp.pose.tz(); q[3] = 1f
            val far = dist(q[0] - eye.tx(), q[1] - eye.ty(), q[2] - eye.tz()); if (far < 0.5f || far > 6f) continue
            Matrix.multiplyMV(c, 0, vp, 0, q, 0); if (c[3] <= 0.05f) continue
            val nx = c[0] / c[3]; val ny = c[1] / c[3]; if (abs(nx) > 0.9f || abs(ny) > 0.9f) continue
            val enc = encAt(nx, ny); if (enc <= 0 || enc and 0x8000 != 0) continue
            val real = enc / 1000f
            if (hidesNew(enc, far)) sp.looks.add(eye.tx(), eye.tz(), true) else if (real > far - 0.08f) sp.looks.add(eye.tx(), eye.tz(), false)
        }
    }

    /** every 6th frame, probe a 4 x 6 grid of the screen for upward surfaces 0.7-5 m away (floor, tables, shelves, sofa) */
    private fun collectSpots(frame: Frame, eye: com.google.ar.core.Pose, hunting: Boolean = false) {
        if (++scanFrame % (if (hunting) 12 else 6) != 0) return
        if (hunting) freshWalls()
        // where this sighting is from: a scan corner (0-3), or while hunting the 1.5 m patch of floor the hunter stands on, so places
        // seen from new spots in the room get confirmed too
        val from = if (!hunting) stations.size.coerceAtMost(3) else 100 + (floor(eye.tx() / 1.5f).toInt() * 73 + floor(eye.tz() / 1.5f).toInt()).and(0xffff)
        val before = spots.size
        for (gx in 0 until 4) for (gy in 0 until 6) {
            val x = w * (0.15f + 0.7f * gx / 3f); val y = h * (0.15f + 0.7f * gy / 5f)
            val hit = surfaceHit(frame.hitTest(x, y)) ?: continue
            val p = hit.hitPose
            // only real measured surfaces (founder test 0.4.0: animals slid when the camera moved = pinned to loose depth
            // guesses, a little in the air or at the wrong distance). A plane at least about 30 x 30 cm, facing up.
            val pl = hit.trackable as? Plane ?: continue
            if (pl.type != Plane.Type.HORIZONTAL_UPWARD_FACING || pl.extentX * pl.extentZ < 0.09f) continue
            val d = dist(p.tx() - eye.tx(), p.ty() - eye.ty(), p.tz() - eye.tz())
            if (d < 0.7f || d > 5f) continue
            // seen again (same place, same height): remember from which corner, that is how a place gets confirmed
            val again = spots.firstOrNull { dist(it.pose.tx() - p.tx(), 0f, it.pose.tz() - p.tz()) < 0.3f && abs(it.pose.ty() - p.ty()) < 0.1f }
            if (again != null) {
                // seen again: it follows the newest measurement (founder test 0.9.4: tables re-measured during the hunt were lost)
                again.pose = p; again.trackable = hit.trackable
                if (again.seenFrom.add(from)) { if (hunting) huntConfirmed++ else standSeen++; ui.scanned(spots.size, confirmedCount) }
                continue
            }
            if (spots.size >= 400) continue
            if (hunting && !inRoom(p.tx(), p.ty(), p.tz(), 1f)) continue   // other rooms he walks through are not part of the game
            spots.add(Spot(p, hit.trackable, kind(hit), hashSetOf(from))); if (hunting) huntNew++ else standSeen++
        }
        if (spots.size != before) ui.scanned(spots.size, confirmedCount)
    }

    /**
     * 0.9.17 (founder Dec 29: animals "being hidden on rooms where I didn't scan"): the room = the area between the four corners he
     * stood at, plus [margin] around it (he stands a little off the walls), and nothing on the other side of a wall. Before, any
     * surface seen through a door, or walked past during a hunt, became a hiding place for the next round.
     */
    private fun inRoom(x: Float, y: Float, z: Float, margin: Float): Boolean {
        if (stations.isEmpty()) return true   // versus: no corners
        fun side(a: FloatArray, b: FloatArray) = (b[0] - a[0]) * (z - a[1]) - (b[1] - a[1]) * (x - a[0])
        for (i in stations.indices) for (j in i + 1 until stations.size) for (k in j + 1 until stations.size) {
            val s1 = side(stations[i], stations[j]); val s2 = side(stations[j], stations[k]); val s3 = side(stations[k], stations[i])
            val flat = abs(s1 + s2 + s3) < 0.2f   // three corners almost in a line: the lines below cover them
            if (!flat && ((s1 >= 0f && s2 >= 0f && s3 >= 0f) || (s1 <= 0f && s2 <= 0f && s3 <= 0f))) return true
        }
        var best = Float.MAX_VALUE; var nx = 0f; var nz = 0f
        for (i in stations.indices) for (j in i until stations.size) {
            val a = stations[i]; val b = stations[j]; val dx = b[0] - a[0]; val dz = b[1] - a[1]; val l2 = dx * dx + dz * dz
            val t = if (l2 < 1e-4f) 0f else (((x - a[0]) * dx + (z - a[1]) * dz) / l2).coerceIn(0f, 1f)
            val px = a[0] + dx * t; val pz = a[1] + dz * t; val d = dist(x - px, 0f, z - pz)
            if (d < best) { best = d; nx = px; nz = pz }
        }
        if (best > margin) return false
        return wallBetween(nx, y + 0.4f, nz, x, y + 0.4f, z) == null && wallBetween(nx, y + 1.2f, nz, x, y + 1.2f, z) == null
    }

    /**
     * The four corners (founder Nov 29): the player stands by each of the room's 4 furthest walls, looks across the room and
     * taps "Corner n of 4 done". After the 4th tap the app matches what was seen and hides them.
     */
    private fun cornerCheck(eye: com.google.ar.core.Pose) {
        if (!cornerAsked) return
        cornerAsked = false
        if (stations.size >= 4) return
        stations.add(floatArrayOf(eye.tx(), eye.tz()))
        Diary.note("corner ${stations.size} of 4 tapped · %d places seen here · %d places, %d seen from two corners".format(standSeen, spots.size, confirmedCount))
        standSeen = 0
        ui.corner(stations.size)
    }

    /**
     * Pick [count] spots far apart (at least the animal's width, never under 1 m), mixing floor and raised places,
     * with some chance in it so two rounds in the same room are not the same.
     */
    private fun pickSpots(count: Int, eye: com.google.ar.core.Pose) {
        val s = session ?: return
        animals.forEach { it.anchor.detach() }; animals.clear(); nextId = 1; hiddenAt.clear()
        // Founder test 0.4.0, round 2: 129 places kept but only 14 "live" (Google AR merges planes as it learns the room), and two
        // Sombras pinned to merged planes were never drawn, not even at the end. Now every place counts by its room position,
        // and every animal gets its own room pin (not one tied to a plane that can be merged away).
        // each place follows its plane as Google AR learns the room: into the plane that swallowed it, at that plane's height now
        // each place follows its plane as Google AR learns the room: into the plane that swallowed it, at that plane's height now.
        // Founder test 0.8.2: "some of them were flying" -> a place whose plane moved more than 10 cm up or down from where the
        // phone saw it has nothing real under it any more: dropped.
        // (the places themselves follow their planes now, and keep what the games taught them)
        // Founder test 0.9.5, round 4: 342 places shrank to 72 (Google AR re-drew its surfaces after 7 minutes, so most places'
        // own planes moved or stopped, and the tables went: 5 raised animals had no place). Now a place whose own plane went
        // is handed to any live surface right under it at about the same height; it is dropped only if nothing real is there.
        val livePlanes = livePlanes().filter { it.type == Plane.Type.HORIZONTAL_UPWARD_FACING }
        var rehomed = 0; var fromMemory = 0
        val real = spots.filter { sp ->
            var pl = sp.trackable as? Plane
            while (pl?.subsumedBy != null) pl = pl.subsumedBy
            val own = pl != null && pl.trackingState != TrackingState.STOPPED && abs(pl.centerPose.ty() - sp.pose.ty()) <= 0.1f
            val home = if (own) pl!! else livePlanes.firstOrNull { lp ->
                abs(lp.centerPose.ty() - sp.pose.ty()) <= 0.1f &&
                    lp.isPoseInPolygon(com.google.ar.core.Pose.makeTranslation(sp.pose.tx(), lp.centerPose.ty(), sp.pose.tz()))
            }?.also { rehomed++ }
            if (home == null) {   // 0.9.18: a remembered room: Google AR has not seen this surface again yet, the last game measured it
                val m = remembered.firstOrNull { !it.upright && abs(it.o[1] - sp.pose.ty()) <= 0.1f && it.has(sp.pose.tx(), it.o[1], sp.pose.tz()) } ?: return@filter false
                sp.pose = com.google.ar.core.Pose.makeTranslation(sp.pose.tx(), m.o[1], sp.pose.tz()); sp.trackable = null; sp.surf = m; fromMemory++
                return@filter true
            }
            sp.surf = null
            sp.pose = com.google.ar.core.Pose.makeTranslation(sp.pose.tx(), home.centerPose.ty(), sp.pose.tz()); sp.trackable = home
            true
        }
        for (sp in real) sp.solid = livePlanes.any { lp -> lp.trackingState == TrackingState.TRACKING && abs(lp.centerPose.ty() - sp.pose.ty()) <= 0.05f &&
            lp.isPoseInPolygon(com.google.ar.core.Pose.makeTranslation(sp.pose.tx(), lp.centerPose.ty(), sp.pose.tz())) }
        Diary.note("places: ${real.count { it.solid }} of ${real.size} have a surface seen right under them now")
        if (fromMemory > 0) Diary.note("places: $fromMemory stand on surfaces remembered from the last game")
        if (rehomed > 0) Diary.note("places: $rehomed moved onto the surface Google AR now sees under them")
        // only the scanned room; if that gives too few places (corners tapped far from the walls), up to 2 m around it, seen in the scan itself
        wallsAt = 0L; freshWalls()
        var all = real.filter { inRoom(it.pose.tx(), it.pose.ty(), it.pose.tz(), 1f) }
        val tight = all.size
        if (all.size < count * 2) all = real.filter { sp -> sp in all || (sp.seenFrom.any { it < 4 } && inRoom(sp.pose.tx(), sp.pose.ty(), sp.pose.tz(), 2f)) }
        Diary.note("room: corners at " + stations.joinToString { "(%.1f, %.1f)".format(it[0], it[1]) } + " · ${real.size} places real · $tight inside the room · using ${all.size} · ${walls.size} walls known")
        if (all.isEmpty()) { ui.autoHidden(0, "nospots"); return }
        // only places seen from two corners or more (real); if the room gave too few, the once-seen ones fill in
        val sure = all.filter { it.confirmed }
        val live = if (sure.size >= count * 2) sure else sure + all.filter { !it.confirmed }.shuffled().take(count * 2 - sure.size)
        Diary.note("places: ${all.size} still real · ${sure.size} seen from two corners · using ${live.size} · ${all.count { it.hardness != null }} with games behind them · last hunt added $huntNew and confirmed $huntConfirmed")
        huntNew = 0; huntConfirmed = 0
        val floorY = all.map { it.pose.ty() }.sorted()[all.size / 10]
        val up = { sp: Spot -> sp.pose.ty() - floorY }
        val onFloor = { sp: Spot -> up(sp) < 0.15f }
        // 0.9.14 (founder Dec 20: climbers bunch at table height ~0.7 m): how high the places this room gave are
        live.groupBy { sp -> when { onFloor(sp) -> 0; up(sp) < 0.6f -> 1; up(sp) < 0.9f -> 2; up(sp) < 1.3f -> 3; else -> 4 } }.let { g ->
            Diary.note("place heights: floor ${g[0]?.size ?: 0} · under 0.6 m ${g[1]?.size ?: 0} · 0.6-0.9 m ${g[2]?.size ?: 0} · 0.9-1.3 m ${g[3]?.size ?: 0} · above 1.3 m ${g[4]?.size ?: 0}")
        }
        /** the surface a place sits on (followed to the plane that swallowed it) */
        fun surface(sp: Spot): Any { var pl: Plane? = sp.trackable as? Plane; while (true) { val up = pl?.subsumedBy ?: break; pl = up }; return pl ?: sp.surf ?: sp }
        // the cast for this round: a mix, every kind at least once when there is room for it
        // founder Nov 29: "hide always as many different animals before repeating them" -> the whole cast once (shuffled), then again;
        // the ones that need a raised place go first (they have the fewest places), then the floor ones
        val cast = List((count + KINDS.size - 1) / KINDS.size) { KINDS.shuffled() }.flatten().take(count)
            .let { c -> if (c.any { it.name == PROOF_KEY }) c else c.dropLast(1) + KINDS.first { it.name == PROOF_KEY } }   // 0.9.23 test: Azulita plays every round
            .sortedByDescending { it.lowM > 0f }
        // founder test 0.9.7, round 1: six of ten found in the first 10 s, right where he stood when the app hid them.
        // Where he stands and looks now is the start: within 1.5 m of him, or in front of him (35 deg either side) within 4 m.
        // At most 2 of 10 (1 of 5) go there, and those score lower; the cap is let go only when nothing else is left.
        val fwd = eye.zAxis.let { z -> val l = sqrt(z[0] * z[0] + z[2] * z[2]).coerceAtLeast(1e-4f); floatArrayOf(-z[0] / l, -z[2] / l) }
        // 0.9.19 (founder Dec 29, after a replay with five found in 5 s: "hide them behind furniture first"): is this place out of
        // sight from where he stands now? What he saw from here counts first; if he never looked from here, the known walls,
        // table tops and seats in between decide.
        val blocks = livePlanes().filter { it.type != Plane.Type.HORIZONTAL_DOWNWARD_FACING }.map { surfOf(it) } + remembered
        val eyeAt = floatArrayOf(eye.tx(), eye.ty(), eye.tz())
        val behind: Map<Spot, Boolean> = live.associateWith { sp -> sp.looks.hiddenFrom(eyeAt[0], eyeAt[2])
            ?: sightCut(blocks, eyeAt, floatArrayOf(sp.pose.tx(), sp.pose.ty() + 0.12f, sp.pose.tz())) }
        val hid = { sp: Spot -> behind[sp] == true }
        val atStart = { sp: Spot -> !hid(sp) && run {
            val dx = sp.pose.tx() - eye.tx(); val dz = sp.pose.tz() - eye.tz(); val d = sqrt(dx * dx + dz * dz)
            d < 1.5f || (d < 4f && (dx * fwd[0] + dz * fwd[1]) / d > 0.82f)
        } }
        val startCap = max(1, count / 5)
        var strictStart = true
        val used = HashMap<Kind, Int>()
        val chosen = ArrayList<Triple<Spot, Kind, Float>>()
        val pool = live.shuffled().toMutableList()
        // 0.9.12 (founder Dec 2: big ones "not seen until I step on them"; picked route 2): the floor was taken as "big enough by
        // itself", so a 1.6 m tapir could sit half inside a sofa or a wall. Now the floor is checked like tables: the whole body
        // on open floor Google AR measured (it stops at furniture), and every body point at least 12 cm from any wall.
        val seenNow = livePlanes().map { it to surfOf(it) }
        val uprights = seenNow.filter { it.first.type == Plane.Type.VERTICAL }.map { it.second } + remembered.filter { it.upright }
        val floors = seenNow.filter { it.first.type == Plane.Type.HORIZONTAL_UPWARD_FACING }.map { it.second } + remembered.filter { !it.upright }
        fun nearWall(x: Float, y: Float, z: Float): Boolean = uprights.any { abs(it.off(x, y, z)) < 0.12f && it.has(x, y, z) }
        /** a turn (degrees) where the whole body, nose to tail and side to side, stands on this surface, or null = it does not fit
         *  (founder test 0.8.2: a 2 m tapir on a small table = most of it in the air). */
        fun fits(sp: Spot, k: Kind, len: Float): Float? {
            val start = (Math.random() * 360).toFloat()
            val y0 = sp.pose.ty()
            val under: List<Surf> = if (onFloor(sp)) floors.filter { abs(it.o[1] - y0) < 0.15f }
                else listOfNotNull((surface(sp) as? Plane)?.let { surfOf(it) } ?: sp.surf)
            if (under.isEmpty()) return null
            val hx = len * 0.5f; val hz = len * k.w * 0.5f
            val pts = ArrayList<Pair<Float, Float>>()
            for (fx in floatArrayOf(-1f, -0.5f, 0f, 0.5f, 1f)) for (fz in floatArrayOf(-1f, 0f, 1f)) pts.add(fx * hx to fz * hz)
            for (i in 0 until 8) {
                val yaw = start + i * 45f; val r = Math.toRadians(yaw.toDouble())
                val c = cos(r).toFloat(); val sn = sin(r).toFloat()
                val ok = pts.all { (x, z) ->
                    val wx = sp.pose.tx() + x * c + z * sn; val wz = sp.pose.tz() - x * sn + z * c
                    under.any { it.has(wx, it.o[1], wz) } &&
                        !nearWall(wx, y0 + 0.1f, wz) && !nearWall(wx, y0 + k.hoverM + len * k.h * 0.6f, wz)
                }
                if (ok) return yaw
            }
            return null
        }
        fun bestSpot(k: Kind): Pair<Spot, Float>? {   // the place and the turn its body fits at
            val len = k.realM * sizeScale
            // its own heights, like in nature: tapirs on the floor, birds never on it
            val mine = pool.filter { sp -> if (k.little && !sp.solid) false else if (k.floorOnly) onFloor(sp) else up(sp) <= k.highM && (k.lowM <= 0f || (!onFloor(sp) && up(sp) >= k.lowM)) }
            val needRaised = k.lowM <= 0f && !k.floorOnly && chosen.count { !onFloor(it.first) } < count / 2 && mine.any { !onFloor(it) }
            return mine.map { sp ->
                // far enough from the others: at least 1 m (0.6 m when more than 5 share the room), or 40% of the two animals' lengths together
                // two small ones may share a table or shelf (35 cm apart), like on a real shelf
                val apart0 = if (count > 5) 0.6f else 1f
                val tooNear = chosen.any { (c, ck, _) -> dist(c.pose.tx() - sp.pose.tx(), 0f, c.pose.tz() - sp.pose.tz()) < max(if (!onFloor(c) && !onFloor(sp)) 0.35f else apart0, (len + ck.realM * sizeScale) * (if (onFloor(sp)) 0.3f else 0.4f)) }
                val near = chosen.minOfOrNull { (c, _, _) -> dist(c.pose.tx() - sp.pose.tx(), 0f, c.pose.tz() - sp.pose.tz()) } ?: 3f
                // the level picks places by what the games taught: easy = places found quickly, hard = places that took long or were
                // missed (blend 0 = easiest .. 1 = hardest); a place with no game yet sits in the middle
                val hard = sp.hardness; val fitLevel = if (hard == null) 0.5f else 1f - abs(hard - blend)
                val start = atStart(sp)
                val startFull = strictStart && start && chosen.count { atStart(it.first) } >= startCap
                // 0.9.14 spread the climbers (founder Dec 20 picked it): raised ones at heights not used yet, at most two to a surface,
                // and the climbers and fliers lean to the higher places (shelves, counters, tops of furniture)
                val spread = if (onFloor(sp)) 0f else {
                    val sameHeight = chosen.count { (c, _, _) -> !onFloor(c) && abs(up(c) - up(sp)) < 0.15f }
                    val sameSurface = chosen.count { (c, _, _) -> surface(c) === surface(sp) }
                    val high = if (k.lowM >= 0.3f) 1.2f * ((up(sp) - 0.8f) / 1f).coerceIn(0f, 1f) else 0f
                    high - 0.7f * sameHeight - (if (sameSurface >= 2) 2.5f * (sameSurface - 1) else 0f)
                }
                val score = near * (0.7f + 0.6f * Math.random().toFloat()) + (if (needRaised && !onFloor(sp)) 1.5f else 0f) + 1.2f * fitLevel - (if (start) 1.5f else 0f) + spread +
                    (if (hid(sp)) 3.5f else 0f) + 1.5f * sp.looks.share()   // behind something first, then what is hidden from most of the room
                sp to (if (tooNear || startFull) -1e9f else score)   // penalties may go below 0: only -1e9 = ruled out
            }.filter { it.second > -1e8f }.sortedByDescending { it.second }.firstNotNullOfOrNull { (sp, _) -> fits(sp, k, len)?.let { sp to it } }
        }
        for (want in cast) {
            if (pool.isEmpty()) break
            // the animal asked for first, then the one used least so far (smallest first among equals): no six Trastos (founder test 0.9.0).
            // Founder test 0.9.3 (small room): Azulita three times while Caimán, Pico and Vitral were missing -> no kind more than
            // twice while another one still has a place; only when nothing else fits may one come a third time.
            val cap = (count + KINDS.size - 1) / KINDS.size + 1
            val others = KINDS.filter { it != want }.sortedWith(compareBy<Kind>({ used[it] ?: 0 }, { it.realM }))
            val tryKinds = (listOf(want) + others).filter { (used[it] ?: 0) < cap } + others.filter { (used[it] ?: 0) >= cap }
            var placed = false
            for (pass in 0..1) {
            if (placed || (pass == 1 && !strictStart)) break
            if (pass == 1) { strictStart = false; Diary.note("start view: cap let go, no other place left") }
            for (k in tryKinds) {
                val best = bestSpot(k) ?: continue
                val yaw = best.second
                if (k != want) Diary.note("no place for ${want.label} at %.2f m: ${k.label} instead".format(want.realM * sizeScale))
                chosen.add(Triple(best.first, k, yaw)); pool.remove(best.first); used[k] = (used[k] ?: 0) + 1; placed = true; break
            }
            }
            if (!placed) Diary.note("no place left for any animal")
        }
        for ((sp, k, yaw) in chosen) {
            val anchor = runCatching { s.createAnchor(sp.pose) }.getOrNull() ?: continue
            val r = Math.random().toFloat()
            val an = Animal(nextId++, k, anchor, k.realM * sizeScale, blend, 9f + 6f * r, r * 9f, yaw)
            an.inRoom = roomFrame?.toRoom(floatArrayOf(sp.pose.tx(), sp.pose.ty(), sp.pose.tz())); an.settled = sp.trackable != null
            animals.add(an); hiddenAt[an.id] = sp
            Diary.note("app hid #${an.id} ${k.label}: on ${if (onFloor(sp)) "floor" else sp.kind} · %.2f m above the floor · size %.2f m · seen from %d corners · blend %.2f · %s, hidden from %.0f%% of %d looks".format(up(sp), an.widthM, sp.seenFrom.size, blend, if (hid(sp)) "BEHIND something" else "in view", sp.looks.share() * 100, sp.looks.list.size))
        }
        Diary.note("behind furniture: ${chosen.count { hid(it.first) }} of ${chosen.size} animals · ${behind.values.count { it }} of ${live.size} places were out of sight from the start")
        Diary.note("app hiding: ${animals.size} of $count asked · from ${live.size} spots · ${chosen.count { atStart(it.first) }} near or in view of the start (cap $startCap) · ${pool.count(atStart)} start places unused")
        ui.autoHidden(animals.size, if (animals.size < count) "fewspots" else "")
    }

    // ------------------------------------------------------------------ drawing the animals
    /** her body's model matrix: at the anchor's spot, turned to her yaw, scaled to her length (stays level even on a tilted surface) */
    private fun model(an: Animal): FloatArray {
        val p = an.anchor.pose
        Matrix.setIdentityM(modelM, 0); Matrix.translateM(modelM, 0, p.tx(), p.ty() + an.lift, p.tz())
        // founder test 0.9.7 (Trasto and Tapón in view 27 s and 38 s from 3.3 m, never spotted) + his Nov 27 idea "hunters need
        // things to follow": in the last minute every hidden one turns its head a little and hops, every 4.5-7.5 s
        val tw = twitch(an)
        if (tw > 0f) Matrix.translateM(modelM, 0, 0f, max(an.widthM * 0.05f, 0.02f) * tw, 0f)   // at least 2 cm: Azulita's hop was 4 mm
        Matrix.rotateM(modelM, 0, an.yawDeg + 12f * tw * (if (an.id % 2 == 0) 1f else -1f), 0f, 1f, 0f); Matrix.scaleM(modelM, 0, an.widthM, an.widthM, an.widthM)
        return modelM
    }

    /** the 8 corners of her body's box, in the room */
    private fun corners(an: Animal): List<FloatArray> {
        val m = model(an).copyOf()
        val out = ArrayList<FloatArray>(8)
        for (x in floatArrayOf(-0.5f, 0.5f)) for (y in floatArrayOf(0f, an.kind.h)) for (z in floatArrayOf(-an.kind.w / 2, an.kind.w / 2)) {
            val r = FloatArray(4); Matrix.multiplyMV(r, 0, m, 0, floatArrayOf(x, y, z, 1f), 0); out.add(r)
        }
        return out
    }

    private fun toScreen(v: FloatArray): FloatArray? {
        val r = FloatArray(4); Matrix.multiplyMV(r, 0, vp, 0, floatArrayOf(v[0], v[1], v[2], 1f), 0)
        if (r[3] <= 0.01f) return null
        return floatArrayOf((r[0] / r[3] + 1f) / 2f * w, (1f - r[1] / r[3]) / 2f * h)
    }

    private fun tapInside(an: Animal, x: Float, y: Float, eye: com.google.ar.core.Pose): Boolean {
        val pts = corners(an).map { toScreen(it) ?: return false }
        val minX = pts.minOf { it[0] }; val maxX = pts.maxOf { it[0] }
        val minY = pts.minOf { it[1] }; val maxY = pts.maxOf { it[1] }
        val mx = (maxX - minX) * 0.12f + 24f; val my = (maxY - minY) * 0.12f + 24f
        return x in (minX - mx)..(maxX + mx) && y in (minY - my)..(maxY + my)
    }

    private fun drawAnimals(eye: com.google.ar.core.Pose, haveDepth: Boolean) {
        if (mode == Mode.COVER || mode == Mode.SCAN) return
        // founder test 0.5.0 b6: 22 s in, Google AR put every pin "on hold" (PAUSED) while the camera still tracked, and paused
        // pins were not drawn: 1 of 4 found. A paused pin keeps its last known spot, so the animal stays there and visible.
        val live = animals.filter { it.anchor.trackingState != TrackingState.STOPPED &&
            (!findingRoom || it.anchor.trackingState == TrackingState.TRACKING) }   // back from leaving: only pins found again
        if (live.isEmpty()) return
        GLES20.glEnable(GLES20.GL_BLEND); GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)

        // 1 · soft shadows on the real floor under each one (fainter as she blends in)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST); GLES20.glDepthMask(false)
        GLES20.glUseProgram(shadowProg)
        val su = { n: String -> shLoc.getOrPut(n) { GLES20.glGetUniformLocation(shadowProg, n) } }
        GLES20.glUniformMatrix4fv(su("uVP"), 1, false, vp, 0)
        // 0.9.12: a shadow behind real things hides like its animal (it showed through sofas: "I could see through")
        GLES20.glUniformMatrix4fv(su("uView"), 1, false, viewM, 0)
        GLES20.glUniform2f(su("uC0"), camUv[0], camUv[1]); GLES20.glUniform2f(su("uC1"), camUv[2], camUv[3])
        GLES20.glUniform2f(su("uC2"), camUv[4], camUv[5]); GLES20.glUniform2f(su("uC3"), camUv[6], camUv[7])
        GLES20.glActiveTexture(GLES20.GL_TEXTURE3); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, depthTex); GLES20.glUniform1i(su("uDepth"), 3)
        val sq = GLES20.glGetAttribLocation(shadowProg, "q")
        quad.position(0); GLES20.glVertexAttribPointer(sq, 2, GLES20.GL_FLOAT, false, 0, quad); GLES20.glEnableVertexAttribArray(sq)
        for (an in live) {
            val sm = model(an); if (an.kind.hoverM > 0f) sm[13] -= an.lift   // a flier's shadow stays down on the surface
            GLES20.glUniformMatrix4fv(su("uModel"), 1, false, sm, 0)
            GLES20.glUniform1f(su("uShW"), an.kind.w / 2 * 1.1f)
            GLES20.glUniform1f(su("uDark"), 0.42f * (1f - (if (an.found) 0f else an.blendNow) * 0.7f) * (1f - an.hideFade))
            GLES20.glUniform1f(su("uDepthOn"), if (haveDepth && mode != Mode.DONE && !an.found) 1f else 0f)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        }
        GLES20.glDisableVertexAttribArray(sq)

        // 2 · her 3D body: nearer parts of her hide farther parts of her
        GLES20.glClear(GLES20.GL_DEPTH_BUFFER_BIT)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST); GLES20.glDepthMask(true); GLES20.glDepthFunc(GLES20.GL_LEQUAL)
        GLES20.glEnable(GLES20.GL_CULL_FACE); GLES20.glCullFace(GLES20.GL_BACK); GLES20.glFrontFace(GLES20.GL_CCW)
        GLES20.glUseProgram(aniProg)
        // the uniforms' places are looked up once, not ten times a frame (founder test 0.9.3: 13-14 fps)
        val u = { n: String -> aniLoc.getOrPut(n) { GLES20.glGetUniformLocation(aniProg, n) } }
        GLES20.glUniformMatrix4fv(u("uVP"), 1, false, vp, 0)
        GLES20.glUniformMatrix4fv(u("uView"), 1, false, viewM, 0)
        GLES20.glUniform3f(u("uEyePos"), eye.tx(), eye.ty(), eye.tz())
        GLES20.glUniform2f(u("uC0"), camUv[0], camUv[1]); GLES20.glUniform2f(u("uC1"), camUv[2], camUv[3])
        GLES20.glUniform2f(u("uC2"), camUv[4], camUv[5]); GLES20.glUniform2f(u("uC3"), camUv[6], camUv[7])
        GLES20.glUniform3f(u("uLight"), light[0], light[1], light[2])
        // at the end everyone is shown where they were, even behind real things
        val depthOn = haveDepth && mode != Mode.DONE
        GLES20.glUniform1i(u("uCol"), 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE2); GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, camTex); GLES20.glUniform1i(u("uCam"), 2)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE3); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, depthTex); GLES20.glUniform1i(u("uDepth"), 3)
        val ap = GLES20.glGetAttribLocation(aniProg, "p"); val anrm = GLES20.glGetAttribLocation(aniProg, "n"); val auv = GLES20.glGetAttribLocation(aniProg, "t")
        GLES20.glEnableVertexAttribArray(ap); GLES20.glEnableVertexAttribArray(anrm)

        val t = (SystemClock.uptimeMillis() - huntStartedAt) / 1000f
        // one kind at a time: its body, its paint and its numbers, then every animal of that kind
        for ((k, group) in live.groupBy { it.kind }) {
            if (k.body == null || k.vbo == 0) continue
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, k.vbo)
            GLES20.glVertexAttribPointer(ap, 3, GLES20.GL_FLOAT, false, k.stride, 0)
            GLES20.glVertexAttribPointer(anrm, 3, GLES20.GL_FLOAT, false, k.stride, 12)
            if (auv >= 0) {
                if (k.painted) { GLES20.glVertexAttribPointer(auv, 2, GLES20.GL_FLOAT, false, k.stride, 24); GLES20.glEnableVertexAttribArray(auv) }
                else { GLES20.glDisableVertexAttribArray(auv); GLES20.glVertexAttrib2f(auv, 0f, 0f) }
            }
            GLES20.glUniform1f(u("uPainted"), if (k.painted) 1f else 0f)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, k.tex)
            GLES20.glUniform4f(u("uSide"), k.side[0], k.side[1], k.side[2], k.side[3])
            GLES20.glUniform4f(u("uFront"), k.front[0], k.front[1], k.front[2], k.front[3])
            GLES20.glUniform4f(u("uBack"), k.back[0], k.back[1], k.back[2], k.back[3])
            GLES20.glUniform1f(u("uH"), k.h); GLES20.glUniform1f(u("uW"), k.w)
            GLES20.glUniform3f(u("uEyeA"), k.eyeA[0], k.eyeA[1], k.eyeA[2]); GLES20.glUniform3f(u("uEyeB"), k.eyeB[0], k.eyeB[1], k.eyeB[2])
          for (an in group) {
            GLES20.glUniformMatrix4fv(u("uModel"), 1, false, model(an), 0)
            val beat = flutter(an); GLES20.glUniform1f(u("uFlap"), 0.9f * beat); GLES20.glUniform1f(u("uFlash"), beat)
            // where its middle is on screen: the light it takes is the room's right there
            val ap0 = an.anchor.pose; val cv = floatArrayOf(ap0.tx(), ap0.ty() + an.lift + an.widthM * k.h * 0.5f, ap0.tz(), 1f); val cc = FloatArray(4)
            Matrix.multiplyMV(cc, 0, vp, 0, cv, 0)
            if (cc[3] > 0.01f) GLES20.glUniform2f(u("uCtr"), (cc[0] / cc[3]).coerceIn(-1f, 1f), (cc[1] / cc[3]).coerceIn(-1f, 1f))
            else GLES20.glUniform2f(u("uCtr"), 0f, 0f)
            // found animals show in full colour; hiding shows what the hunter will get
            GLES20.glUniform1f(u("uBlend"), if (an.found) 0f else an.blendNow)
            // the eye-shine reaches at least 1 cm in the room (it shrank with the body: 2 mm on Azulita, about 4 pixels from 1 m)
            val eyeR = max(0.0245f, (0.010f / an.widthM).coerceAtMost(0.2f)); GLES20.glUniform1f(u("uEyeR2"), eyeR * eyeR)
            // founder test 0.9.5: "why do figures disappear when already found?" -> they were still hidden behind whatever Google
            // AR's depth put in front of them (noisy past ~2 m). Once found, an animal always shows.
            GLES20.glUniform1f(u("uDepthOn"), if (depthOn && !an.found) 1f else 0f)
            GLES20.glUniform1f(u("uVisMul"), 1f - an.hideFade)
            // the reveal: the ones nobody found pulse with a thick orange line and a glow; the found ones step back a little
            val pulse = 0.5f + 0.5f * kotlin.math.sin(SystemClock.uptimeMillis() / 1000f * 5f)
            val missedNow = mode == Mode.DONE && an.missed
            GLES20.glUniform1f(u("uShine"), if (mode == Mode.HUNT && !an.found) tell(t, an) else if (missedNow) 1f else 0f)
            GLES20.glUniform1f(u("uGlow"), if (missedNow) 0.25f + 0.35f * pulse else 0f)
            GLES20.glUniform1f(u("uAlpha"), if (mode == Mode.DONE && !an.missed && animals.any { it.missed }) 0.55f else 1f)
            GLES20.glUniform3f(u("uInk"), if (missedNow) 1f else 0.05f, if (missedNow) 0.45f else 0.04f, if (missedNow) 0.08f else 0.05f)
            // founder Dec 29: "Azulita black lines are too thick" -> 6 mm is right for a jaguar, not for a 9 cm butterfly: at most 1.8% of its length
            // a · the ink outline: the body pushed out about 6 mm and drawn from behind = one clean, even line around it
            GLES20.glCullFace(GLES20.GL_FRONT)
            GLES20.glUniform1f(u("uOutline"), (if (missedNow) 0.012f + 0.010f * pulse else min(0.006f, 0.018f * an.widthM)) / an.widthM)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, k.verts)
            // b · the body itself
            GLES20.glCullFace(GLES20.GL_BACK); GLES20.glUniform1f(u("uOutline"), 0f)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, k.verts)
          }
        }
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        if (auv >= 0) GLES20.glDisableVertexAttribArray(auv)
        GLES20.glDisableVertexAttribArray(ap); GLES20.glDisableVertexAttribArray(anrm)
        GLES20.glDisable(GLES20.GL_CULL_FACE); GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisable(GLES20.GL_BLEND); GLES20.glDepthMask(true)
    }

    /** eye-shine pulse: about 0.7 s, every 9-15 s per animal */
    private fun tell(t: Float, an: Animal): Float {
        val x = ((t + an.phase) % an.period)
        return max(twitch(an), if (x < 0.7f) (1f - abs(x / 0.35f - 1f)).coerceIn(0f, 1f) else 0f)
    }

    /** Azulita opens and closes her wings (founder Jan 1 picked "both": flutter + bigger): three beats in 1.5 s, every 4 s; 0 = as painted, 1 = wide open */
    private fun flutter(an: Animal): Float {
        if (an.kind.name != "azulita") return 0f
        val x = (SystemClock.uptimeMillis() % 4_000_000L) / 1000f + an.phase
        val y = x % 4f
        return if (y < 1.5f) sin(y / 0.5f * Math.PI.toFloat()).let { it * it } else 0f
    }

    /** the last-minute move: 0..1 for 0.6 s, every half of its tell period, only while hunted and not found */
    private fun twitch(an: Animal): Float {
        if (mode != Mode.HUNT || an.found || huntEndsAt == 0L) return 0f
        val now = SystemClock.uptimeMillis(); if (huntEndsAt - now > 60_000L) return 0f
        val x = ((now - huntStartedAt) / 1000f + an.phase) % (an.period * 0.5f)
        return if (x < 0.6f) sin(x / 0.6f * Math.PI.toFloat()) else 0f
    }

    // ------------------------------------------------------------------ hint: a glow at the screen edge toward the nearest animal
    private var hintShowing = false
    /** the diary says when an animal's room pin stops tracking during a hunt (it is then not drawn), and where each one was at the end */
    private var lastPinNote = 0L; private var lastModeSeen = Mode.HIDE
    private fun pinCheck(eye: com.google.ar.core.Pose) {
        val now = SystemClock.uptimeMillis()
        if (findingRoom) {
            if (mode != Mode.HUNT) { findingRoom = false; return }
            if (findingSince == 0L) findingSince = now
            val wait = animals.filter { !it.found }
            val back = wait.count { it.anchor.trackingState == TrackingState.TRACKING }
            if (lastTrackOk && marksSeen == 2 && backByMarks()) return
            if (lastTrackOk && back == wait.size) {
                findingRoom = false
                Diary.note("room found again after %.1f s: all %d pins back where they were".format((now - findingSince) / 1000f, wait.size))
                ui.roomBack(true, back, wait.size)
            } else if (!roomAsked && now - findingSince > 20_000) {
                roomAsked = true
                Diary.note("room not found after 20 s: $back of ${wait.size} pins back · asking: keep looking or hide again")
                ui.roomBack(false, back, wait.size)
            }
            return   // never re-pin from old-map numbers while the room is being found
        }
        // founder test b7: after a one-second tracking slip, two pins stayed on hold for the rest of the round and those animals
        // vanished. A pin on hold for 2 s while the camera tracks again is replaced by a fresh pin at its last known spot.
        // 0.9.17: when ALL pins go on hold at once, Google AR lost the room itself (diary Dec 29: 1 s after hiding), and its numbers may
        // be off until it knows the room again: give it 8 s to bring the pins back by itself before pinning them anew.
        val roomLost = animals.size > 1 && animals.none { it.anchor.trackingState == TrackingState.TRACKING }
        // 0.9.18: with the room's two marks known, a lost room is found again by looking at both; the clock stops meanwhile
        if (mode == Mode.HUNT && marksHelp && roomLost && lastTrackOk && animals.any { it.pausedSince > 0L && now - it.pausedSince > 8_000 }) {
            findingSince = now; roomAsked = false; findingRoom = true; freshLook()
            Diary.note("the room was lost for 8 s: asking to look at both marks · clock stopped"); return
        }
        if (mode == Mode.HUNT && lastTrackOk) settle()
        if (lastTrackOk) for (an in animals) {
            val st = an.anchor.trackingState
            if (st == TrackingState.TRACKING) { an.pausedSince = 0L; continue }
            if (st == TrackingState.STOPPED) continue
            if (an.pausedSince == 0L) { an.pausedSince = now; an.waitLong = roomLost; continue }
            if (now - an.pausedSince > (if (roomLost || an.waitLong) 8_000 else 2_000)) {
                val fresh = runCatching { session?.createAnchor(an.anchor.pose) }.getOrNull() ?: continue
                an.anchor.detach(); an.anchor = fresh; an.pausedSince = 0L; an.waitLong = false
                Diary.note("re-pinned #${an.id} ${an.kind.label} at its last spot")
            }
        }
        if (mode == Mode.HUNT && now - lastPinNote > 5_000) {
            lastPinNote = now
            val bad = animals.filter { !it.found && it.anchor.trackingState != TrackingState.TRACKING }
            if (bad.isNotEmpty()) Diary.note("pins not tracking: " + bad.joinToString { "#${it.id} ${it.anchor.trackingState}" })
        }
        if (mode == Mode.HUNT && huntEndsAt > 0L && huntEndsAt - now <= 60_000L && !lastMinuteNoted) {
            lastMinuteNoted = true
            Diary.note("last minute: the ${animals.count { !it.found }} still hidden start to move")
        }
        if (mode != Mode.HUNT) lastMinuteNoted = false
        if (mode == Mode.DONE && lastModeSeen == Mode.HUNT) {
            // the places learn: the ones nobody found this round count as hard
            for (an in animals) if (an.missed) hiddenAt[an.id]?.let { it.missed++ }
            hiddenAt.clear()
            saveRoom("after the hunt")
            for (an in animals) {
                val p = an.anchor.pose
                val sp = toScreen(floatArrayOf(p.tx(), p.ty() + an.lift + an.widthM * an.kind.h / 2, p.tz()))
                val on = sp != null && sp[0] in 0f..w.toFloat() && sp[1] in 0f..h.toFloat()
                Diary.note("end #${an.id} ${an.kind.label}: pin ${an.anchor.trackingState} · %.1f m away · %s".format(
                    dist(p.tx() - eye.tx(), p.ty() - eye.ty(), p.tz() - eye.tz()), if (on) "on screen" else "off screen"))
                // what the hunter could have seen of it before it was found or the time ran out
                val pct = { n: Int -> if (an.depthLooks == 0) "no depth" else "${n * 100 / an.depthLooks}%" }
                Diary.note("sight #${an.id} ${an.kind.label} (${if (an.missed) "MISSED" else "found"}): on screen %.1f s, %.1f s of it within 4 m, closest %.1f m · depth hid it %s (old rule), %s (0.9.17 rule) · hidden whole %.1f s · a wall helped hide it %d times · biggest %.0f px long · room colour %.0f%%".format(
                    an.onScreenS, an.nearS, if (an.closestM > 90f) -1f else an.closestM, pct(an.hidOld), pct(an.hidNew), an.allHiddenS, an.wallLooks, an.biggestPx, (an.blendNow * 1.15f).coerceAtMost(1f) * 100f))
            }
        }
        lastModeSeen = mode
    }

    private fun hintCheck() {
        val now = SystemClock.uptimeMillis()
        val quiet = now - max(huntStartedAt + 15_000, lastFindAt)   // first hint after 45 s, then every 25 s with no find
        // at the end the dot always points to the nearest one you missed
        val show = if (mode == Mode.DONE) true else quiet > 30_000 && (quiet % 25_000) < 2_500
        val target = if (show) animals.filter { if (mode == Mode.DONE) it.missed else !it.found }.minByOrNull { an ->
            val p = an.anchor.pose; val e = viewM
            // distance from the view direction
            val vx = e[0] * p.tx() + e[4] * p.ty() + e[8] * p.tz() + e[12]
            val vy = e[1] * p.tx() + e[5] * p.ty() + e[9] * p.tz() + e[13]
            vx * vx + vy * vy
        } else null
        if (target == null) { if (hintShowing) { hintShowing = false; ui.hint(null) }; return }
        val p = target.anchor.pose; val e = viewM
        val vx = e[0] * p.tx() + e[4] * p.ty() + e[8] * p.tz() + e[12]
        val vy = e[1] * p.tx() + e[5] * p.ty() + e[9] * p.tz() + e[13]
        val vz = e[2] * p.tx() + e[6] * p.ty() + e[10] * p.tz() + e[14]
        // in front and on screen: no hint needed
        val sp = toScreen(floatArrayOf(p.tx(), p.ty(), p.tz()))
        if (vz < 0 && sp != null && sp[0] in 0f..w.toFloat() && sp[1] in 0f..h.toFloat()) { if (hintShowing) { hintShowing = false; ui.hint(null) }; return }
        if (!hintShowing) Diary.note((if (mode == Mode.DONE) "end: pointing to missed #" else "hint shown toward #") + target.id)
        hintShowing = true
        ui.hint(atan2(vy, vx))
    }

    // ------------------------------------------------------------------ helpers
    private fun drawCamera() {
        GLES20.glDisable(GLES20.GL_DEPTH_TEST); GLES20.glDepthMask(false)
        GLES20.glUseProgram(camProg)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0); GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, camTex)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(camProg, "s"), 0)
        val ap = GLES20.glGetAttribLocation(camProg, "p"); val at = GLES20.glGetAttribLocation(camProg, "t")
        quad.position(0); camUvBuf.position(0)
        GLES20.glVertexAttribPointer(ap, 2, GLES20.GL_FLOAT, false, 0, quad); GLES20.glEnableVertexAttribArray(ap)
        GLES20.glVertexAttribPointer(at, 2, GLES20.GL_FLOAT, false, 0, camUvBuf); GLES20.glEnableVertexAttribArray(at)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(ap); GLES20.glDisableVertexAttribArray(at)
        GLES20.glDepthMask(true)
    }

    private fun asset(name: String) = a.assets.open(name).bufferedReader().use { it.readText() }
    private fun dist(x: Float, y: Float, z: Float) = sqrt(x * x + y * y + z * z)
    private fun buf(f: FloatArray): FloatBuffer = ByteBuffer.allocateDirect(f.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(f); position(0) }
    private fun program(vs: String, fs: String): Int {
        fun sh(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type); GLES20.glShaderSource(s, src); GLES20.glCompileShader(s)
            val okv = IntArray(1); GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, okv, 0)
            if (okv[0] == 0) { val log = GLES20.glGetShaderInfoLog(s); Diary.note("shader error: $log"); shaderError = log }
            return s
        }
        return GLES20.glCreateProgram().also { GLES20.glAttachShader(it, sh(GLES20.GL_VERTEX_SHADER, vs)); GLES20.glAttachShader(it, sh(GLES20.GL_FRAGMENT_SHADER, fs)); GLES20.glLinkProgram(it) }
    }
}
