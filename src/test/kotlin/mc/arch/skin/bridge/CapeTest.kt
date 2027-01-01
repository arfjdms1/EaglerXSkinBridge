package mc.arch.skin.bridge

import com.google.gson.JsonParser
import mc.arch.skin.bridge.cache.JdbcCacheProvider
import mc.arch.skin.bridge.cache.MemoryCacheProvider
import java.nio.file.Files
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import java.util.Base64
import kotlin.test.*

class CapeTest {
    private val server = MockWebServer()
    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        chain.proceed(request.newBuilder().url(server.url(request.url.encodedPath)).build())
    }.build()
    private val agent = SkinConversionAgent(SkinConversionConfig(), MemoryCacheProvider(), client)
    private val pixels = Base64.getEncoder().encodeToString(ByteArray(64 * 64 * 4))

    @AfterTest
    fun close() {
        agent.close()
        server.shutdown()
    }

    private fun respond(value: String) {
        server.enqueue(MockResponse().setBody(
            """{"skin":{"texture":{"data":{"value":"$value","signature":"sig"}}}}"""
        ))
    }

    @Test(timeout = 10000)
    fun signedCapeSurvivesRestart() {
        val directory = Files.createTempDirectory("skinbridge")
        val file = directory.resolve("cache.db")
        val config = SkinConversionConfig.fromFile(directory)
        assertEquals("memory", config.cacheBackend)
        assertFalse(config.syncCapes)
        respond("cached")
        try {
            repeat(2) {
                val cache = JdbcCacheProvider("jdbc:sqlite:$file")
                try {
                    val bridge = SkinConversionAgent(config, cache, client)
                    val result = bridge.convertAndUploadToMineSkin(pixels, cape = Cape.VANILLA).join()
                    assertEquals("cached", result.textureValue)
                    assertEquals("sig", result.textureSignature)
                } finally {
                    cache.close()
                }
            }
            assertEquals(1, server.requestCount)
        } finally {
            Files.deleteIfExists(file)
            Files.deleteIfExists(directory.resolve("config.toml"))
            Files.delete(directory)
        }
    }

    @Test
    fun supportedPresets() {
        assertEquals(Cape.TIKTOK, Cape.fromPreset("TIKTOK"))
        assertNull(Cape.fromPreset("NO_CAPE"))
        assertNull(Cape.fromPreset("MINECON_2012"))
    }

    @Test(timeout = 10000)
    fun customSkinSeparatesCapesAndModels() {
        listOf("vanilla", "cherry", "slim", "plain").forEach(::respond)
        fun upload(cape: Cape?, model: String = "classic") =
            agent.convertAndUploadToMineSkin(pixels, model, cape = cape).join().textureValue

        assertEquals("vanilla", upload(Cape.VANILLA))
        val request = server.takeRequest()
        assertEquals("/v2/generate", request.path)
        val body = request.body.readUtf8()
        assertContains(body, "name=\"cape\"")
        assertContains(body, Cape.VANILLA.uuid)
        assertEquals("cherry", upload(Cape.CHERRY_BLOSSOM))
        assertEquals("slim", upload(Cape.VANILLA, "slim"))
        assertEquals("plain", upload(null))
        assertEquals("vanilla", upload(Cape.VANILLA))
        assertEquals(4, server.requestCount)
    }

    @Test(timeout = 10000)
    fun presetKeepsItsOriginalTextureWhenCapeIsDenied() {
        agent.preloadSignedPresets()
        val original = agent.uploadPresetToMineSkin(0).join()
        assertNotNull(original.textureValue)
        server.enqueue(MockResponse().setResponseCode(403))
        respond("withCape")
        fun withCape() = agent.uploadPresetToMineSkin(0, cape = Cape.PURPLE_HEART).join()
        assertEquals(original, withCape())
        val request = server.takeRequest()
        val body = JsonParser.parseString(request.body.readUtf8()).asJsonObject
        assertEquals(Cape.PURPLE_HEART.uuid, body["cape"].asString)
        assertContains(body["url"].asString, "textures.minecraft.net/texture/")
        assertEquals("slim", body["variant"].asString)
        assertEquals("withCape", withCape().textureValue)
        assertEquals("withCape", withCape().textureValue)
        assertEquals(original, agent.uploadPresetToMineSkin(0).join())
        assertEquals(2, server.requestCount)
    }
}
