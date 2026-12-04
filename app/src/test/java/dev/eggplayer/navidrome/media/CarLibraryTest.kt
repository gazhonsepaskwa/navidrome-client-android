package dev.eggplayer.navidrome.media

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class CarLibraryTest {
    @Test
    fun `large album pages are contiguous and use bounded requests`() = runBlocking {
        val catalog = (0 until 1_800).toList()
        val requests = mutableListOf<Pair<Int, Int>>()
        val load: suspend (Int, Int) -> List<Int> = { offset, size ->
            requests.add(offset to size)
            catalog.drop(offset).take(size)
        }

        assertEquals(catalog.take(750), loadCarAlbumPage(0, 750, load))
        assertEquals(catalog.subList(750, 1_500), loadCarAlbumPage(750, 750, load))
        assertEquals(catalog.drop(1_500), loadCarAlbumPage(1_500, 750, load))
        assertEquals(
            listOf(0 to 500, 500 to 250, 750 to 500, 1_250 to 250, 1_500 to 500),
            requests,
        )
    }

    @Test
    fun `offset beyond the server range returns an empty page`() = runBlocking {
        val items = loadCarAlbumPage<Int>(Int.MAX_VALUE.toLong() + 1, 500) { _, _ ->
            error("Offset cannot be represented in a Subsonic request")
        }

        assertEquals(emptyList<Int>(), items)
    }
}
