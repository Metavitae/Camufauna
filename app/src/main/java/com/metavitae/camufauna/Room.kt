package com.metavitae.camufauna

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * 0.9.18 (founder Dec 29: "yes please" to photographing two marks): the room's own numbers, so it is the same room next time.
 * Google AR starts every session, and sometimes a lost room, with new numbers. Two photographed marks on the walls give a frame
 * that belongs to the room itself: its origin is mark 1, its x axis points at mark 2, up is up (idea and rule from Marblation).
 * No Google AR classes here, so the sums are checked by RoomTest on every build.
 */
class RoomFrame(val x: Float, val y: Float, val z: Float, val yaw: Float) {
    private val c = cos(yaw); private val s = sin(yaw)
    fun turn(v: FloatArray) = floatArrayOf(v[0] * c + v[2] * s, v[1], -v[0] * s + v[2] * c)
    fun turnBack(v: FloatArray) = floatArrayOf(v[0] * c - v[2] * s, v[1], v[0] * s + v[2] * c)
    fun toWorld(p: FloatArray) = turn(p).let { floatArrayOf(it[0] + x, it[1] + y, it[2] + z) }
    fun toRoom(p: FloatArray) = turnBack(floatArrayOf(p[0] - x, p[1] - y, p[2] - z))

    companion object {
        /** the room's frame from its two marks (their centres) */
        fun of(a: FloatArray, b: FloatArray) = RoomFrame(a[0], a[1], a[2], atan2(-(b[2] - a[2]), b[0] - a[0]))
        fun apart(a: FloatArray, b: FloatArray) = hypot(b[0] - a[0], b[2] - a[2])
        /** the same two marks? their distance and height difference must be what they were (a look-alike picture elsewhere is refused) */
        fun same(apartThen: Float, riseThen: Float, a: FloatArray, b: FloatArray): Boolean {
            val room = 0.25f + 0.08f * apartThen
            return abs(apart(a, b) - apartThen) < room && abs((b[1] - a[1]) - riseThen) < room
        }
    }
}

/** A flat real surface (floor, table, wall): centre [o], the two directions along it [ax] [az], its normal [n], its outline (pairs along ax, az). */
class Surf(val o: FloatArray, val ax: FloatArray, val n: FloatArray, val az: FloatArray, val poly: FloatArray, val upright: Boolean) {
    /** is the point over this surface's outline? (measured along the normal, like Google AR's own check) */
    fun has(x: Float, y: Float, z: Float): Boolean {
        val dx = x - o[0]; val dy = y - o[1]; val dz = z - o[2]
        val u = dx * ax[0] + dy * ax[1] + dz * ax[2]; val v = dx * az[0] + dy * az[1] + dz * az[2]
        var inside = false; val k = poly.size / 2; var j = k - 1
        for (i in 0 until k) {
            val ui = poly[2 * i]; val vi = poly[2 * i + 1]; val uj = poly[2 * j]; val vj = poly[2 * j + 1]
            if ((vi > v) != (vj > v) && u < (uj - ui) * (v - vi) / (vj - vi) + ui) inside = !inside
            j = i
        }
        return inside
    }
    /** how far the point is from the surface's plane, on the side its normal points to */
    fun off(x: Float, y: Float, z: Float) = (x - o[0]) * n[0] + (y - o[1]) * n[1] + (z - o[2]) * n[2]
    fun area(): Float { var a = 0f; val k = poly.size / 2; var j = k - 1
        for (i in 0 until k) { a += poly[2 * j] * poly[2 * i + 1] - poly[2 * i] * poly[2 * j + 1]; j = i }; return abs(a) / 2 }
    fun toRoom(f: RoomFrame) = Surf(f.toRoom(o), f.turnBack(ax), f.turnBack(n), f.turnBack(az), poly, upright)
    fun toWorld(f: RoomFrame) = Surf(f.toWorld(o), f.turn(ax), f.turn(n), f.turn(az), poly, upright)
    fun raised(dy: Float) = Surf(floatArrayOf(o[0], o[1] + dy, o[2]), ax, n, az, poly, upright)
}

/**
 * 0.9.19 (founder Dec 29: "hide them behind furniture first"): from which spots of the room a hiding place was out of sight.
 * Each look = where the player stood (x, z) and whether something real stood in front of the place.
 */
