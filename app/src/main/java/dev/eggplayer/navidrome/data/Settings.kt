package dev.eggplayer.navidrome.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import dev.eggplayer.navidrome.InstalledData
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class Server private constructor(val url: HttpUrl, val user: String, val password: String) {
    val key = digest("SHA-256", "$url\n$user").take(32)
    internal val browseCache = BrowseCache()
    internal val podcastShows = CachedBrowseResult<List<PodcastShow>>()
    internal val reachable = MutableStateFlow(true)
    @Volatile internal var queueByIndex = true

    companion object {
        fun parse(address: String, user: String, password: String): Server {
            val trimmed = address.trim().trimEnd('/')
            val absolute = if ("://" in trimmed) trimmed else "https://$trimmed"
            val parsed = absolute.toHttpUrlOrNull()
            require(parsed != null && parsed.username.isEmpty() && parsed.password.isEmpty() &&
                parsed.query == null && parsed.fragment == null) { "Enter a valid HTTP or HTTPS server URL." }
            require(user.isNotBlank() && password.isNotEmpty()) { "Enter your Navidrome username and password." }
            return Server(parsed, user.trim(), password)
        }
    }
}

enum class ThemeMode(val label: String, val description: String) {
    Night("Midnight", "Plum and warm amber"),
    Day("Daylight", "Warm white and copper"),
    Dynamic("Material You", "Colors from your wallpaper"),
    Ink("E‑ink", "High contrast, reduced updates"),
}

enum class StreamQuality(val label: String, val kbps: Int) {
    Original("Original", 0),
    High("High · 320 kbps", 320),
    Standard("Standard · 192 kbps", 192),
    DataSaver("Data saver · 96 kbps", 96),
}

data class Preferences(
    val theme: ThemeMode = ThemeMode.Night,
    val quality: StreamQuality = StreamQuality.Original,
    val wifiOnly: Boolean = true,
    val scrobble: Boolean = true,
    val autoplay: Boolean = false,
    val speed: Float = 1f,
    val pitchSemitones: Int = 0,
    val podcastNotifications: Boolean = true,
    val youtubeAudioResolver: String? = null,
    val libraryFavoritesGrid: Boolean = true,
    val libraryAlbumsGrid: Boolean = true,
    val libraryArtistsGrid: Boolean = true,
    val libraryPlaylistsGrid: Boolean = true,
    val showPodcasts: Boolean = true,
) {
    val podcastAlertsEnabled get() = showPodcasts && podcastNotifications
}

class Settings(context: Context) {
    private val prefs = context.getSharedPreferences(InstalledData.SETTINGS, Context.MODE_PRIVATE)
    private val credentials = context.getSharedPreferences(InstalledData.SERVER_CREDENTIALS, Context.MODE_PRIVATE)
    private val _server = MutableStateFlow(loadServer())
    val server = _server.asStateFlow()
    private val _preferences = MutableStateFlow(
        Preferences(
            ThemeMode.entries.find { it.name == prefs.getString("theme", null) } ?: ThemeMode.Night,
            StreamQuality.entries.find { it.name == prefs.getString("quality", null) } ?: StreamQuality.Original,
            prefs.getBoolean("wifi", true), prefs.getBoolean("scrobble", true),
            prefs.getBoolean("autoplay", false),
            prefs.getFloat("speed", 1f).takeIf { it in 0.5f..2f } ?: 1f,
            prefs.getInt("pitchSemitones", 0).coerceIn(-12, 12),
            prefs.getBoolean("podcastNotifications", true),
            prefs.getString("youtubeAudioResolver", null),
            libraryFavoritesGrid = prefs.getBoolean("libraryFavoritesGrid", true),
            libraryAlbumsGrid = prefs.getBoolean("libraryAlbumsGrid", true),
            libraryArtistsGrid = prefs.getBoolean("libraryArtistsGrid", true),
            libraryPlaylistsGrid = prefs.getBoolean("libraryPlaylistsGrid", true),
            showPodcasts = prefs.getBoolean("showPodcasts", true),
        )
    )
    val preferences = _preferences.asStateFlow()

    fun configure(server: Server) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, secretKey()) }
        val plain = JSONObject().apply {
            put("url", server.url.toString())
            put("user", server.user)
            put("password", server.password)
        }.toString().toByteArray()
        val encrypted = cipher.doFinal(plain)
        credentials.edit {
            putString("nonce", encode(cipher.iv))
            putString("payload", encode(encrypted))
        }
        _server.value = server
    }

    fun disconnect() {
        credentials.edit { clear() }
        _server.value = null
    }

    fun update(value: Preferences) {
        prefs.edit {
            putString("theme", value.theme.name)
            putString("quality", value.quality.name)
            putBoolean("wifi", value.wifiOnly)
            putBoolean("scrobble", value.scrobble)
            putBoolean("autoplay", value.autoplay)
            putFloat("speed", value.speed)
            putInt("pitchSemitones", value.pitchSemitones)
            putBoolean("podcastNotifications", value.podcastNotifications)
            putString("youtubeAudioResolver", value.youtubeAudioResolver)
            putBoolean("libraryFavoritesGrid", value.libraryFavoritesGrid)
            putBoolean("libraryAlbumsGrid", value.libraryAlbumsGrid)
            putBoolean("libraryArtistsGrid", value.libraryArtistsGrid)
            putBoolean("libraryPlaylistsGrid", value.libraryPlaylistsGrid)
            putBoolean("showPodcasts", value.showPodcasts)
        }
        _preferences.value = value
    }

    private fun loadServer() = runCatching {
        val payload = credentials.getString("payload", null) ?: return@runCatching null
        val nonce = Base64.decode(credentials.getString("nonce", null), Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, nonce))
        }
        val value = JSONObject(cipher.doFinal(Base64.decode(payload, Base64.NO_WRAP)).decodeToString())
        Server.parse(value.getString("url"), value.getString("user"), value.getString("password"))
    }.getOrNull()

    private fun secretKey(): SecretKey {
        val alias = InstalledData.SERVER_KEY_ALIAS
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build())
            generateKey()
        }
    }

    private fun encode(value: ByteArray) = Base64.encodeToString(value, Base64.NO_WRAP)
}

internal fun digest(algorithm: String, value: String): String =
    MessageDigest.getInstance(algorithm).digest(value.toByteArray()).toHexString()
