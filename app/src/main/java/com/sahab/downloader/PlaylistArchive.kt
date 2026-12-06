package com.sahab.downloader

import android.content.Context
import android.net.Uri
import com.sahab.downloader.core.library.checkedFolderName
import com.sahab.downloader.core.media.MediaKind
import com.sahab.downloader.core.media.MediaRequest
import com.sahab.downloader.core.spotify.SpotifyLink
import com.sahab.downloader.core.spotify.SpotifyLinkKind
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject

internal data class ArchiveTrack(val id: Long, val request: MediaRequest, val key: String, val uri: String?)
internal data class ArchivePlaylist(
    val source: String, val title: String, val kind: MediaKind, val height: Int, val quality: String,
    val customTitle: Boolean, val customOrder: Boolean, val members: List<Long>, val excluded: List<String>,
)
internal data class ArchiveFolder(val name: String, val members: List<Long>)
internal data class ArchiveSnapshot(
    val playlists: List<ArchivePlaylist>, val tracks: List<ArchiveTrack>, val folders: List<ArchiveFolder> = emptyList(),
)
internal data class ArchiveResult(val playlists: Int, val media: Int, val unavailable: Int = 0, val folders: Int = 0)

internal class PlaylistArchive(context: Context) {
    private val resolver = context.contentResolver
    private val store = DownloadStore.get(context)
    private val media = LibraryMedia(context)
    private data class Attachment(val id: Long, val name: String, val mime: String, val size: Long?)

    fun export(destination: Uri, includeMedia: Boolean): ArchiveResult {
        val snapshot = store.playlistArchive(includeMedia)
        val addresses = snapshot.tracks.mapNotNull { track -> track.uri?.let { track.id to Uri.parse(it) } }.toMap()
        val attachments = snapshot.tracks.mapNotNull { track ->
            val uri = addresses[track.id] ?: return@mapNotNull null
            val name = media.name(uri) ?: track.request.title
            val mime = mediaMime(runCatching { resolver.getType(uri) }.getOrNull(), name) ?: return@mapNotNull null
            if (!media.canRead(uri)) return@mapNotNull null
            val size = media.size(uri)
            if (size == 0L) return@mapNotNull null
            Attachment(track.id, name.take(240), mime, size)
        }
        val manifest = encode(snapshot, attachments).toString().toByteArray(Charsets.UTF_8)
        check(manifest.size <= MAX_MANIFEST) { "The playlist index is too large to back up." }
        val target = resolver.openOutputStream(destination, "wt") ?: error("Could not open the backup file.")
        ZipOutputStream(target.buffered()).use { archive ->
            archive.putNextEntry(ZipEntry(MANIFEST))
            archive.write(manifest)
            archive.closeEntry()
            for (attachment in attachments) {
                val source = resolver.openInputStream(addresses.getValue(attachment.id)) ?: error("A backup file became unavailable.")
                archive.putNextEntry(ZipEntry(entryName(attachment.id)))
                val count = source.use { it.copyTo(archive, 64 * 1024) }
                check(count > 0 && (attachment.size == null || attachment.size == count)) { "A file changed during backup." }
                archive.closeEntry()
            }
        }
        return ArchiveResult(snapshot.playlists.size, attachments.size, addresses.size - attachments.size, snapshot.folders.size)
    }

    fun restore(source: Uri): ArchiveResult {
        val input = resolver.openInputStream(source) ?: error("Could not open the backup file.")
        val staged = linkedMapOf<Long, LibraryFile>()
        try {
            return ZipInputStream(input.buffered()).use { archive ->
                require(archive.nextEntry?.name == MANIFEST) { "Choose a Tellawy backup." }
                val (snapshot, attachments) = decode(JSONObject(readManifest(archive)))
                archive.closeEntry()
                val remaining = attachments.associateBy { entryName(it.id) }.toMutableMap()
                val tracks = snapshot.tracks.associateBy(ArchiveTrack::id)
                val claimed = mutableSetOf<Long>()
                while (true) {
                    val entry = archive.nextEntry ?: break
                    val file = requireNotNull(remaining.remove(entry.name)) { "Unexpected file in the backup." }
                    require(!entry.isDirectory)
                    val track = tracks.getValue(file.id)
                    val saved = store.savedFile(track.request, track.key, claimed)
                    if (saved != null) claimed.add(saved.id)
                    val existing = saved?.uri?.let(Uri::parse)
                    if (existing == null || !media.canRead(existing)) {
                        staged[file.id] = media.publish(file.name, file.mime, archive, file.size).copy(replaces = existing?.toString())
                    } else {
                        val read = archive.copyTo(CountingSink(file.size ?: Long.MAX_VALUE), 64 * 1024)
                        require(read > 0 && (file.size == null || file.size == read)) { "Incomplete media in the backup." }
                    }
                    archive.closeEntry()
                }
                require(remaining.isEmpty()) { "The backup is missing media files." }
                val restored = store.restoreArchive(snapshot, staged)
                val result = ArchiveResult(restored, staged.size, snapshot.playlists.size - restored, snapshot.folders.size)
                staged.clear()
                result
            }
        } finally {
            staged.values.forEach(media::discard)
        }
    }