class Looks(val list: ArrayList<FloatArray> = ArrayList()) {
    /** a look from within 0.5 m of an older one replaces it (furniture moves); the oldest goes when there are 16 */
    fun add(x: Float, z: Float, hidden: Boolean) {
        list.removeAll { hypot(it[0] - x, it[1] - z) < 0.5f }
        if (list.size >= 16) list.removeAt(0)
        list.add(floatArrayOf(x, z, if (hidden) 1f else 0f))
    }
    /** was it out of sight from about here? From the nearest look within 1 m; null = never looked from around here */
    fun hiddenFrom(x: Float, z: Float): Boolean? =
        list.minByOrNull { hypot(it[0] - x, it[1] - z) }?.takeIf { hypot(it[0] - x, it[1] - z) <= 1f }?.let { it[2] > 0.5f }
    /** the share of the room's standing places it is hidden from (0 = always in plain view) */
    fun share() = if (list.isEmpty()) 0f else list.count { it[2] > 0.5f } / list.size.toFloat()
}

/** Does a known surface (wall, table top, sofa seat) cut the line of sight from [e] to [p]? The last 10 cm do not count: that is what it stands on. */
fun sightCut(surfs: List<Surf>, e: FloatArray, p: FloatArray): Boolean {
    val len = hypot(hypot(p[0] - e[0], p[1] - e[1]), p[2] - e[2])
    return surfs.any { s ->
        val a = s.off(e[0], e[1], e[2]); val b = s.off(p[0], p[1], p[2])
        if (a * b >= 0f) return@any false
        val t = a / (a - b)
        (1f - t) * len > 0.1f && s.has(e[0] + (p[0] - e[0]) * t, e[1] + (p[1] - e[1]) * t, e[2] + (p[2] - e[2]) * t)
    }
}

/** A hiding place as it is written down: where, and what the games taught about it. */
class SavedSpot(val p: FloatArray, val kind: String, val from: List<Int>, val found: Int, val missed: Int, val secs: Float, val looks: List<FloatArray> = emptyList())

/** Everything the game knows about a room, in the room's own numbers. */
class SavedRoom(val width1: Float, val width2: Float, val apart: Float, val rise: Float,
                val corners: List<FloatArray>, val spots: List<SavedSpot>, val surfs: List<Surf>) {
    fun toJson(): String = JSONObject().apply {
        put("v", 1); put("w1", num(width1)); put("w2", num(width2)); put("apart", num(apart)); put("rise", num(rise))
        put("corners", JSONArray().also { a -> corners.forEach { a.put(arr(it)) } })
        put("spots", JSONArray().also { a -> spots.forEach { s -> a.put(JSONObject().put("p", arr(s.p)).put("k", s.kind)
            .put("from", JSONArray().also { f -> s.from.forEach { f.put(it) } }).put("f", s.found).put("m", s.missed).put("s", num(s.secs))
            .put("l", JSONArray().also { l -> s.looks.forEach { l.put(arr(it)) } })) } })
        put("surfs", JSONArray().also { a -> surfs.forEach { s -> a.put(JSONObject().put("o", arr(s.o)).put("x", arr(s.ax)).put("n", arr(s.n))
            .put("z", arr(s.az)).put("poly", arr(s.poly)).put("up", s.upright)) } })
    }.toString()

    companion object {
        private fun num(f: Float) = Math.round(f * 10000.0) / 10000.0
        private fun arr(f: FloatArray) = JSONArray().also { a -> f.forEach { a.put(num(it)) } }
        private fun floats(a: JSONArray) = FloatArray(a.length()) { a.getDouble(it).toFloat() }
        private fun <T> list(a: JSONArray, f: (Int) -> T) = List(a.length()) { f(it) }
        fun fromJson(t: String): SavedRoom {
            val j = JSONObject(t); require(j.getInt("v") == 1)
            fun g(k: String) = j.getDouble(k).toFloat()
            return SavedRoom(g("w1"), g("w2"), g("apart"), g("rise"),
                j.getJSONArray("corners").let { a -> list(a) { floats(a.getJSONArray(it)) } },
                j.getJSONArray("spots").let { a -> list(a) { i -> val s = a.getJSONObject(i)
                    SavedSpot(floats(s.getJSONArray("p")), s.getString("k"), s.getJSONArray("from").let { f -> list(f) { f.getInt(it) } }, s.getInt("f"), s.getInt("m"), s.getDouble("s").toFloat(),
                        s.optJSONArray("l")?.let { l -> list(l) { floats(l.getJSONArray(it)) } } ?: emptyList()) } },
                j.getJSONArray("surfs").let { a -> list(a) { i -> val s = a.getJSONObject(i)
                    Surf(floats(s.getJSONArray("o")), floats(s.getJSONArray("x")), floats(s.getJSONArray("n")), floats(s.getJSONArray("z")), floats(s.getJSONArray("poly")), s.getBoolean("up")) } })
        }
    }
}
