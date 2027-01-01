package mc.arch.skin.bridge

import mc.arch.skin.bridge.cache.CacheKey.PNG
import mc.arch.skin.bridge.cache.CacheKey.SKIN
import mc.arch.skin.bridge.cache.JdbcCacheProvider
import org.junit.Assume.assumeNotNull
import java.nio.file.Files
import java.time.Clock
import java.time.Duration
import kotlin.test.*

class JdbcCacheProviderTest {
    @Test
    fun sqlite() {
        val file = Files.createTempFile("bridge", ".db")
        try {
            checkCache("jdbc:sqlite:$file")
        } finally {
            Files.deleteIfExists(file)
        }
    }

    @Test
    fun mysql() {
        val url = System.getenv("MYSQL_TEST_URL")
        assumeNotNull(url)
        checkCache(url, System.getenv("MYSQL_TEST_USER"), System.getenv("MYSQL_TEST_PASSWORD"))
    }

    private fun checkCache(url: String, user: String = "", password: String = "") {
        val start = Clock.systemUTC()
        val later = Clock.offset(start, Duration.ofMinutes(2))
        val bytes = byteArrayOf(0, -1, 7)
        val cache = JdbcCacheProvider(url, user, password, start)
        try {
            cache.put(SKIN, "same", bytes, null)
            cache.put(PNG, "same", bytes, 1)
            cache.put(SKIN, "other", bytes, 10)
            assertContentEquals(bytes, cache.get(PNG, "same"))
        } finally {
            cache.close()
        }
        val reopened = JdbcCacheProvider(url, user, password, later)
        try {
            assertNull(reopened.get(PNG, "same"))
            assertContentEquals(bytes, reopened.get(SKIN, "same"))
            assertTrue(reopened.exists(SKIN, "other"))
            reopened.put(SKIN, "other", byteArrayOf(42), null)
            assertContentEquals(byteArrayOf(42), reopened.get(SKIN, "other"))
            assertTrue(reopened.delete(SKIN, "other"))
            assertFalse(reopened.exists(SKIN, "other"))
            reopened.put(PNG, "expired", bytes, 0)
            assertFalse(reopened.exists(PNG, "expired"))
            assertEquals(1, reopened.purgeExpired())
            reopened.clear()
            assertFalse(reopened.exists(SKIN, "same"))
        } finally {
            reopened.close()
        }
    }
}
