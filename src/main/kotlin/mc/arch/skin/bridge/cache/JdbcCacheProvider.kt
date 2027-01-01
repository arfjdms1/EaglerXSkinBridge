package mc.arch.skin.bridge.cache

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import java.sql.PreparedStatement
import java.sql.Types
import java.time.Clock
import java.util.concurrent.TimeUnit

class JdbcCacheProvider(
    url: String,
    user: String = "",
    password: String = "",
    private val clock: Clock = Clock.systemUTC()
) : CacheProvider {
    private val sqlite = url.startsWith("jdbc:sqlite:")
    private val pool = HikariDataSource(HikariConfig().apply {
        require(sqlite || url.startsWith("jdbc:mysql:"))
        driverClassName = if (sqlite) "org.sqlite.JDBC" else "com.mysql.cj.jdbc.Driver"
        jdbcUrl = url
        maximumPoolSize = if (sqlite) 1 else 4
        if (!sqlite) {
            username = user
            this.password = password
        }
    })

    init {
        try {
            query("""
                CREATE TABLE IF NOT EXISTS eagler_skin_cache (
                    cache_key VARBINARY(255) PRIMARY KEY,
                    payload BLOB NOT NULL,
                    expires_at BIGINT
                )
            """.trimIndent()) { executeUpdate() }
            purgeExpired()
        } catch (e: Exception) {
            pool.close()
            throw e
        }
    }

    private fun <T> query(sql: String, block: PreparedStatement.() -> T): T =
        pool.connection.use { it.prepareStatement(sql).use(block) }

    fun purgeExpired() = query("DELETE FROM eagler_skin_cache WHERE expires_at <= ?") {
        setLong(1, clock.millis())
        executeUpdate()
    }

    override fun put(key: CacheKey, id: String, value: ByteArray, ttlMinutes: Long?): Boolean =
        query("REPLACE INTO eagler_skin_cache (cache_key, payload, expires_at) VALUES (?, ?, ?)") {
            setString(1, "${key.name}:$id")
            setBytes(2, value)
            if (ttlMinutes == null) setNull(3, Types.BIGINT)
            else setLong(3, clock.millis() + TimeUnit.MINUTES.toMillis(ttlMinutes))
            executeUpdate() > 0
        }

    override fun get(key: CacheKey, id: String): ByteArray? =
        query("SELECT payload FROM eagler_skin_cache WHERE cache_key = ? AND (expires_at IS NULL OR expires_at > ?)") {
            setString(1, "${key.name}:$id")
            setLong(2, clock.millis())
            executeQuery().use { if (it.next()) it.getBytes(1) else null }
        }

    override fun exists(key: CacheKey, id: String) = get(key, id) != null

    override fun delete(key: CacheKey, id: String) =
        query("DELETE FROM eagler_skin_cache WHERE cache_key = ?") {
            setString(1, "${key.name}:$id")
            executeUpdate() > 0
        }

    override fun clear() = query("DELETE FROM eagler_skin_cache") {
        executeUpdate()
        true
    }

    override fun close() = pool.close()
}
