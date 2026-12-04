package dev.eggplayer.navidrome.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import android.util.AtomicFile
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.eggplayer.navidrome.appGraph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.text.Normalizer
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.coroutineContext

private const val PAGE_SIZE = 500
private const val ALBUM = "album"
private const val ARTIST = "artist"
private const val SONG = "song"
private const val ACCOUNT = "account"
private val whitespace = Regex("\\s+")
private val diacritics = Regex("\\p{M}+")

internal class OfflineCatalog(private val context: Context) {
    private val database = CatalogDatabase(context)
    private val responseLock = Any()
    private val syncLock = Mutex()
    private val _revision = MutableStateFlow(0)
    val revision = _revision.asStateFlow()

    fun schedule(server: Server, force: Boolean = false) {
        val request = OneTimeWorkRequestBuilder<OfflineCatalogWorker>()
            .setConstraints(Constraints(requiredNetworkType = NetworkType.CONNECTED))
            .setInputData(workDataOf(ACCOUNT to server.key))
            .build()
        val policy = if (force) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
        WorkManager.getInstance(context).enqueueUniqueWork(workName(server), policy, request)
    }

    fun work(server: Server) = WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(workName(server))

    suspend fun syncedAt(server: Server): Long? = withContext(Dispatchers.IO) {
        database.readableDatabase.rawQuery("SELECT refreshed FROM snapshots WHERE account = ?", arrayOf(server.key)).use {
            if (it.moveToFirst()) it.getLong(0) else null
        }
    }

    suspend fun sync(api: Subsonic, isActive: () -> Boolean) = syncLock.withLock { copyCatalog(api, isActive) }

    private suspend fun copyCatalog(api: Subsonic, isActive: () -> Boolean) = withContext(Dispatchers.IO) {
        val server = api.server
        val generation = "${server.key}:${UUID.randomUUID()}"
        val db = database.writableDatabase
        val active = db.generation(server)
        db.delete("items", "generation LIKE ? AND generation NOT IN (SELECT generation FROM snapshots)",
            arrayOf("${server.key}:%"))
        versions(server).listFiles()?.filter { it.name != active }?.forEach { it.deleteRecursively() }
        fun checkAccount() {
            coroutineContext.ensureActive()
            if (!isActive()) throw IOException("The Navidrome account changed.")
        }

        try {
            for ((type, kind) in listOf("newest" to ALBUM, "recent" to "recent", "frequent" to "frequent")) {
                readPages { offset, count ->
                    checkAccount()
                    val albums = api.call("getAlbumList2", listOf("type" to type, "size" to "$count", "offset" to "$offset"))
                        .optJSONObject("albumList2").array("album")
                    db.store(generation, kind, albums, offset)
                }
            }
            readPages { offset, count ->
                checkAccount()
                val tracks = api.call("search3", listOf("query" to "", "artistCount" to "0", "albumCount" to "0",
                    "songCount" to "$count", "songOffset" to "$offset")).optJSONObject("searchResult3").array("song")
                db.store(generation, SONG, tracks, offset)
            }
            val artists = api.call("getArtists").optJSONObject("artists").array("index")
                .flatMap { it.array("artist") }
            db.store(generation, ARTIST, artists, 0)
            for (endpoint in catalogResponses.filterNot { it == "getPlaylist" }) {
                checkAccount()
                val response = try {
                    api.call(endpoint)
                } catch (error: ServerException) {
                    if (endpoint != "getMusicFolders" || (error.code !in listOf(20, 30, 50) && error.httpStatus !in listOf(404, 501))) {
                        throw error
                    }
                    JSONObject()
                }
                remember(server, endpoint, emptyList(), response, generation)
                when (endpoint) {
                    "getPlaylists" -> {
                        val ids = response.optJSONObject("playlists").array("playlist").map { it.getString("id") }
                        for (batch in ids.chunked(4)) {
                            checkAccount()
                            coroutineScope {
                                batch.map { id -> async { copyPlaylist(api, id, generation) } }.awaitAll()
                            }
                        }
                    }
                    "getMusicFolders" -> {
                        val folders = response.optJSONObject("musicFolders").array("musicFolder")
                        for (folder in folders.filter { isPodcastLabel(it.optString("name")) }) {
                            val id = folder.getString("id")
                            readPages { offset, count ->
                                checkAccount()
                                val albums = api.call("getAlbumList2", listOf("type" to "alphabeticalByName",
                                    "musicFolderId" to id, "size" to "$count", "offset" to "$offset"))
                                    .optJSONObject("albumList2").array("album")
                                db.store(generation, "folder:$id", albums, offset)
                            }
                        }
                    }
                }
            }
            checkAccount()
            db.inTransaction {
                replaceOrThrow("snapshots", null, ContentValues().apply {
                    put("account", server.key)
                    put("generation", generation)
                    put("refreshed", System.currentTimeMillis())
                })
                if (active != null) delete("items", "generation = ?", arrayOf(active))
            }
            if (active != null) File(versions(server), active).deleteRecursively()
            _revision.update { it + 1 }
        } finally {
            if (db.generation(server) != generation) {
                db.delete("items", "generation = ?", arrayOf(generation))
                File(versions(server), generation).deleteRecursively()
            }
        }
    }

