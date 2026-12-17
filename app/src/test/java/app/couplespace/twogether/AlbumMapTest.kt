package app.couplespace.twogether

import androidx.compose.ui.unit.IntRect
import org.junit.Assert.*
import org.junit.Test

class AlbumMapTest {
    @Test fun photoSyncNeverFetchesAlbumOriginals() {
        listOf("IMG.jpg", "tiny.PNG", "IMG_001.heic", "img.avif", "unknown").forEach {
            assertFalse(prefetchMedia("album", it))
        }
        assertFalse(prefetchMedia("messages", "img.jpg"))
        assertFalse(prefetchMedia("album", "old.MOV"))
        assertFalse(prefetchMedia("journals", "private.jpg"))
        assertFalse(prefetchMedia("checklist","travel.mp4"))
        assertTrue(prefetchMedia("portraits", "avatar.jpg"))
        assertEquals("480x480f", AlbumSize.TILE.thumb)
        assertEquals("1280x1280f", AlbumSize.PREVIEW.thumb)
        assertNull(AlbumSize.ORIGINAL.thumb)
    }

    @Test fun overviewIncludesBothAvatarsOutsideTheAlbum() {
        val photo = GeoPoint(30.0, 114.0)
        val mine = GeoPoint(29.0, 112.0)
        val peer = GeoPoint(31.0, 121.0)
        assertEquals(listOf(photo, mine, peer), mapOverview(listOf(photo), listOf(mine, peer)))
    }

    @Test fun overviewKeepsAllDistinctPlacesAndAvailableAvatars() {
        val left = GeoPoint(30.0, 114.0)
        val right = GeoPoint(30.0, 121.0)
        val north = GeoPoint(31.0, 117.0)
        val peer = GeoPoint(40.0, 110.0)
        assertEquals(listOf(left, right, north, peer), mapOverview(listOf(left, right, north, right), listOf(peer)))
        assertEquals(listOf(left), mapOverview(listOf(left), listOf(left)))
        assertEquals(listOf(left), mapOverview(listOf(left), emptyList()))
        assertEquals(listOf(peer), mapOverview(emptyList(), listOf(peer, peer)))
        assertTrue(mapOverview(emptyList(), emptyList()).isEmpty())
    }

    @Test fun nearbyAvatarsStayInsideBothEdgesAndDoNotOverlap() {
        val width = 320
        val size = 48
        for ((mine, peer) in listOf(38 to 38, 282 to 282, 170 to 150, 150 to 170)) {
            val (dx, otherDx) = nearbyAvatarShifts(mine, peer, width, size, margin = 8)
            val left = mine + dx - size / 2
            val otherLeft = peer + otherDx - size / 2
            assertTrue("left edge: $left, $otherLeft", minOf(left, otherLeft) >= 8)
            assertTrue("right edge: $left, $otherLeft", maxOf(left, otherLeft) + size <= width - 8)
            assertTrue(kotlin.math.abs(left - otherLeft) >= size)
            assertEquals(mine <= peer, left < otherLeft)
        }
    }

    @Test fun bothAvatarsClearThePhotoAtTheSamePosition() {
        val viewport = IntRect(75, 841, 1005, 1357)
        val photo = IntRect(449, 903, 629, 1098)
        val mine = IntRect(395, 1026, 539, 1170)
        val peer = IntRect(539, 1026, 683, 1170)
        val first = placeAvatar(mine, listOf(photo, peer), viewport)
        val second = placeAvatar(peer, listOf(photo, first), viewport)
        assertEquals(photo.bottom, first.top)
        assertEquals(photo.bottom, second.top)
        assertEquals(first.right, second.left)
    }

    @Test fun bottomEdgeAvatarMovesBesideThePhotoWithoutLeavingTheMap() {
        val viewport = IntRect(8, 8, 312, 180)
        val photo = IntRect(55, 90, 115, 155)
        val avatar = IntRect(61, 131, 109, 179)
        val placed = placeAvatar(avatar, listOf(photo), viewport)
        assertEquals(photo.right, placed.left)
        assertEquals(avatar.top, placed.top)
        assertEquals(placed, placeAvatar(placed, listOf(photo), viewport))
    }

    @Test fun mapDistancesUseMetresAndWrapAcrossDateLine() {
        val start = GeoPoint(0.0, 179.99)
        assertEquals(0.0, start.distanceTo(start), 0.01)
        assertEquals(2224.0, start.distanceTo(GeoPoint(0.0, -179.99)), 1.0)
        assertEquals(111195.0, GeoPoint(0.0, 0.0).distanceTo(GeoPoint(1.0, 0.0)), 1.0)
    }
}
