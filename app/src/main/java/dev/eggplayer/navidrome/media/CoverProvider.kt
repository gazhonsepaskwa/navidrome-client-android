package dev.eggplayer.navidrome.media

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import dev.eggplayer.navidrome.data.MediaAddress
import dev.eggplayer.navidrome.data.Server
import dev.eggplayer.navidrome.appGraph
import okhttp3.Request
import java.io.FileNotFoundException
import java.io.IOException

class CoverProvider : ContentProvider() {
    override fun onCreate() = true
    override fun getType(uri: Uri) = "image/*"

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val app = requireNotNull(context)
        val graph = app.appGraph
        val parts = uri.pathSegments
        val server = graph.settings.server.value
        if (mode != "r" || parts.size != 2 || server == null || server.key != parts[0]) {
            throw FileNotFoundException()
        }
        val url = MediaAddress.url(server, "cover", parts[1], 320)
        return openPipeHelper(uri, getType(uri), null, url) { output, _, _, _, address ->
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(output).use { sink ->
                    graph.http.newCall(Request.Builder().url(requireNotNull(address)).build()).execute().use { response ->
                        if (response.isSuccessful) response.body?.byteStream()?.copyTo(sink)
                    }
                }
            } catch (_: IOException) {
                // A controller can dismiss the item before the artwork finishes loading.
            }
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0

    companion object {
        fun root(context: Context): Uri = Uri.parse("content://${context.packageName}.covers")
        fun uri(context: Context, server: Server, cover: String?): Uri? =
            cover?.let { root(context).buildUpon().appendPath(server.key).appendPath(it).build() }
    }
}