    private suspend fun copyPlaylist(api: Subsonic, id: String, generation: String) {
        val parameters = listOf("id" to id)
        try {
            remember(api.server, "getPlaylist", parameters, api.call("getPlaylist", parameters), generation)
        } catch (error: ServerException) {
            // A playlist may be removed while the catalog is being copied.
            if (error.code != 70 && error.httpStatus != 404) throw error
        }
    }

    suspend fun remember(server: Server, endpoint: String, parameters: List<Pair<String, String>>,
        response: JSONObject, generation: String? = null,
    ) {
        if (endpoint !in savedResponses) return
        withContext(Dispatchers.IO) {
            val file = responseFile(server, endpoint, parameters, generation)
            val bytes = response.toString().encodeToByteArray()
            synchronized(responseLock) {
                try {
                    file.baseFile.parentFile?.mkdirs()
                    val stream = file.startWrite()
                    try {
                        stream.write(bytes)
                        file.finishWrite(stream)
                    } catch (error: IOException) {
                        file.failWrite(stream)
                        throw error
                    }
                } catch (error: IOException) {
                    if (generation != null) throw error
                    // A cache write should not make a successful online request fail.
                }
            }
        }
    }

    suspend fun response(server: Server, endpoint: String, parameters: List<Pair<String, String>>): JSONObject? =
        withContext(Dispatchers.IO) {
            if (endpoint !in indexedResponses && endpoint !in catalogResponses) {
                return@withContext remembered(server, endpoint, parameters)
            }
            val db = database.readableDatabase
            val args = parameters.toMap()
            val id = args["id"].orEmpty()
            // Keep the generation lookup and its rows in the same read snapshot.
            val indexed = db.inTransaction {
                val generation = generation(server) ?: return@inTransaction null
                if (endpoint in catalogResponses) return@inTransaction remembered(server, endpoint, parameters, generation)
                when (endpoint) {
                    "getAlbumList2" -> albums(generation, args)
                    "getAlbum" -> detail(generation, ALBUM, id, "song") { albumSongs(generation, id) }
                    "getArtist" -> detail(generation, ARTIST, id, "album") { artistAlbums(generation, id, it.optString("name")) }
                    "getSong" -> item(generation, SONG, id)?.let { JSONObject().put("song", it) }
                    "getArtists" -> JSONObject().put("artists", JSONObject().put("index",
                        JSONArray().put(JSONObject().put("artist", JSONArray(rows(generation, ARTIST, order = "name, id"))))))
                    "search3" -> search(generation, args)
                    "getRandomSongs" -> JSONObject().put("randomSongs", JSONObject().put("song", JSONArray(
                        rows(generation, SONG, genreFilter(args["genre"]), order = "random()", limit = args.count("size", 30)))))
                    else -> null
                }
            }
            indexed ?: remembered(server, endpoint, parameters)
        }

    private fun remembered(server: Server, endpoint: String, parameters: List<Pair<String, String>>,
        generation: String? = null,
    ): JSONObject? {
        if (endpoint !in savedResponses) return null
        return synchronized(responseLock) {
            val latest = responseFile(server, endpoint, parameters)
            val snapshot = generation?.let { responseFile(server, endpoint, parameters, it) }
            val files = listOfNotNull(snapshot, latest).sortedByDescending { it.baseFile.lastModified() }
            files.firstNotNullOfOrNull { file ->
                try {
                    JSONObject(file.readFully().decodeToString())
                } catch (_: IOException) {
                    null
                } catch (_: JSONException) {
                    null
                }
            }
        }
    }

