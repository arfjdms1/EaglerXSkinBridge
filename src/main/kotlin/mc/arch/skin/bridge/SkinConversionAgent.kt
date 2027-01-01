package mc.arch.skin.bridge

import com.google.gson.Gson
import com.google.gson.JsonObject
import mc.arch.skin.bridge.cache.CacheKey
import mc.arch.skin.bridge.cache.CacheProvider
import mc.arch.skin.bridge.cache.CachedSkin
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.*
import java.util.concurrent.CompletableFuture
import javax.imageio.ImageIO

class SkinConversionAgent(
    private val config: SkinConversionConfig,
    private val cacheProvider: CacheProvider,
    private val httpClient: OkHttpClient = OkHttpClient.Builder().readTimeout(60, java.util.concurrent.TimeUnit.SECONDS).build(),
    private val gson: Gson = Gson()
)
{
    fun convertAndUploadToMineSkin(
        base64Data: String,
        variant: String = "classic",
        visibility: String = "public",
        width: Int = config.defaultWidth,
        height: Int = config.defaultHeight,
        cape: Cape? = null
    ): CompletableFuture<SkinUploadResult>
    {
        return CompletableFuture.supplyAsync {
            try
            {
                val pngHash = generateSkinHash("${width}x$height:$base64Data")
                val hash = generateSkinHash("$pngHash:$variant:$visibility")
                val png by lazy { getOrCreatePng(pngHash, base64Data, width, height) }
                if (cape != null) {
                    withCape(hash, cape) {
                        uploadToMineSkin(hash, requireNotNull(png), variant, visibility, cape)
                    }?.let { return@supplyAsync it }
                }
                getCachedSkinResponse(hash)?.let { cachedSkin ->
                    return@supplyAsync SkinUploadResult(
                        textureValue = cachedSkin.skinValue,
                        textureSignature = cachedSkin.skinSignature,
                        skinUuid = hash,
                        error = null
                    )
                }

                val pngData = png
                    ?: throw RuntimeException("Failed to convert ABGR8 to PNG")

                val uploadResult = uploadToMineSkin(hash, pngData, variant, visibility)

                if (config.cacheEnabled && uploadResult.error == null)
                {
                    cacheSkinResponse(
                        skinHash = hash,
                        textureValue = uploadResult.textureValue ?: error("Missing texture value"),
                        textureSignature = uploadResult.textureSignature ?: error("Missing texture signature")
                    )
                }

                uploadResult
            } catch (exception: Exception)
            {
                println("Error during MineSkin upload: ${exception.message}")
                exception.printStackTrace()

                SkinUploadResult(
                    textureValue = null,
                    textureSignature = null,
                    skinUuid = null,
                    error = exception.message ?: "Unknown error"
                )
            }
        }
    }

    fun preloadSignedPresets() {
        try {
            val resourceStream = javaClass.getResourceAsStream("/signed_presets.json")
            if (resourceStream != null) {
                val jsonString = String(resourceStream.readBytes(), Charsets.UTF_8)
                val jsonObject = gson.fromJson(jsonString, JsonObject::class.java)
                
                jsonObject.entrySet().forEach { (id, element) ->
                    val presetObj = element.asJsonObject
                    val value = presetObj.get("value")?.asString
                    val sig = presetObj.get("signature")?.asString
                    
                    if (!value.isNullOrBlank() && !sig.isNullOrBlank()) {
                        val hash = "preset_$id"
                        cacheSkinResponse(hash, value, sig, null)
                    }
                }
            }
        } catch (e: Exception) {
            println("Failed to preload signed presets: ${e.message}")
            e.printStackTrace()
        }
    }

    fun uploadPresetToMineSkin(
        presetId: Int,
        variant: String = "classic",
        visibility: String = "public",
        cape: Cape? = null
    ): CompletableFuture<SkinUploadResult> {
        return CompletableFuture.supplyAsync {
            try {
                if (presetId < 0 || presetId > 23) {
                    return@supplyAsync SkinUploadResult(null, null, null, "Preset skin ID $presetId not supported via MineSkin")
                }
                val hash = "preset_$presetId"
                getCachedSkinResponse(hash)?.let { cachedSkin ->
                    if (cape != null) {
                        withCape("$hash:$visibility", cape) {
                            uploadPresetWithCape(cachedSkin, visibility, cape)
                        }?.let { return@supplyAsync it }
                    }
                    return@supplyAsync SkinUploadResult(
                        textureValue = cachedSkin.skinValue,
                        textureSignature = cachedSkin.skinSignature,
                        skinUuid = hash,
                        error = null
                    )
                }

                val resourceStream = javaClass.getResourceAsStream("/presets/$presetId.png")
                if (resourceStream == null) {
                    return@supplyAsync SkinUploadResult(null, null, null, "Preset PNG not found in resources")
                }

                val pngData = resourceStream.readBytes()
                val uploadResult = uploadToMineSkin(hash, pngData, variant, visibility)

                if (config.cacheEnabled && uploadResult.error == null) {
                    cacheSkinResponse(
                        skinHash = hash,
                        textureValue = uploadResult.textureValue ?: error("Missing texture value"),
                        textureSignature = uploadResult.textureSignature ?: error("Missing texture signature"),
                        ttlMinutes = null // permanent cache for presets
                    )
                }

                uploadResult
            } catch (exception: Exception) {
                println("Error during MineSkin preset upload: ${exception.message}")
                exception.printStackTrace()

                SkinUploadResult(
                    textureValue = null,
                    textureSignature = null,
                    skinUuid = null,
                    error = exception.message ?: "Unknown error"
                )
            }
        }
    }

    private fun getOrCreatePng(hash: String, base64Data: String, width: Int, height: Int): ByteArray?
    {
        if (config.cacheEnabled)
        {
            cacheProvider.get(CacheKey.PNG, hash)?.let {
                return it
            }
        }

        val pngData = convertABGR8ToPNGBytes(base64Data, width, height)
        if (pngData != null && config.cacheEnabled)
        {
            cacheProvider.put(CacheKey.PNG, hash, pngData, config.pngCacheTtlMinutes)
        }
        return pngData
    }

    private fun uploadPresetWithCape(preset: CachedSkin, visibility: String, cape: Cape): SkinUploadResult {
        val decoded = Base64.getDecoder().decode(preset.skinValue).decodeToString()
        val skin = gson.fromJson(decoded, JsonObject::class.java)
            .getAsJsonObject("textures").getAsJsonObject("SKIN")
        val options = mapOf(
            "url" to skin.get("url").asString,
            "variant" to (skin.getAsJsonObject("metadata")?.get("model")?.asString ?: "classic"),
            "visibility" to visibility,
            "cape" to cape.uuid
        )
        return sendRequest("v2/generate", gson.toJson(options).toRequestBody("application/json".toMediaType()))
    }

    private fun withCape(base: String, cape: Cape, upload: () -> SkinUploadResult): SkinUploadResult? {
        val key = generateSkinHash("$base:${cape.uuid}")
        getCachedSkinResponse(key)?.let {
            return SkinUploadResult(it.skinValue, it.skinSignature, key, null)
        }
        val result = try {
            upload()
        } catch (e: Exception) {
            println("Cape generation failed: ${e.message}")
            return null
        }
        if (result.error != null || result.textureValue == null || result.textureSignature == null) {
            println("Cape generation failed: ${result.error}")
            return null
        }
        if (config.cacheEnabled) cacheSkinResponse(key, result.textureValue, result.textureSignature)
        return result.copy(skinUuid = key)
    }

    private fun uploadToMineSkin(hash: String, pngData: ByteArray, variant: String, visibility: String, cape: Cape? = null): SkinUploadResult
    {
        val multipartBody = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart(
                "file",
                "skin.png",
                pngData.toRequestBody("image/png".toMediaType())
            )
            .addFormDataPart("name", "archmc-${hash.take(7)}")
            .addFormDataPart("visibility", visibility)
            .addFormDataPart("variant", variant)
            .apply { if (cape != null) addFormDataPart("cape", cape.uuid) }
            .build()
        return sendRequest(if (cape == null) "generate/upload" else "v2/generate", multipartBody)
    }

    private fun sendRequest(path: String, body: RequestBody): SkinUploadResult {
        val requestBuilder = Request.Builder()
            .url("https://api.mineskin.org/$path")
            .post(body)
            .header("Accept", "application/json")
            .header("User-Agent", config.userAgent)

        if (config.mineSkinApiKey.isNotBlank())
        {
            requestBuilder.header("Authorization", "Bearer ${config.mineSkinApiKey}")
        }

        httpClient.newCall(requestBuilder.build()).execute().use { response ->
            val bodyString = response.body?.string().orEmpty()
            val bodyJson = bodyString
                .takeIf { it.isNotBlank() }
                ?.let { gson.fromJson(it, JsonObject::class.java) }

            if (!response.isSuccessful)
            {
                val errorMessage = parseError(bodyJson)
                    ?: "MineSkin upload failed with HTTP ${response.code}"
                return SkinUploadResult(
                    textureValue = null,
                    textureSignature = null,
                    skinUuid = null,
                    error = errorMessage,
                    responseBody = bodyJson
                )
            }

            return parseSuccessfulResponse(bodyJson)
        }
    }

    private fun parseSuccessfulResponse(bodyJson: JsonObject?): SkinUploadResult
    {
        if (bodyJson == null)
        {
            return SkinUploadResult(
                textureValue = null,
                textureSignature = null,
                skinUuid = null,
                error = "MineSkin returned an empty response body"
            )
        }

        val textureValue = extractString(bodyJson, "data", "texture", "value")
            ?: extractString(bodyJson, "skin", "texture", "data", "value")
        val textureSignature = extractString(bodyJson, "data", "texture", "signature")
            ?: extractString(bodyJson, "skin", "texture", "data", "signature")
        val skinUuid = extractString(bodyJson, "uuid")
            ?: extractString(bodyJson, "data", "uuid")
            ?: extractString(bodyJson, "skin", "uuid")

        val error = if (textureValue.isNullOrBlank() || textureSignature.isNullOrBlank())
        {
            parseError(bodyJson) ?: "MineSkin response did not contain texture data"
        } else
        {
            null
        }

        return SkinUploadResult(
            textureValue = textureValue,
            textureSignature = textureSignature,
            skinUuid = skinUuid,
            error = error,
            responseBody = bodyJson
        )
    }

    private fun parseError(bodyJson: JsonObject?): String?
    {
        if (bodyJson == null)
        {
            return null
        }

        val errorObject = bodyJson.getAsJsonObject("error")
        if (errorObject != null)
        {
            val code = errorObject.get("code")?.takeIf { !it.isJsonNull }?.asString
            val message = errorObject.get("message")?.takeIf { !it.isJsonNull }?.asString
            return listOfNotNull(code, message).joinToString(": ").ifBlank { null }
        }

        return bodyJson.get("error")?.takeIf { !it.isJsonNull }?.asString
            ?: bodyJson.get("message")?.takeIf { !it.isJsonNull }?.asString
    }

    private fun extractString(root: JsonObject, vararg path: String): String?
    {
        var current = root
        for ((index, segment) in path.withIndex())
        {
            val value = current.get(segment) ?: return null
            if (index == path.lastIndex)
            {
                return if (value.isJsonNull) null else value.asString
            }

            if (!value.isJsonObject)
            {
                return null
            }

            current = value.asJsonObject
        }

        return null
    }

    private fun cacheSkinResponse(skinHash: String, textureValue: String, textureSignature: String, ttlMinutes: Long? = config.skinCacheTtlMinutes)
    {
        val jsonData = gson.toJson(
            CachedSkin(
                textureValue,
                textureSignature
            )
        )
        cacheProvider.put(CacheKey.SKIN, skinHash, jsonData.toByteArray(Charsets.UTF_8), ttlMinutes)
    }

    fun getCachedSkinResponse(skinHash: String): CachedSkin?
    {
        val cachedData = cacheProvider.get(CacheKey.SKIN, skinHash) ?: return null

        val jsonData = String(cachedData, Charsets.UTF_8)
        return gson.fromJson(jsonData, CachedSkin::class.java)
    }

    fun generateSkinHash(base64Data: String): String
    {
        val md = MessageDigest.getInstance("SHA-256")
        val hashBytes = md.digest(base64Data.toByteArray(Charsets.UTF_8))
        return  hashBytes.joinToString("") { "%02x".format(it) }
    }

    fun convertABGR8ToPNGBytes(
        base64Data: String,
        width: Int = config.defaultWidth,
        height: Int = config.defaultHeight
    ): ByteArray?
    {
        return generatePNGBytes(base64Data, width, height)
    }

    private fun generatePNGBytes(base64Data: String, width: Int, height: Int): ByteArray?
    {
        val decodedBytes = Base64.getDecoder().decode(base64Data)

        val expectedSize = width * height * 4
        if (decodedBytes.size != expectedSize)
        {
            println("expected $expectedSize bytes, got ${decodedBytes.size} bytes")
        }

        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        var byteIndex = 0
        for (y in 0 until height)
        {
            for (x in 0 until width)
            {
                if (byteIndex + 3 < decodedBytes.size)
                {
                    // ABGR8 format: Alpha, Blue, Green, Red (each 8 bits)
                    val a = decodedBytes[byteIndex].toInt() and 0xFF
                    val b = decodedBytes[byteIndex + 1].toInt() and 0xFF
                    val g = decodedBytes[byteIndex + 2].toInt() and 0xFF
                    val r = decodedBytes[byteIndex + 3].toInt() and 0xFF

                    // Convert to ARGB format for BufferedImage
                    val argb = (a shl 24) or (r shl 16) or (g shl 8) or b

                    image.setRGB(x, y, argb)
                    byteIndex += 4
                }
            }
        }

        // Convert to PNG bytes
        val outputStream = ByteArrayOutputStream()
        ImageIO.write(image, "PNG", outputStream)
        return outputStream.toByteArray()
    }

    fun close()
    {
        httpClient.dispatcher.executorService.shutdown()
        httpClient.connectionPool.evictAll()
        cacheProvider.close()
    }
}
