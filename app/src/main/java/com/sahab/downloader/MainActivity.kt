package com.sahab.downloader

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.Future

class MainActivity : Activity() {
    private enum class Page(val label: String, val icon: Int) {
        DOWNLOAD("Download", R.drawable.ic_tab_download),
        PLAYLISTS("Playlists", R.drawable.ic_tab_playlists),
        QUEUE("Queue", R.drawable.ic_tab_queue),
        LIBRARY("Library", R.drawable.ic_tab_library),
    }

    private val store by lazy { DownloadStore.get(applicationContext) }
    private val handler = Handler(Looper.getMainLooper())
    private val inspector = Executors.newSingleThreadExecutor()
    private var inspection: Future<*>? = null
    private var scheduledPreview: Runnable? = null
    private var generation = 0
    private var resultUrl: String? = null
    private var preview: MediaPreview? = null
    private var previewError: String? = null
    private var previewLoading = false

    private var page = Page.DOWNLOAD
    private var playlistId: Long? = null
    private var draft = ""
    private var format = MediaKind.VIDEO
    private var videoIndex = 0
    private var audioIndex = 0
    private var libraryKind: MediaKind? = null
    private var askedNotifications = false
    private var lastRevision = -1L
    private var serviceActive = false
    private var keyboardVisible = false

    private lateinit var body: FrameLayout
    private lateinit var nav: LinearLayout
    private lateinit var mini: LinearLayout
    private lateinit var miniTitle: TextView
    private lateinit var miniState: TextView
    private lateinit var miniToggle: Button
    private var player: PlayerDialog? = null
    private var downloader: DownloadViews? = null
    private var list: ListViews? = null

    private data class DownloadViews(
        val link: EditText, val preview: LinearLayout, val title: TextView, val metadata: TextView,
        val details: Button, val shortcut: Button, val download: Button
    )

    private data class ListViews(
        val title: TextView, val summary: TextView, val action: Button?, val adapter: Rows
    )