    private fun responseFile(server: Server, endpoint: String, parameters: List<Pair<String, String>>,
        generation: String? = null,
    ): AtomicFile {
        val key = digest("SHA-256", JSONArray(parameters.map { JSONArray(listOf(it.first, it.second)) }).toString())
        val directory = if (generation == null) responseDirectory(server) else File(versions(server), generation)
        return AtomicFile(File(directory, "$endpoint-$key.json"))
    }

    private fun responseDirectory(server: Server) = File(context.filesDir, "catalog-responses/${server.key}")
    private fun versions(server: Server) = File(responseDirectory(server), "snapshots")
    private fun workName(server: Server) = "offline-catalog:${server.key}"
}

private val catalogResponses = setOf("getGenres", "getStarred2", "getPlaylists", "getMusicFolders", "getPlaylist")
private val savedResponses = catalogResponses + setOf("getLyricsBySongId", "getLyrics", "getArtistInfo2",
    "getAlbumList2", "getAlbum", "getArtist", "getSong", "getArtists")
private val indexedResponses = setOf("getAlbumList2", "getAlbum", "getArtist", "getSong", "getArtists", "search3", "getRandomSongs")

private class CatalogDatabase(context: Context) : SQLiteOpenHelper(context, "offline-catalog.db", null, 1) {
    init { setWriteAheadLoggingEnabled(true) }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE snapshots (account TEXT PRIMARY KEY, generation TEXT NOT NULL, refreshed INTEGER NOT NULL)")
        db.execSQL("""CREATE TABLE items (
            generation TEXT NOT NULL, kind TEXT NOT NULL, id TEXT NOT NULL, position INTEGER NOT NULL,
            name TEXT NOT NULL, search TEXT NOT NULL, artist TEXT NOT NULL, artist_id TEXT, album_id TEXT,
            genres TEXT NOT NULL, disc INTEGER NOT NULL, track INTEGER NOT NULL,
            body TEXT NOT NULL, PRIMARY KEY (generation, kind, id))""")
        db.execSQL("CREATE INDEX album_songs ON items (generation, kind, album_id, disc, track)")
        db.execSQL("CREATE INDEX catalog_names ON items (generation, kind, name)")
        db.execSQL("CREATE INDEX catalog_position ON items (generation, kind, position)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
}

private inline fun <T> SQLiteDatabase.inTransaction(body: SQLiteDatabase.() -> T): T {
    beginTransactionNonExclusive()
    try {
        return body().also { setTransactionSuccessful() }
    } finally {
        endTransaction()
    }
}

private fun SQLiteDatabase.generation(server: Server): String? =
    rawQuery("SELECT generation FROM snapshots WHERE account = ?", arrayOf(server.key)).use {
        if (it.moveToFirst()) it.getString(0) else null
    }

private fun SQLiteDatabase.store(generation: String, kind: String, items: List<JSONObject>, offset: Int): Int =
    inTransaction {
        var added = 0
        items.forEachIndexed { index, item ->
            val title = item.text("name") ?: item.optString("title")
            val artist = item.optString("artist")
            val id = insertWithOnConflict("items", null, ContentValues().apply {
                put("generation", generation)
                put("kind", kind)
                put("id", item.getString("id"))
                put("position", offset + index)
                put("name", catalogText(title))
                put("search", catalogText(listOf(title, artist, item.optString("album")).joinToString(" ")))
                put("artist", catalogText(artist))
                put("artist_id", item.text("artistId"))
                put("album_id", item.text("albumId"))
                put("genres", catalogGenres(item))
                put("disc", item.optInt("discNumber"))
                put("track", item.optInt("track"))
                put("body", item.toString())
            }, SQLiteDatabase.CONFLICT_IGNORE)
            if (id != -1L) added++
        }
        if (items.isNotEmpty() && added == 0) throw IOException("Catalog pagination stopped advancing.")
        items.size
    }

private suspend fun readPages(read: suspend (Int, Int) -> Int) {
    var offset = 0
    while (true) {
        val count = read(offset, PAGE_SIZE)
        if (count == 0) return
        offset += count
    }
}

private data class Filter(val sql: String, val values: List<String> = emptyList())

private fun SQLiteDatabase.rows(generation: String, kind: String, filter: Filter? = null,
    order: String = "position", limit: Int = -1, offset: Int = 0,
): List<JSONObject> = buildList {
    val where = if (filter == null) "" else " AND (${filter.sql})"
    rawQuery("SELECT body FROM items WHERE generation = ? AND kind = ?$where ORDER BY $order LIMIT ? OFFSET ?",
        (listOf(generation, kind) + filter?.values.orEmpty() + listOf("$limit", "$offset")).toTypedArray()).use { cursor ->
        while (cursor.moveToNext()) add(JSONObject(cursor.getString(0)))
    }
}

private fun SQLiteDatabase.item(generation: String, kind: String, id: String): JSONObject? =
    rows(generation, kind, Filter("id = ?", listOf(id)), limit = 1).firstOrNull()

private fun SQLiteDatabase.detail(generation: String, kind: String, id: String,
    children: String, load: (JSONObject) -> List<JSONObject>,
): JSONObject? = item(generation, kind, id)?.let { JSONObject().put(kind, it.put(children, JSONArray(load(it)))) }

private fun SQLiteDatabase.albumSongs(generation: String, id: String): List<JSONObject> =
    rows(generation, SONG, Filter("album_id = ?", listOf(id)), order = "disc, track, position")

private fun SQLiteDatabase.artistAlbums(generation: String, id: String, name: String): List<JSONObject> =
    rows(generation, ALBUM, Filter("artist_id = ? OR (artist_id IS NULL AND artist = ?)", listOf(id, catalogText(name))),
        order = "position")

private fun SQLiteDatabase.albums(generation: String, args: Map<String, String>): JSONObject {
    val type = args["type"]
    val kind = args["musicFolderId"]?.let { "folder:$it" } ?: when (type) {
        "recent", "frequent" -> type
        else -> ALBUM
    }
    val order = when (type) {
        "alphabeticalByArtist" -> "artist, name, id"
        "alphabeticalByName", "byGenre" -> "name, id"
        else -> "position"
    }
    val items = rows(generation, kind, genreFilter(args["genre"]), order, args.count("size", 20), args.count("offset"))
    return JSONObject().put("albumList2", JSONObject().put("album", JSONArray(items)))
}

private fun SQLiteDatabase.search(generation: String, args: Map<String, String>): JSONObject {
    val words = catalogText(args["query"].orEmpty()).split(whitespace).filter(String::isNotBlank).take(32)
    val filter = words.takeIf { it.isNotEmpty() }?.let {
        Filter(it.joinToString(" AND ") { "instr(search, ?) > 0" }, it)
    }
    val results = JSONObject()
    for (kind in listOf(SONG, ALBUM, ARTIST)) {
        val count = args.count("${kind}Count", 24)
        val items = if (count == 0) emptyList() else rows(generation, kind, filter, "name, id", count, args.count("${kind}Offset"))
        results.put(kind, JSONArray(items))
    }
    return JSONObject().put("searchResult3", results)
}

private fun JSONObject?.array(key: String) = this?.optJSONArray(key).objects { it }

private fun Map<String, String>.count(key: String, default: Int = 0) =
    get(key)?.toIntOrNull()?.coerceAtLeast(0) ?: default

private fun catalogText(value: String) =
    Normalizer.normalize(value, Normalizer.Form.NFKD).replace(diacritics, "").lowercase(Locale.ROOT)

private const val GENRE_SEPARATOR = "\u001f"

private fun catalogGenres(item: JSONObject): String =
    (listOfNotNull(item.text("genre")) + item.array("genres").mapNotNull { it.text("name") })
        .joinToString(GENRE_SEPARATOR, GENRE_SEPARATOR, GENRE_SEPARATOR, transform = ::catalogText)

private fun genreFilter(genre: String?) = genre?.let {
    Filter("instr(genres, ?) > 0", listOf("$GENRE_SEPARATOR${catalogText(it)}$GENRE_SEPARATOR"))
}

class OfflineCatalogWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val graph = applicationContext.appGraph
        val key = inputData.getString(ACCOUNT) ?: return Result.failure()
        val server = graph.settings.server.value?.takeIf { it.key == key } ?: return Result.success()
        return try {
            graph.catalog.sync(Subsonic(server, graph.http)) { graph.settings.server.value === server }
            Result.success()
        } catch (_: IOException) {
            if (graph.settings.server.value?.key == key) Result.retry() else Result.success()
        } catch (_: SQLiteException) {
            Result.retry()
        } catch (_: JSONException) {
            Result.retry()
        }
    }
}
