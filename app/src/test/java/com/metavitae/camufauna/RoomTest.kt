package com.metavitae.camufauna

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

/** The room's own numbers must give back the same real places after Google AR starts over with other numbers. */
class RoomTest {
    /** the same real point as seen by a second Google AR session: turned by [t] and moved */
    private fun again(p: FloatArray, t: Float = 2.1f) = floatArrayOf(
        p[0] * cos(t) + p[2] * sin(t) + 3f, p[1] - 0.4f, -p[0] * sin(t) + p[2] * cos(t) - 1.5f)
    private fun near(a: FloatArray, b: FloatArray) { for (i in a.indices) assertEquals(a[i], b[i], 0.002f) }

    private val m1 = floatArrayOf(0.2f, 0.1f, -3f); private val m2 = floatArrayOf(1.9f, 0.3f, 0.8f)

    @Test fun placesComeBackAfterANewStart() {
        val then = RoomFrame.of(m1, m2); val now = RoomFrame.of(again(m1), again(m2))
        for (p in listOf(floatArrayOf(0f, -1.3f, 0f), floatArrayOf(1f, -0.6f, -2f), floatArrayOf(-4f, 0.7f, 5f))) {
            near(p, then.toWorld(then.toRoom(p)))
            near(again(p), now.toWorld(then.toRoom(p)))
        }
    }

    @Test fun surfacesTurnWithTheRoomAndSurviveTheFile() {
        val table = Surf(floatArrayOf(1f, -0.6f, -2f), floatArrayOf(1f, 0f, 0f), floatArrayOf(0f, 1f, 0f), floatArrayOf(0f, 0f, 1f),
            floatArrayOf(-0.6f, -0.3f, 0.6f, -0.3f, 0.6f, 0.3f, -0.6f, 0.3f), false)
        assertEquals(0.72f, table.area(), 0.001f)
        val then = RoomFrame.of(m1, m2)
        val file = SavedRoom(0.4f, 0.5f, RoomFrame.apart(m1, m2), m2[1] - m1[1], listOf(floatArrayOf(0f, 0f, 0f)),
            listOf(SavedSpot(then.toRoom(table.o), "floor/table", listOf(0, 2), 3, 1, 44f)), listOf(table.toRoom(then))).toJson()
        val back = SavedRoom.fromJson(file); val t2 = back.surfs[0].toWorld(RoomFrame.of(again(m1), again(m2)))
        for ((p, inside) in listOf(floatArrayOf(1.5f, -0.6f, -2.2f) to true, floatArrayOf(1.7f, -0.6f, -2f) to false, floatArrayOf(1f, -0.6f, -1.6f) to false)) {
            assertEquals(inside, table.has(p[0], p[1], p[2])); val q = again(p); assertEquals(inside, t2.has(q[0], q[1], q[2]))
            assertEquals(0f, t2.off(q[0], q[1], q[2]), 0.003f)
        }
        val s = back.spots[0]; assertEquals(listOf(0, 2), s.from); assertEquals(3, s.found); assertEquals(1, s.missed); assertEquals(44f, s.secs, 0.01f)
        assertEquals(1, back.corners.size)
    }

    @Test fun placesBehindFurnitureAreKnown() {
        fun flat(o: FloatArray, w: Float, d: Float) = Surf(o, floatArrayOf(1f, 0f, 0f), floatArrayOf(0f, 1f, 0f), floatArrayOf(0f, 0f, 1f), floatArrayOf(-w, -d, w, -d, w, d, -w, d), false)
        val room = listOf(flat(floatArrayOf(0f, 0f, 0f), 4f, 4f), flat(floatArrayOf(0f, 0.7f, -2f), 0.6f, 0.4f))   // floor and a table
        val eye = floatArrayOf(0f, 1.5f, 0f)
        assertTrue(sightCut(room, eye, floatArrayOf(0f, 0.12f, -2.9f)))      // on the floor past the table
        assertFalse(sightCut(room, eye, floatArrayOf(0f, 0.12f, -1f)))       // on the open floor
        assertFalse(sightCut(room, eye, floatArrayOf(0f, 0.82f, -2f)))       // on top of the table
        val l = Looks(); l.add(0f, 0f, true); l.add(2f, 0f, false)
        assertEquals(true, l.hiddenFrom(0.3f, 0f)); assertEquals(false, l.hiddenFrom(1.8f, 0f)); assertEquals(null, l.hiddenFrom(5f, 5f)); assertEquals(0.5f, l.share(), 0.001f)
        l.add(0.2f, 0f, false); assertEquals(false, l.hiddenFrom(0f, 0f)); assertEquals(2, l.list.size)
    }

    @Test fun otherPicturesAreRefused() {
        val d = RoomFrame.apart(m1, m2); val r = m2[1] - m1[1]
        assertTrue(RoomFrame.same(d, r, again(m1), again(m2)))
        assertFalse(RoomFrame.same(d, r, again(m1), again(floatArrayOf(1.9f, 0.3f, 2.8f))))
        assertFalse(RoomFrame.same(d, r, again(m1), again(floatArrayOf(1.9f, 1.4f, 0.8f))))
    }
}