    private val refresh = object : Runnable {
        override fun run() {
            refreshList()
            refreshPlayer()
            handler.postDelayed(this, 650)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.let {
            page = Page.entries[it.getInt("page")]
            playlistId = it.getLong("playlist", -1).takeIf { id -> id >= 0 }
            draft = it.getString("draft").orEmpty()
            format = MediaKind.entries[it.getInt("format")]
            videoIndex = it.getInt("video")
            audioIndex = it.getInt("audio")
            libraryKind = MediaKind.entries.getOrNull(it.getInt("filter", -1))
            askedNotifications = it.getBoolean("notifications")
        }
        window.setDecorFitsSystemWindows(false)
        val root = FrameLayout(this).apply { setBackgroundColor(BG) }
        val shell = column().apply { layoutDirection = View.LAYOUT_DIRECTION_LTR }
        root.addView(shell, FrameLayout.LayoutParams(-1, -1, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        shell.addView(row().apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(4), dp(16), dp(4))
            addView(icon(R.drawable.ic_tab_download, INK).apply {
                background = shape(ACCENT, 11)
                setPadding(dp(7), dp(7), dp(7), dp(7))
            }, LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(10) })
            addView(text("Tellawy downloader", 17, strong = true), LinearLayout.LayoutParams(0, -2, 1f))
            addView(button("About") { showAbout() })
        })
        body = FrameLayout(this)
        shell.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        shell.addView(createMiniPlayer())
        shell.addView(View(this).apply { setBackgroundColor(BORDER) }, LinearLayout.LayoutParams(-1, dp(1)))
        nav = row().apply { setPadding(dp(8), dp(4), dp(8), dp(4)) }
        shell.addView(nav)
        setContentView(root)
        root.setOnApplyWindowInsetsListener { view, insets ->
            val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val ime = insets.getInsets(WindowInsets.Type.ime())
            view.setPadding(safe.left, safe.top, safe.right, maxOf(safe.bottom, ime.bottom))
            keyboardVisible = insets.isVisible(WindowInsets.Type.ime())
            nav.visibility = if (keyboardVisible) View.GONE else View.VISIBLE
            refreshPlayer()
            insets
        }
        root.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) {
                val width = minOf(dp(700), right - left - root.paddingLeft - root.paddingRight).coerceAtLeast(1)
                if (shell.layoutParams.width != width) {
                    shell.layoutParams = shell.layoutParams.apply { this.width = width }
                }
            }
        }
        show(page)
        if (savedInstanceState == null) acceptShare(intent)
    }

    private fun navigate(destination: Page) {
        if (destination == page && playlistId == null) return
        hideKeyboard()
        playlistId = null
        show(destination)
    }

    private fun show(destination: Page) {
        page = destination
        body.removeAllViews()
        downloader = null
        list = null
        val screen = when (page) {
            Page.DOWNLOAD -> downloadScreen()
            Page.PLAYLISTS, Page.QUEUE, Page.LIBRARY -> listScreen()
        }
        body.addView(screen, FrameLayout.LayoutParams(-1, -1))
        nav.removeAllViews()
        Page.entries.forEach { tab ->
            val selected = tab == page
            val tint = if (selected) ACCENT else MUTED
            nav.addView(column().apply {
                gravity = Gravity.CENTER
                minimumHeight = dp(57)
                background = ripple(BG, 14)
                isFocusable = true
                isSelected = selected
                contentDescription = tab.label
                setOnClickListener { navigate(tab) }
                addView(icon(tab.icon, tint).apply {
                    setPadding(dp(12), dp(4), dp(12), dp(4))
                    background = shape(if (selected) ACTIVE else BG, 15)
                }, LinearLayout.LayoutParams(dp(46), dp(29)))
                addView(text(tab.label, 11, tint, selected).apply {
                    gravity = Gravity.CENTER
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                })
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        refreshList(force = true)
    }

    private fun downloadScreen(): ScrollView {
        val content = column().apply { setPadding(dp(20), dp(24), dp(20), dp(24)) }
        content.addView(heading("Save a link"))
        content.gap(16)
        val card = card()
        content.addView(card)
        card.addView(text("Media link", 14, strong = true))
        card.gap(8)
        val link = input("Paste a media link", draft, url = true)
        card.addView(row().apply {
            addView(link, LinearLayout.LayoutParams(0, -2, 1f))
            addView(button("Paste") {
                val shared = Engine.link(clipboardText())
                if (shared == null) toast("No media link in your clipboard") else link.setText(shared)
            }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        })
        val title = text("", 17, strong = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        val metadata = text("", 13, MUTED).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END }
        val details = button("Preview error details") { showDetails("Preview error", previewError.orEmpty(), copy = true) }
        val previewBox = column().apply {
            setPadding(0, dp(14), 0, 0)
            addView(title)
            gap(4)
            addView(metadata)
            gap(5)
            addView(details)
        }
        card.addView(previewBox)
        val shortcut = button("Use as playlist") { showPlaylistForm(draft) }
        card.addView(shortcut)
        content.gap(20)
        content.addView(text("Format", 14, strong = true))
        content.gap(8)
        val quality = button("") {
            chooseQuality(format, qualityIndex(format)) { index ->
                if (format == MediaKind.AUDIO) audioIndex = index else videoIndex = index
                updateQuality(content.findViewWithTag("single-quality"), format, index)
            }
        }.apply { tag = "single-quality" }
        content.addView(formatPicker(format, MediaKind.VIDEO) {
            format = it
            updateQuality(quality, format, qualityIndex(format))
            renderPreview()
        })
        content.gap(8)
        content.addView(quality)
        updateQuality(quality, format, qualityIndex(format))
        content.gap(16)
        val download = button("Download", primary = true) { queueSingle() }
        content.addView(download)
        downloader = DownloadViews(link, previewBox, title, metadata, details, shortcut, download)
        link.changed { draft = it; schedulePreview() }
        schedulePreview()
        return ScrollView(this).apply {
            isFillViewport = true
            isFocusableInTouchMode = true
            addView(content)
            requestFocus()
        }
    }

    private fun schedulePreview() {
        val link = Engine.link(draft)
        if (link != null && link == resultUrl) {
            renderPreview()
            return
        }
        cancelPreview()
        resultUrl = null
        preview = null
        previewError = null
        if (link != null && !playlistOnly(link)) {
            previewLoading = true
            val token = generation
            val task = Runnable {
                inspection = inspector.submit {
                    val result = runCatching { LinkPreview.load(applicationContext, link) }
                    handler.post {
                        if (!isDestroyed && token == generation) {
                            previewLoading = false
                            resultUrl = link
                            preview = result.getOrNull()
                            previewError = result.exceptionOrNull()?.let(DownloadFailure::details)
                            renderPreview()
                        }
                    }
                }
            }
            scheduledPreview = task
            handler.postDelayed(task, 320)
        }
        renderPreview()
    }

    private fun cancelPreview() {
        generation++
        scheduledPreview?.let(handler::removeCallbacks)
        scheduledPreview = null
        inspection?.cancel(true)
        inspection = null
        previewLoading = false
    }

    private fun renderPreview() {
        val views = downloader ?: return
        val link = Engine.link(draft)
        val directPlaylist = link != null && playlistOnly(link)
        val info = preview
        val error = previewError
        views.preview.visibility = if (link == null || directPlaylist) View.GONE else View.VISIBLE
        views.shortcut.visibility = if (!directPlaylist && link?.let(PlaylistExtractor::canonicalUrl) != null) View.VISIBLE else View.GONE
        views.details.visibility = if (error == null) View.GONE else View.VISIBLE
        views.download.isEnabled = link != null
        views.download.text = if (directPlaylist) "Set up playlist" else if (format == MediaKind.AUDIO) "Download MP3" else "Download MP4"
        views.title.text = when {
            previewLoading -> "Loading link preview…"
            info != null -> info.title
            error != null -> "Preview unavailable"
            else -> "Link ready"
        }
        views.metadata.text = when {
            info != null -> listOfNotNull(info.creator.takeIf(String::isNotBlank),
                info.duration.takeIf { it > 0 }?.let { time(it * 1000) }).joinToString(" · ")
            error != null -> DownloadFailure.summary(error)
            else -> link?.let { Uri.parse(it).host }.orEmpty()
        }
    }

    private fun playlistOnly(link: String) =
        PlaylistExtractor.canonicalUrl(link) != null && YouTubeLink.videoId(link) == null

    private fun queueSingle() {
        val link = Engine.link(draft) ?: return
        if (playlistOnly(link)) {
            showPlaylistForm(link)
            return
        }
        val title = preview?.title?.takeIf { resultUrl == link }.orEmpty()
        cancelPreview()
        if (editStore {
                store.enqueue(MediaRequest(link, title, format, DownloadSettings.height(videoIndex), DownloadSettings.audioQuality(audioIndex)))
                startQueue()
            }) navigate(Page.QUEUE)
    }

    private fun listScreen(): View {
        val view = column().apply { setPadding(dp(20), dp(20), dp(20), dp(8)) }
        val selected = playlistId
        if (page == Page.PLAYLISTS && selected != null) {
            view.addView(button("‹  Playlists") { playlistId = null; show(Page.PLAYLISTS) },
                LinearLayout.LayoutParams(-2, -2))
            view.gap(8)
        }
        val title = heading(when (page) {
            Page.PLAYLISTS -> if (selected == null) "Playlists" else ""
            Page.QUEUE -> "Download queue"
            Page.LIBRARY -> "Offline library"
            Page.DOWNLOAD -> error("Download uses its own screen")
        })
        view.addView(title)
        view.gap(9)
        val summary = text("", 14, MUTED)
        summary.visibility = if (page == Page.QUEUE || selected != null) View.VISIBLE else View.GONE
        view.addView(summary)
        val callToAction = when (page) {
            Page.PLAYLISTS -> if (selected == null) button("Add playlist", primary = true) { showPlaylistForm("") }
                else button("Update offline", primary = true) { syncPlaylist(selected) }
            Page.QUEUE -> button("Resume queue", primary = true) { editStore { startQueue() } }
            Page.LIBRARY -> button("Play all audio", primary = true) {
                val tracks = libraryJobs().filter { it.request.kind == MediaKind.AUDIO }
                tracks.firstOrNull()?.let { playFile(it, tracks) }
            }
            Page.DOWNLOAD -> null
        }
        if (page == Page.LIBRARY) {
            view.addView(row().apply {
                val filters = listOf("All" to null, "Audio" to MediaKind.AUDIO, "Video" to MediaKind.VIDEO)
                filters.forEachIndexed { index, (label, kind) ->
                    addView(button(label, primary = libraryKind == kind) {
                        libraryKind = kind
                        show(Page.LIBRARY)
                    }.apply { isSelected = libraryKind == kind },
                        LinearLayout.LayoutParams(0, -2, 1f).apply { if (index > 0) marginStart = dp(7) })
                }
            })
            view.gap(7)
        }
        if (callToAction != null) {
            view.addView(callToAction)
            view.gap(6)
        }
        val adapter = Rows()
        view.addView(ListView(this).apply {
            divider = null
            itemsCanFocus = true
            setPadding(0, dp(4), 0, dp(4))
            clipToPadding = false
            this.adapter = adapter
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        list = ListViews(title, summary, callToAction, adapter)
        return view
    }

    private fun refreshList(force: Boolean = false) {
        val views = list ?: return
        val rev = store.revision
        val active = DownloadService.active
        if (!force && rev == lastRevision && active == serviceActive) return
        lastRevision = rev
        serviceActive = active
        var playableTracks = emptyList<DownloadJob>()
        val rows = when (page) {
            Page.PLAYLISTS -> {
                val id = playlistId
                if (id == null) store.playlists().map(Row::Playlist).ifEmpty {
                    listOf(Row.Empty("No playlists yet", "Add a public or unlisted YouTube playlist to keep its audio or videos offline."))
                } else {
                    val playlist = store.playlists().firstOrNull { it.id == id }
                    if (playlist == null) {
                        playlistId = null
                        show(Page.PLAYLISTS)
                        return
                    }
                    val jobs = store.playlistJobs(id)
                    val ready = jobs.count { it.state == DownloadState.COMPLETE }
                    val tracks = jobs.filter { it.state == DownloadState.COMPLETE && it.request.kind == MediaKind.AUDIO && it.uri != null }
                    playableTracks = tracks
                    views.title.text = playlistTitle(playlist)
                    views.summary.text = "$ready of ${jobs.size} offline" +
                        if (playlist.message.isBlank()) "" else "\n${playlist.message}"
                    views.action?.apply {
                        isEnabled = !playlist.syncing
                        text = when {
                            playlist.syncing -> "Checking playlist…"
                            playlist.kind == MediaKind.AUDIO -> "Update offline"
                            else -> "Download videos"
                        }
                    }
                    buildList {
                        if (tracks.isNotEmpty()) add(Row.PlayAll(tracks))
                        if (jobs.isEmpty()) add(Row.Empty("No offline items yet", "Check the playlist to add its available items to the queue."))
                        else addAll(jobs.map(Row::Media))
                    }
                }
            }
            Page.QUEUE -> {
                val jobs = store.queueJobs()
                val waiting = jobs.count { it.state == DownloadState.QUEUED }
                val running = jobs.any { it.state == DownloadState.RUNNING }
                val pending = store.hasPending()
                views.summary.text = when {
                    running && waiting > 0 -> "One in progress · $waiting waiting"
                    running -> "One download in progress"
                    active -> "Preparing downloads…"
                    pending -> "Queue paused"
                    else -> "No downloads running"
                }
                views.action?.visibility = if (!active && pending) View.VISIBLE else View.GONE
                jobs.map { Row.Media(it) }.ifEmpty {
                    listOf(Row.Empty(if (active) "Preparing your queue" else "No pending downloads", "Completed files are in your offline library."))
                }
            }
            Page.LIBRARY -> {
                val jobs = libraryJobs()
                val tracks = jobs.filter { it.request.kind == MediaKind.AUDIO }
                playableTracks = tracks
                views.action?.visibility = if (tracks.isEmpty()) View.GONE else View.VISIBLE
                jobs.map(Row::Media).ifEmpty {
                    listOf(Row.Empty("No offline files here", "Completed downloads appear here when they’re saved."))
                } + Row.OpenDownloads
            }
            Page.DOWNLOAD -> emptyList()
        }
        views.adapter.submit(rows, playableTracks)
    }

    private fun libraryJobs() = store.jobs().filter {
        it.state == DownloadState.COMPLETE && it.uri != null && (libraryKind == null || it.request.kind == libraryKind)
    }

    private sealed interface Row {
        data class Playlist(val item: SavedPlaylist) : Row
        data class Media(val item: DownloadJob) : Row
        data class PlayAll(val tracks: List<DownloadJob>) : Row
        data class Empty(val title: String, val message: String) : Row
        data object OpenDownloads : Row
    }

    private inner class Rows : BaseAdapter() {
        private var data = emptyList<Row>()
        private var playableTracks = emptyList<DownloadJob>()

        fun submit(rows: List<Row>, tracks: List<DownloadJob>) {
            playableTracks = tracks
            if (data != rows) {
                data = rows
                notifyDataSetChanged()
            }
        }

        override fun getCount() = data.size
        override fun getItem(position: Int) = data[position]
        override fun getItemId(position: Int) = when (val row = data[position]) {
            is Row.Playlist -> row.item.id
            is Row.Media -> row.item.id
            is Row.PlayAll -> -1L
            is Row.Empty -> -2L
            Row.OpenDownloads -> -3L
        }
        override fun hasStableIds() = true

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val wrapper = (convertView as? FrameLayout ?: FrameLayout(this@MainActivity).apply {
                setPadding(0, 0, 0, dp(8))
            }).apply { removeAllViews() }
            val view = when (val row = data[position]) {
                is Row.Playlist -> playlistRow(row.item)
                is Row.Media -> jobRow(row.item, playableTracks)
                is Row.PlayAll -> button("Play offline audio") { playFile(row.tracks.first(), row.tracks) }
                is Row.Empty -> card().apply {
                    addView(text(row.title, 17, strong = true))
                    gap(5)
                    addView(text(row.message, 14, MUTED))
                }
                Row.OpenDownloads -> button("Open Android downloads") {
                    open(Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS), "Open Downloads in your file manager")
                }
            }
            wrapper.addView(view, FrameLayout.LayoutParams(-1, -2))
            return wrapper
        }
    }

    private fun playlistRow(playlist: SavedPlaylist) = card().apply {
        val audio = playlist.kind == MediaKind.AUDIO
        addView(text(playlistTitle(playlist), 17, strong = true))
        gap(4)
        addView(text(if (audio) "MP3 audio" else "MP4 video", 13, if (audio) ACCENT else VIOLET))
        if (playlist.message.isNotBlank()) {
            gap(5)
            addView(text(playlist.message, 13, MUTED))
        }
        gap(8)
        addView(row().apply {
            addView(button("View playlist") {
                playlistId = playlist.id
                show(Page.PLAYLISTS)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(button(if (playlist.syncing) "Checking…" else if (audio) "Update" else "Download") {
                syncPlaylist(playlist.id)
            }.apply { isEnabled = !playlist.syncing }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(7) })
            addView(button("⋯") { showPlaylistActions(playlist) }.apply { contentDescription = "Playlist actions" },
                LinearLayout.LayoutParams(dp(48), -2).apply { marginStart = dp(7) })
        })
    }

    private fun jobRow(job: DownloadJob, tracks: List<DownloadJob>) = card().apply {
        val ready = job.state == DownloadState.COMPLETE && job.uri != null
        val audio = job.request.kind == MediaKind.AUDIO
        addView(text(if (audio) "MP3 AUDIO" else "MP4 VIDEO", 11, if (audio) ACCENT else VIOLET, true))
        gap(5)
        addView(text(jobTitle(job), 16, strong = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
        gap(4)
        val status = when (job.state) {
            DownloadState.RUNNING -> if (job.progress < 0) "In progress" else "${job.progress.coerceIn(0, 100)}% downloaded"
            DownloadState.QUEUED -> "Waiting"
            DownloadState.COMPLETE -> "Ready offline"
            DownloadState.FAILED -> "Failed"
            DownloadState.CANCELED -> "Canceled"
        }
        addView(text(status, 13, if (job.state == DownloadState.FAILED) ERROR else MUTED))
        if (job.state == DownloadState.RUNNING) {
            gap(7)
            addView(progress().apply {
                isIndeterminate = job.progress < 0
                progress = job.progress.coerceIn(0, 100)
            }, LinearLayout.LayoutParams(-1, dp(5)))
        }
        if (job.message.isNotBlank() && job.state in listOf(DownloadState.RUNNING, DownloadState.FAILED)) {
            gap(6)
            addView(text(job.message, 13, MUTED).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END })
        }
        gap(6)
        addView(row().apply {
            if (ready) {
                addView(button("Play") { playFile(job, tracks) }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(button("File actions") { showFileActions(job) },
                    LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(7) })
            }
            when (job.state) {
                DownloadState.QUEUED, DownloadState.RUNNING -> addView(button("Cancel") {
                    editStore { DownloadService.cancel(this@MainActivity, job.id) }
                })
                DownloadState.FAILED, DownloadState.CANCELED -> {
                    addView(button("Retry") { editStore { store.retry(job.id); startQueue() } })
                    if (job.state == DownloadState.FAILED) addView(button("Error details") {
                        showDetails("Download error", job.errorDetails ?: job.message, copy = true)
                    }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(7) })
                }
                DownloadState.COMPLETE -> Unit
            }
        })
    }

    private fun playlistTitle(playlist: SavedPlaylist) = playlist.title.ifBlank {
        if (playlist.kind == MediaKind.AUDIO) "Audio playlist" else "Video playlist"
    }

    private fun jobTitle(job: DownloadJob) = job.request.title.ifBlank { Uri.parse(job.request.url).host ?: "Saved media" }

    private fun showPlaylistForm(prefill: String) {
        hideKeyboard()
        val fields = column().apply { setPadding(dp(20), dp(10), dp(20), dp(12)) }
        val url = input("YouTube playlist link", PlaylistExtractor.canonicalUrl(prefill).orEmpty(), url = true)
        val name = input("Name (optional)", "")
        var kind = if (page == Page.DOWNLOAD) format else MediaKind.AUDIO
        var video = videoIndex
        var audio = audioIndex
        fields.addView(url)
        fields.gap(8)
        fields.addView(name)
        fields.gap(12)
        fields.addView(text("Save as", 14, strong = true))
        fields.gap(7)
        val quality = button("") {
            chooseQuality(kind, if (kind == MediaKind.AUDIO) audio else video) { index ->
                if (kind == MediaKind.AUDIO) audio = index else video = index
                updateQuality(fields.findViewWithTag("playlist-quality"), kind, index)
            }
        }.apply { tag = "playlist-quality" }
        fields.addView(formatPicker(kind, MediaKind.AUDIO) {
            kind = it
            updateQuality(quality, kind, if (kind == MediaKind.AUDIO) audio else video)
        })
        fields.gap(8)
        fields.addView(quality)
        updateQuality(quality, kind, if (kind == MediaKind.AUDIO) audio else video)
        fields.gap(8)
        fields.addView(text("Use a public or unlisted YouTube playlist.", 13, MUTED))
        val dialog = AlertDialog.Builder(this).setTitle("Add YouTube playlist")
            .setView(ScrollView(this).apply { addView(fields) })
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save and download", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val link = PlaylistExtractor.canonicalUrl(url.text.toString())
                when {
                    link == null -> url.error = "Enter a valid YouTube playlist link"
                    PlaylistExtractor.isLikedVideos(link) ->
                        url.error = "Liked videos is private. Use a public or unlisted playlist for your tracks."
                    else -> if (editStore {
                        val id = store.savePlaylist(link, name.text.toString().trim(), kind,
                            DownloadSettings.height(video), DownloadSettings.audioQuality(audio))
                        store.requestSync(id)
                        startQueue()
                        playlistId = id
                    }) {
                        dialog.dismiss()
                        show(Page.PLAYLISTS)
                    }
                }
            }
        }
        dialog.show()
    }

    private fun showPlaylistActions(playlist: SavedPlaylist) {
        val choices = arrayOf("Open on YouTube", "Remove playlist")
        AlertDialog.Builder(this).setTitle(playlistTitle(playlist)).setItems(choices) { _, index ->
            if (index == 0) open(Intent(Intent.ACTION_VIEW, Uri.parse(playlist.url)), "Could not open YouTube")
            else AlertDialog.Builder(this).setTitle("Remove this playlist?")
                .setMessage("Its downloaded files will stay in your offline library.")
                .setNegativeButton("Keep", null)
                .setPositiveButton("Remove") { _, _ -> editStore { store.removePlaylist(playlist.id) } }.show()
        }.show()
    }

    private fun syncPlaylist(id: Long) = editStore { store.requestSync(id); startQueue() }

    private fun startQueue() {
        try {
            DownloadService.start(this)
        } catch (_: IllegalStateException) {
            toast("Queue saved. Tap Resume queue when you return.")
            return
        }
        if (Build.VERSION.SDK_INT >= 33 && !askedNotifications &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            askedNotifications = true
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 10)
        }
    }

    private fun editStore(action: () -> Unit): Boolean = try {
        action()
        refreshList(force = true)
        true
    } catch (error: Exception) {
        toast(DownloadFailure.summary(DownloadFailure.details(error)))
        false
    }

    private fun playFile(job: DownloadJob, tracks: List<DownloadJob>) {
        val file = job.uri?.let(Uri::parse) ?: return
        if (job.request.kind == MediaKind.AUDIO) {
            try {
                PlaybackService.play(this, tracks.takeIf { it.any { track -> track.id == job.id } } ?: listOf(job), job.id)
            } catch (_: IllegalStateException) {
                toast("Could not start audio playback")
            }
        } else {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(file, job.mimeType ?: "video/mp4")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            open(intent, "No video player could open this file")
        }
    }

    private fun showFileActions(job: DownloadJob) {
        val file = job.uri?.let(Uri::parse) ?: return
        val source = Engine.link(job.request.url)
        val choices = if (source == null) arrayOf("Share file") else arrayOf("Share file", "Open source link")
        AlertDialog.Builder(this).setTitle(jobTitle(job))
            .setItems(choices) { _, index ->
                if (index == 0) {
                    val share = Intent(Intent.ACTION_SEND).apply {
                        type = job.mimeType ?: if (job.request.kind == MediaKind.AUDIO) "audio/mpeg" else "video/mp4"
                        putExtra(Intent.EXTRA_STREAM, file)
                        clipData = ClipData.newUri(contentResolver, jobTitle(job), file)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    open(Intent.createChooser(share, "Share downloaded file"), "Could not share this file")
                } else if (source != null) open(Intent(Intent.ACTION_VIEW, Uri.parse(source)), "Could not open the source link")
            }.show()
    }

    private fun open(intent: Intent, unavailable: String) {
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            toast(unavailable)
        } catch (_: SecurityException) {
            toast(unavailable)
        }
    }

    private fun createMiniPlayer(): LinearLayout {
        miniTitle = text("", 14, strong = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        miniState = text("", 12, MUTED)
        miniToggle = button("Pause") { PlaybackService.toggle(this) }
        mini = column().apply {
            setPadding(dp(12), dp(2), dp(12), dp(6))
            visibility = View.GONE
            addView(row().apply {
                gravity = Gravity.CENTER_VERTICAL
                background = shape(SURFACE, 15, BORDER)
                setPadding(dp(8), dp(4), dp(5), dp(4))
                addView(icon(R.drawable.ic_tab_playlists, ACCENT), LinearLayout.LayoutParams(dp(26), dp(26)))
                addView(column().apply {
                    minimumHeight = dp(48)
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(8), 0, dp(4), 0)
                    background = ripple(SURFACE, 11)
                    isFocusable = true
                    setOnClickListener { showPlayer() }
                    addView(miniTitle)
                    gap(3)
                    addView(miniState)
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(miniToggle)
            })
        }
        return mini
    }

    private data class PlayerDialog(
        val dialog: AlertDialog,
        val title: TextView,
        val time: TextView,
        val seek: SeekBar,
        val previous: Button,
        val toggle: Button,
        val next: Button,
        var dragging: Boolean = false,
    )

    private fun showPlayer() {
        if (PlaybackService.state == null) return
        val title = text("", 23, strong = true)
        val time = text("", 14, MUTED)
        val seek = SeekBar(this).apply { max = 1000; contentDescription = "Playback position" }
        val previous = button("Previous") { PlaybackService.previous(this) }
        val toggle = button("Pause", primary = true) { PlaybackService.toggle(this) }
        val next = button("Next") { PlaybackService.next(this) }
        val content = column().apply {
            setPadding(dp(20), dp(7), dp(20), dp(12))
            addView(title)
            gap(8)
            addView(seek)
            addView(time)
            gap(12)
            addView(row().apply {
                listOf(previous, toggle, next).forEachIndexed { index, button ->
                    addView(button, LinearLayout.LayoutParams(0, -2, 1f).apply { if (index > 0) marginStart = dp(6) })
                }
            })
        }
        val dialog = AlertDialog.Builder(this).setTitle("Now playing").setView(content)
            .setNegativeButton("Stop") { _, _ -> PlaybackService.stop(this) }.setPositiveButton("Close", null).create()
        val details = PlayerDialog(dialog, title, time, seek, previous, toggle, next)
        player = details
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser && !details.dragging) seekTo(progress)
            }
            override fun onStartTrackingTouch(bar: SeekBar) { details.dragging = true }
            override fun onStopTrackingTouch(bar: SeekBar) {
                details.dragging = false
                seekTo(bar.progress)
            }
            private fun seekTo(value: Int) {
                val duration = PlaybackService.state?.durationMs ?: return
                if (duration > 0) PlaybackService.seek(this@MainActivity, duration * value / 1000)
            }
        })
        dialog.setOnDismissListener { if (player === details) player = null }
        dialog.show()
        refreshPlayer()
    }

    private fun refreshPlayer() {
        val state = PlaybackService.state
        mini.visibility = if (state != null && !keyboardVisible) View.VISIBLE else View.GONE
        if (state == null) {
            player?.dialog?.dismiss()
            return
        }
        val verb = if (state.playing) "Pause" else "Play"
        val caption = when {
            state.preparing -> "Loading audio…"
            state.playing -> "Now playing"
            else -> "Paused"
        }
        if (miniTitle.text.toString() != state.title) miniTitle.text = state.title
        if (miniState.text.toString() != caption) miniState.text = caption
        if (miniToggle.text.toString() != verb) miniToggle.text = verb
        miniToggle.isEnabled = !state.preparing
        player?.let {
            if (it.title.text.toString() != state.title) it.title.text = state.title
            it.time.text = "${time(state.positionMs)} / ${time(state.durationMs)}"
            it.previous.isEnabled = state.hasPrevious
            it.next.isEnabled = state.hasNext
            it.toggle.isEnabled = !state.preparing
            it.toggle.text = verb
            it.seek.isEnabled = state.durationMs > 0 && !state.preparing
            if (!it.dragging && state.durationMs > 0) {
                it.seek.progress = (state.positionMs * 1000 / state.durationMs).toInt().coerceIn(0, 1000)
            }
        }
    }

    private fun showAbout() {
        val status = getSharedPreferences("engine", MODE_PRIVATE).getString("updateStatus", "Update checks run automatically on launch")
        val details = buildString {
            appendLine("Tellawy downloader ${BuildConfig.VERSION_NAME}")
            appendLine("Free software under GPLv3, without warranty.")
            appendLine()
            appendLine("Engine: yt-dlp ${Engine.version(this@MainActivity)}")
            appendLine(status)
            appendLine()
            appendLine("Android wrapper: youtubedl-android")
            appendLine("https://github.com/yausername/youtubedl-android")
            appendLine("https://github.com/yt-dlp/yt-dlp")
            appendLine("Media processing: FFmpeg · https://ffmpeg.org")
            appendLine()
            appendLine("Make the accompanying source archive available when sharing the app.")
            appendLine()
            append(assets.open("GPL-3.0.txt").bufferedReader().use { it.readText() })
        }
        showDetails("About Tellawy downloader", details, copy = false)
    }

    private fun showDetails(title: String, message: String, copy: Boolean) {
        val details = text(message, 14).apply {
            setPadding(dp(20), dp(13), dp(20), dp(16))
            setTextIsSelectable(true)
        }
        val dialog = AlertDialog.Builder(this).setTitle(title)
            .setView(ScrollView(this).apply { addView(details) }).setPositiveButton("Close", null)
        if (copy) dialog.setNeutralButton("Copy details") { _, _ ->
            val formatted = "Tellawy downloader ${BuildConfig.VERSION_NAME}\nEngine: ${Engine.version(this)}\nAndroid: ${Build.VERSION.RELEASE}\n\n$message"
            getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Download error", formatted))
            toast("Details copied")
        }
        dialog.show()
    }

    private fun acceptShare(intent: Intent) {
        if (intent.action != Intent.ACTION_SEND) return
        val link = Engine.link(intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()) ?: return
        if (playlistOnly(link)) {
            navigate(Page.PLAYLISTS)
            showPlaylistForm(link)
        } else {
            navigate(Page.DOWNLOAD)
            downloader?.link?.setText(link)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        acceptShare(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("page", page.ordinal)
        outState.putLong("playlist", playlistId ?: -1)
        outState.putString("draft", draft)
        outState.putInt("format", format.ordinal)
        outState.putInt("video", videoIndex)
        outState.putInt("audio", audioIndex)
        outState.putInt("filter", libraryKind?.ordinal ?: -1)
        outState.putBoolean("notifications", askedNotifications)
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        Engine.autoUpdate(applicationContext)
        handler.post(refresh)
    }

    override fun onStop() {
        handler.removeCallbacks(refresh)
        super.onStop()
    }

    override fun onDestroy() {
        cancelPreview()
        inspector.shutdownNow()
        player?.dialog?.dismiss()
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (playlistId != null) {
            playlistId = null
            show(Page.PLAYLISTS)
        } else if (page != Page.DOWNLOAD) navigate(Page.DOWNLOAD)
        else super.onBackPressed()
    }

    private fun qualityIndex(kind: MediaKind) = if (kind == MediaKind.AUDIO) audioIndex else videoIndex

    private fun qualityOptions(kind: MediaKind) = if (kind == MediaKind.AUDIO) DownloadSettings.audioLabels else DownloadSettings.videoLabels

    private fun chooseQuality(kind: MediaKind, selected: Int, select: (Int) -> Unit) {
        AlertDialog.Builder(this)
            .setTitle(if (kind == MediaKind.AUDIO) "MP3 bitrate" else "Maximum MP4 resolution")
            .setSingleChoiceItems(qualityOptions(kind).toTypedArray(), selected) { dialog, index ->
                select(index)
                dialog.dismiss()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun updateQuality(button: Button, kind: MediaKind, index: Int) {
        val name = if (kind == MediaKind.AUDIO) "Bitrate" else "Max resolution"
        button.text = "$name  ·  ${qualityOptions(kind)[index]}  ▾"
    }

    private fun formatPicker(initial: MediaKind, first: MediaKind, select: (MediaKind) -> Unit): LinearLayout {
        val options = listOf(first, if (first == MediaKind.VIDEO) MediaKind.AUDIO else MediaKind.VIDEO)
        val row = row()
        val choices = options.mapIndexed { index, kind ->
            val label = if (kind == MediaKind.AUDIO) "MP3\nAudio" else "MP4\nVideo"
            val choice = button(label) {}.apply {
                minimumHeight = dp(65)
                contentDescription = label.replace('\n', ' ')
                styleFormat(this, kind, initial == kind)
            }
            row.addView(choice, LinearLayout.LayoutParams(0, -2, 1f).apply { if (index > 0) marginStart = dp(8) })
            choice
        }
        choices.forEachIndexed { index, choice ->
            choice.setOnClickListener {
                choices.forEachIndexed { position, view -> styleFormat(view, options[position], position == index) }
                select(options[index])
            }
        }
        return row
    }

    private fun styleFormat(button: Button, kind: MediaKind, selected: Boolean) {
        val tint = if (kind == MediaKind.AUDIO) ACCENT else VIOLET
        button.isSelected = selected
        button.setTextColor(if (selected) tint else MUTED)
        button.background = ripple(if (selected) ACTIVE else SURFACE, 14, if (selected) tint else BORDER)
    }

    private fun heading(title: String) = text(title, 35, strong = true).apply {
        letterSpacing = -0.045f
        isAccessibilityHeading = true
    }

    private fun text(value: String, size: Int, color: Int = TEXT, strong: Boolean = false) = TextView(this).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(color)
        typeface = Typeface.create(if (strong) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
        includeFontPadding = false
        setLineSpacing(dp(2).toFloat(), 1f)
    }

    private fun button(label: String, primary: Boolean = false, tap: () -> Unit) = Button(this).apply {
        text = label
        textSize = if (primary) 15f else 14f
        isAllCaps = false
        minHeight = dp(48)
        minimumHeight = dp(48)
        minWidth = 0
        minimumWidth = 0
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setPadding(dp(10), dp(5), dp(10), dp(5))
        val enabled = intArrayOf(android.R.attr.state_enabled)
        setTextColor(ColorStateList(arrayOf(enabled, intArrayOf()), intArrayOf(if (primary) INK else TEXT, MUTED)))
        background = StateListDrawable().apply {
            addState(enabled, ripple(if (primary) ACCENT else CONTROL, 13, if (primary) null else BORDER))
            addState(intArrayOf(), shape(SURFACE, 13, BORDER))
        }
        setOnClickListener { tap() }
    }

    private fun icon(drawable: Int, tint: Int) = ImageView(this).apply {
        setImageResource(drawable)
        imageTintList = ColorStateList.valueOf(tint)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun input(hint: String, value: String, url: Boolean = false) = EditText(this).apply {
        this.hint = hint
        setText(value)
        setTextColor(TEXT)
        setHintTextColor(MUTED)
        textSize = 15f
        setSingleLine()
        inputType = InputType.TYPE_CLASS_TEXT or if (url) InputType.TYPE_TEXT_VARIATION_URI else InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        minHeight = dp(48)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        background = shape(INPUT, 12, BORDER)
        if (url) textDirection = View.TEXT_DIRECTION_LTR
    }

    private fun progress() = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 100
        progressTintList = ColorStateList.valueOf(ACCENT)
        progressBackgroundTintList = ColorStateList.valueOf(BORDER)
        indeterminateTintList = ColorStateList.valueOf(ACCENT)
    }

    private fun card() = column().apply {
        background = shape(SURFACE, 16, BORDER)
        setPadding(dp(14), dp(13), dp(14), dp(13))
    }

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    private fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

    private fun LinearLayout.gap(size: Int) {
        addView(View(this@MainActivity), LinearLayout.LayoutParams(dp(1), dp(size)))
    }

    private fun shape(fill: Int, radius: Int, border: Int? = null) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radius).toFloat()
        if (border != null) setStroke(dp(1), border)
    }

    private fun ripple(fill: Int, radius: Int, border: Int? = null) =
        RippleDrawable(ColorStateList.valueOf(0x30FFFFFF), shape(fill, radius, border), null)

    private fun EditText.changed(action: (String) -> Unit) {
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { action(s.toString()) }
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    private fun hideKeyboard() {
        getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(body.windowToken, 0)
    }

    private fun clipboardText(): String {
        val clip = getSystemService(ClipboardManager::class.java)?.primaryClip
        return if (clip != null && clip.itemCount > 0) clip.getItemAt(0).coerceToText(this).toString() else ""
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private fun time(ms: Long): String {
        val seconds = ms.coerceAtLeast(0) / 1000
        return if (seconds >= 3600) "%d:%02d:%02d".format(Locale.US, seconds / 3600, seconds / 60 % 60, seconds % 60)
        else "%d:%02d".format(Locale.US, seconds / 60, seconds % 60)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()

    private companion object {
        val BG = 0xFF101719.toInt()
        val SURFACE = 0xFF182326.toInt()
        val INPUT = 0xFF111A1C.toInt()
        val CONTROL = 0xFF222F31.toInt()
        val BORDER = 0xFF344448.toInt()
        val ACTIVE = 0xFF26342D.toInt()
        val INK = 0xFF182117.toInt()
        val TEXT = 0xFFF0F5EF.toInt()
        val MUTED = 0xFFB4C3BF.toInt()
        val ACCENT = 0xFFD2F886.toInt()
        val VIOLET = 0xFFC6BDFC.toInt()
        val ERROR = 0xFFFFADA2.toInt()
    }
}