    private fun encode(snapshot: ArchiveSnapshot, files: List<Attachment>) = JSONObject().apply {
        put("format", "tellawy-library")
        put("version", 1)
        put("tracks", JSONArray(snapshot.tracks.map { track -> JSONObject().apply {
            put("id", track.id)
            put("key", track.key)
            put("source", track.request.url)
            put("title", track.request.title)
            put("kind", track.request.kind.name)
            put("height", track.request.height)
            put("quality", track.request.audioQuality)
        } }))
        put("playlists", JSONArray(snapshot.playlists.map { playlist -> JSONObject().apply {
            put("source", playlist.source)
            put("title", playlist.title)
            put("kind", playlist.kind.name)
            put("height", playlist.height)
            put("quality", playlist.quality)
            put("customTitle", playlist.customTitle)
            put("customOrder", playlist.customOrder)
            put("members", JSONArray(playlist.members))
            put("excluded", JSONArray(playlist.excluded))
        } }))
        if (snapshot.folders.isNotEmpty()) put("folders", JSONArray(snapshot.folders.map { folder -> JSONObject().apply {
            put("name", folder.name)
            put("members", JSONArray(folder.members))
        } }))
        put("media", JSONArray(files.map { file -> JSONObject().apply {
            put("id", file.id)
            put("name", file.name)
            put("mime", file.mime)
            if (file.size != null) put("size", file.size)
        } }))
    }

    private fun decode(root: JSONObject): Pair<ArchiveSnapshot, List<Attachment>> {
        require(root.getString("format") == "tellawy-library" && root.getInt("version") == 1) { "Unsupported Tellawy backup version." }
        val tracks = root.getJSONArray("tracks").items { index ->
            val item = getJSONObject(index)
            val source = item.text("source", 8192)
            require(source.isEmpty() || LOCAL_MEDIA.matches(source) || Engine.link(source) == source)
            ArchiveTrack(item.getLong("id").also { require(it > 0) }, MediaRequest(source, item.text("title", 4096),
                MediaKind.valueOf(item.getString("kind")), item.height(), item.quality()), item.text("key", 8192), null)
        }
        val byId = tracks.associateBy(ArchiveTrack::id)
        require(byId.size == tracks.size)
        val playlists = root.getJSONArray("playlists").items { index ->
            val item = getJSONObject(index)
            val source = item.text("source", 8192)
            val kind = MediaKind.valueOf(item.getString("kind"))
            val spotify = SpotifyLink.parse(source)
            when {
                source.startsWith("local:") -> UUID.fromString(source.removePrefix("local:"))
                spotify != null -> require(spotify.kind == SpotifyLinkKind.PLAYLIST && spotify.url == source && kind == MediaKind.AUDIO)
                else -> require(YouTubePlaylistLink.canonicalUrl(source) == source && !YouTubePlaylistLink.isLikedVideos(source) && !source.endsWith("?list=WL"))
            }
            val members = item.getJSONArray("members").items { getLong(it) }
            require(members.all { byId[it]?.request?.kind == kind })
            ArchivePlaylist(source, item.text("title", 4096), kind, item.height(), item.quality(),
                item.getBoolean("customTitle"), item.getBoolean("customOrder"), members,
                item.getJSONArray("excluded").items { getString(it).also { key -> require(key.length <= 8192) } })
        }
        val files = root.getJSONArray("media").items { index ->
            val item = getJSONObject(index)
            val id = item.getLong("id")
            val track = requireNotNull(byId[id])
            val mime = item.text("mime", 127)
            require(mime.startsWith(if (track.request.kind == MediaKind.AUDIO) "audio/" else "video/"))
            val size = if (item.has("size")) item.getLong("size").also { require(it > 0) } else null
            Attachment(id, item.text("name", 240), mime, size)
        }
        require(files.distinctBy(Attachment::id).size == files.size)
        val folders = if (root.has("folders")) root.getJSONArray("folders").items { index ->
            val item = getJSONObject(index)
            val members = item.getJSONArray("members").items { getLong(it) }
            require(members.all(byId::containsKey)) { "A folder references a missing backup entry." }
            ArchiveFolder(checkedFolderName(item.getString("name")), members)
        } else emptyList()
        return ArchiveSnapshot(playlists, tracks, folders) to files
    }

    private fun readManifest(input: InputStream): String {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(bytes.size() + count <= MAX_MANIFEST) { "The playlist index is too large." }
            bytes.write(buffer, 0, count)
        }
        return bytes.toString("UTF-8")
    }

    private fun JSONObject.text(name: String, limit: Int) = getString(name).also { require(it.length <= limit) }
    private fun JSONObject.height() = getInt("height").also { require(it in 0..4320) }
    private fun JSONObject.quality() = getString("quality").also { value -> require(QUALITY.matches(value)) }
    private fun <T> JSONArray.items(read: JSONArray.(Int) -> T): List<T> = List(length(), { read(it) })
    private fun entryName(id: Long) = "media/$id"

    private class CountingSink(private val limit: Long) : java.io.OutputStream() {
        private var bytes = 0L
        override fun write(value: Int) { count(1) }
        override fun write(buffer: ByteArray, offset: Int, length: Int) { count(length) }
        private fun count(amount: Int) {
            bytes += amount
            require(bytes <= limit) { "Unexpected media size in the backup." }
        }
    }

    private companion object {
        const val MANIFEST = "tellawy.json"
        const val MAX_MANIFEST = 8 * 1024 * 1024
        val QUALITY = Regex("[0-9]{1,4}[Kk]?")
        val LOCAL_MEDIA = Regex("local:[a-f0-9]{64}")
    }
}
