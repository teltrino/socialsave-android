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
import android.graphics.Bitmap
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
import android.text.format.Formatter
import android.view.DragEvent
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.sahab.downloader.core.download.QueueDownloads
import com.sahab.downloader.core.media.DownloadLinks
import com.sahab.downloader.core.media.DownloadState
import com.sahab.downloader.core.media.MediaKind
import com.sahab.downloader.core.media.MediaRequest
import com.sahab.downloader.core.media.SocialCookiePlatform
import com.sahab.downloader.core.spotify.SpotifyLink
import com.sahab.downloader.core.spotify.SpotifyLinkKind
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.Future

class MainActivity : Activity() {
    private enum class Page(val label: String, val icon: Int) {
        DOWNLOAD("YouTube", R.drawable.ic_tab_download),
        PLAYLISTS("Playlists", R.drawable.ic_tab_playlists),
        QUEUE("Queue", R.drawable.ic_tab_queue),
        LIBRARY("Library", R.drawable.ic_tab_library),
        SOCIAL("Social", R.drawable.ic_tab_social),
        FOLDERS("Folders", R.drawable.ic_tab_library),
        SPOTIFY("Spotify", R.drawable.ic_tab_spotify),
    }

    private enum class QueueFilter(val label: String) {
        ALL("All"), ACTIVE("Active"), HISTORY("History"),
    }

    private val queueDownloads by lazy { QueueDownloads(store) }
    private val store by lazy { DownloadStore.get(applicationContext) }
    private val bookmarks by lazy { androidPlaybackBookmarks(applicationContext) }
    private val files by lazy { LibraryMedia(applicationContext) }
    private val archives by lazy { PlaylistArchive(applicationContext) }
    private val socialCookies by lazy { SocialCookies(applicationContext) }
    private val displayTypeface by lazy { resources.getFont(R.font.tellawy_display) }
    private val handler = Handler(Looper.getMainLooper())
    private val inspector = Executors.newSingleThreadExecutor()
    private var inspection: Future<*>? = null
    private var scheduledPreview: Runnable? = null
    private var generation = 0
    private var resultUrl: String? = null
    private var preview: MediaPreview? = null
    private var previewArtwork: Bitmap? = null
    private var previewError: String? = null
    private var previewLoading = false

    private var page = Page.DOWNLOAD
    private var playlistId: Long? = null
    private var folderId: Long? = null
    private val selectedFiles = linkedSetOf<Long>()
    private var draft = ""
    private var socialDraft = ""
    private var spotifyDraft = ""
    private var pendingCookiePlatform: SocialCookiePlatform? = null
    private var format = MediaKind.VIDEO
    private var videoIndex = 0
    private var audioIndex = 0
    private var libraryKind: MediaKind? = null
    private var libraryQuery = ""
    private var queueFilter = QueueFilter.ALL
    private var askedNotifications = false
    private var lastRevision = -1L
    private var serviceActive = false
    private var keyboardVisible = false

    private lateinit var body: FrameLayout
    private lateinit var nav: LinearLayout
    private val nowPlaying by lazy { NowPlayingPanel(this, ::showPlaylistOrder) }
    private var downloader: DownloadViews? = null
    private var socialLink: EditText? = null
    private var spotifyLink: EditText? = null
    private var refreshSocialSession: (() -> Unit)? = null
    private var list: ListViews? = null
    private var libraryProgress: AlertDialog? = null

    private data class DownloadViews(
        val link: EditText, val preview: LinearLayout, val art: ImageView, val title: TextView, val metadata: TextView,
        val details: Button, val output: View, val download: Button, val playlist: Button,
    )

    private data class ListViews(
        val title: TextView, val summary: TextView, val action: Button?, val play: View?, val options: View?,
        val adapter: Rows, val items: ListView, val resume: Button?,
        val selection: LinearLayout?, val selectionCount: TextView?, val selectionAll: Button?, val regularActions: View?,
    )

    private val refresh = object : Runnable {
        override fun run() {
            refreshList()
            nowPlaying.refresh(keyboardVisible)
            handler.postDelayed(this, 650)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.let {
            page = Page.entries.getOrElse(it.getInt("page")) { Page.DOWNLOAD }
            playlistId = it.getLong("playlist", -1).takeIf { id -> id >= 0 }
            folderId = it.getLong("folder", -1).takeIf { id -> id >= 0 }
            it.getLongArray("selectedFiles")?.forEach(selectedFiles::add)
            draft = it.getString("draft").orEmpty()
            socialDraft = it.getString("socialDraft").orEmpty()
            spotifyDraft = it.getString("spotifyDraft").orEmpty()
            pendingCookiePlatform = it.getString("cookiePlatform")?.let { name ->
                SocialCookiePlatform.entries.firstOrNull { platform -> platform.name == name }
            }
            format = MediaKind.entries.getOrElse(it.getInt("format")) { MediaKind.VIDEO }
            videoIndex = it.getInt("video")
            audioIndex = it.getInt("audio")
            libraryKind = MediaKind.entries.getOrNull(it.getInt("filter", -1))
            libraryQuery = it.getString("libraryQuery").orEmpty()
            queueFilter = QueueFilter.entries.getOrElse(it.getInt("queueFilter")) { QueueFilter.ALL }
            askedNotifications = it.getBoolean("notifications")
        }
        window.setDecorFitsSystemWindows(false)
        val root = FrameLayout(this).apply { setBackgroundColor(BG) }
        val shell = column().apply { layoutDirection = View.LAYOUT_DIRECTION_LTR }
        root.addView(shell, FrameLayout.LayoutParams(-1, -1, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        val brandHeader = row().apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24), dp(3), dp(14), dp(3))
            addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.tellawy_mark)
                scaleType = ImageView.ScaleType.FIT_CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(27), dp(27)).apply { marginEnd = dp(10) })
            addView(text("Tellawy", 23, strong = true).apply {
                typeface = displayTypeface
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(iconControl(TellawySymbol.INFO, "About Tellawy") { showAbout() })
        }
        val headerDivider = rule()
        shell.addView(brandHeader)
        shell.addView(headerDivider)
        body = FrameLayout(this).apply { isFocusableInTouchMode = true }
        shell.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        shell.addView(nowPlaying.miniView)
        shell.addView(rule())
        nav = row().apply {
            setPadding(dp(12), dp(2), dp(12), dp(2))
            setBackgroundColor(SURFACE)
        }
        shell.addView(nav)
        setContentView(root)
        fun fitShell() {
            if (root.width == 0) return
            val width = minOf(dp(700), root.width - root.paddingLeft - root.paddingRight).coerceAtLeast(1)
            if (shell.layoutParams.width != width) {
                shell.layoutParams = shell.layoutParams.apply { this.width = width }
            }
        }
        root.setOnApplyWindowInsetsListener { view, insets ->
            val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val ime = insets.getInsets(WindowInsets.Type.ime())
            view.setPadding(safe.left, safe.top, safe.right, maxOf(safe.bottom, ime.bottom))
            keyboardVisible = insets.isVisible(WindowInsets.Type.ime())
            val chromeVisibility = if (keyboardVisible) View.GONE else View.VISIBLE
            brandHeader.visibility = chromeVisibility
            headerDivider.visibility = chromeVisibility
            nav.visibility = chromeVisibility
            nowPlaying.refresh(keyboardVisible)
            fitShell()
            insets
        }
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fitShell() }
        show(page)
        if (savedInstanceState == null) acceptShare(intent)
    }

    private fun navigate(destination: Page) {
        if (destination == page && playlistId == null && folderId == null && selectedFiles.isEmpty()) return
        hideKeyboard()
        playlistId = null
        folderId = null
        selectedFiles.clear()
        show(destination)
    }

    private fun show(destination: Page) {
        if (destination != Page.DOWNLOAD && downloader != null) cancelPreview()
        if (destination != page) {
            selectedFiles.clear()
            if (destination != Page.FOLDERS) folderId = null
            if (destination != Page.PLAYLISTS) playlistId = null
        }
        page = destination
        body.removeAllViews()
        downloader = null
        socialLink = null
        spotifyLink = null
        refreshSocialSession = null
        list = null
        val screen = when (page) {
            Page.DOWNLOAD -> downloadScreen()
            Page.SOCIAL -> socialScreen()
            Page.SPOTIFY -> spotifyScreen()
            Page.PLAYLISTS, Page.QUEUE, Page.LIBRARY, Page.FOLDERS -> listScreen()
        }
        body.addView(screen, FrameLayout.LayoutParams(-1, -1))
        body.requestFocus()
        nav.removeAllViews()
        listOf(Page.DOWNLOAD, Page.SOCIAL, Page.SPOTIFY, Page.PLAYLISTS, Page.QUEUE, Page.LIBRARY).forEach { tab ->
            val selected = tab == page || (tab == Page.LIBRARY && page == Page.FOLDERS)
            val tint = if (selected) ACCENT else MUTED
            nav.addView(column().apply {
                gravity = Gravity.CENTER
                minimumHeight = dp(58)
                setPadding(dp(2), dp(3), dp(2), dp(3))
                background = ripple(SURFACE, 10)
                isFocusable = true
                isSelected = selected
                contentDescription = tab.label
                setOnClickListener { navigate(tab) }
                addView(icon(tab.icon, tint).apply {
                    setPadding(dp(12), dp(4), dp(12), dp(4))
                    background = shape(if (selected) ACTIVE else SURFACE, 8)
                }, LinearLayout.LayoutParams(dp(46), dp(28)))
                gap(2)
                addView(text(tab.label, 12, tint, selected).apply {
                    gravity = Gravity.CENTER
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                })
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        refreshList(force = true)
    }

    private fun downloadScreen(): ScrollView {
        val content = column().apply { setPadding(dp(24), dp(25), dp(24), dp(28)) }
        content.addView(heading("Save from YouTube"))
        content.gap(6)
        content.addView(text("Keep a video or audio file for offline use.", 15, MUTED))
        content.gap(25)
        val link = addLinkField(content, "Media link", draft)
        val title = text("", 17, strong = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        val metadata = text("", 14, MUTED).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END }
        val details = quietButton("View details") { showDetails("Preview error", previewError.orEmpty(), copy = true) }
        val artwork = ImageView(this).apply {
            background = shape(INPUT, 7)
            clipToOutline = true
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val previewBox = column().apply {
            setPadding(dp(12), dp(11), dp(12), dp(10))
            background = shape(CONTROL, 10)
            addView(row().apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(artwork, LinearLayout.LayoutParams(dp(76), dp(53)).apply { marginEnd = dp(10) })
                addView(column().apply {
                    addView(title)
                    gap(4)
                    addView(metadata)
                }, LinearLayout.LayoutParams(0, -2, 1f))
            })
            addView(details, LinearLayout.LayoutParams(-2, -2))
        }
        content.addView(previewBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        val output = column()
        output.gap(24)
        output.addView(text("Save as", 15, strong = true))
        output.gap(8)
        val quality = lineButton("") {
            chooseQuality(format, qualityIndex(format)) { index ->
                if (format == MediaKind.AUDIO) audioIndex = index else videoIndex = index
                updateQuality(content.findViewWithTag("single-quality"), format, index)
            }
        }.apply { tag = "single-quality" }
        output.addView(formatPicker(format, MediaKind.VIDEO) {
            format = it
            updateQuality(quality, format, qualityIndex(format))
            renderPreview()
        })
        output.gap(8)
        output.addView(quality)
        content.addView(output)
        updateQuality(quality, format, qualityIndex(format))
        content.gap(16)
        val download = button("Download", primary = true) { queueSingle() }
        content.addView(download)
        content.gap(8)
        val playlist = button("Set up new playlist") { showPlaylistForm(draft) }
        content.addView(playlist)
        downloader = DownloadViews(link, previewBox, artwork, title, metadata, details, output, download, playlist)
        link.changed { draft = it; schedulePreview() }
        schedulePreview()
        return ScrollView(this).apply {
            isFillViewport = true
            isFocusableInTouchMode = true
            addView(content)
        }
    }

    private fun socialScreen(): ScrollView {
        val content = column().apply { setPadding(dp(24), dp(25), dp(24), dp(28)) }
        content.addView(heading("Save a social video"))
        content.gap(6)
        content.addView(text("Paste a video link from Facebook, Instagram, TikTok, or X.", 15, MUTED))
        content.gap(25)
        val link = addLinkField(content, "Social video link", socialDraft)
        socialLink = link
        content.gap(16)
        val download = button("Download MP4", primary = true) {
            val url = Engine.link(socialDraft) ?: return@button
            val spotify = SpotifyLink.parse(url)
            when {
                spotify != null -> showLink(Page.SPOTIFY, spotify.url)
                DownloadLinks.isYouTube(url) -> showLink(Page.DOWNLOAD, url)
                else -> enqueueSingle(DownloadLinks.socialVideo(url), url)
            }
        }
        content.addView(download)
        val useSession = button("Download with session") {
            val url = Engine.link(socialDraft) ?: return@button
            val platform = SocialCookiePlatform.forUrl(url) ?: return@button
            val sessionId = socialCookies.sessionId(platform)
            if (sessionId == null) {
                toast("Import a session for ${platform.label} first")
                refreshSocialSession?.invoke()
                return@button
            }
            enqueueSingle(DownloadLinks.socialVideo(url).copy(socialSessionId = sessionId), url)
        }
        content.addView(useSession, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        content.addView(quietButton("Browser cookies") { showCookiePlatforms() }, LinearLayout.LayoutParams(-2, -2))
        fun updateAction() {
            val url = Engine.link(socialDraft)
            download.isEnabled = url != null
            download.text = when {
                url != null && SpotifyLink.parse(url) != null -> "Open Spotify tab"
                url != null && DownloadLinks.isYouTube(url) -> "Open YouTube tab"
                else -> "Download MP4"
            }
            val platform = url?.let(SocialCookiePlatform::forUrl)
            val available = platform != null && socialCookies.sessionId(platform) != null
            useSession.visibility = if (available) View.VISIBLE else View.GONE
            if (platform != null) useSession.text = "Download with ${platform.label} session"
        }
        link.changed { socialDraft = it; updateAction() }
        refreshSocialSession = ::updateAction
        updateAction()
        return ScrollView(this).apply {
            isFillViewport = true
            isFocusableInTouchMode = true
            addView(content)
        }
    }

    private fun spotifyScreen(): ScrollView {
        val content = column().apply { setPadding(dp(24), dp(25), dp(24), dp(28)) }
        content.addView(heading("Spotify Download"))
        content.gap(6)
        content.addView(text("Paste a public Spotify track or playlist link.", 15, MUTED))
        content.gap(25)
        val link = addLinkField(content, "Spotify link", spotifyDraft) { SpotifyLink.fromText(it)?.url }
        spotifyLink = link
        content.gap(16)
        val download = button("Download MP3", primary = true) {
            val source = SpotifyLink.fromText(spotifyDraft) ?: return@button
            if (source.kind == SpotifyLinkKind.TRACK) {
                enqueueSingle(MediaRequest(source.url, "Spotify track", MediaKind.AUDIO, height = 0))
            } else enqueueSpotifyPlaylist(source)
        }
        content.addView(download)
        content.gap(12)
        content.addView(text(
            "Audio is matched on YouTube and saved as MP3. Playlists use the tracks visible in Spotify’s public preview.",
            14, MUTED,
        ))
        fun updateAction() {
            val source = SpotifyLink.fromText(spotifyDraft)
            download.isEnabled = source != null
            download.text = if (source?.kind == SpotifyLinkKind.PLAYLIST) "Download playlist" else "Download MP3"
        }
        link.changed { spotifyDraft = it; updateAction() }
        updateAction()
        return ScrollView(this).apply {
            isFillViewport = true
            isFocusableInTouchMode = true
            addView(content)
        }
    }

    private fun enqueueSpotifyPlaylist(source: SpotifyLink) {
        var id = 0L
        if (!editStore {
            id = store.savePlaylist(source.url, "", MediaKind.AUDIO, height = 0, audioQuality = "0")
            store.requestSync(id)
        }) return
        clearQueuedLink(source.url)
        hideKeyboard()
        playlistId = id
        show(Page.PLAYLISTS)
        editStore { startQueue() }
    }

    private fun showCookiePlatforms() {
        val platforms = SocialCookiePlatform.entries
        val options = platforms.map { platform ->
            if (socialCookies.sessionId(platform) == null) platform.label else "${platform.label} · Session saved"
        }
        AlertDialog.Builder(this).setTitle("Browser cookies")
            .setItems(options.toTypedArray()) { _, index -> showCookieSettings(platforms[index]) }
            .setNegativeButton("Close", null).show()
    }

    private fun showCookieSettings(platform: SocialCookiePlatform) {
        val dialog = AlertDialog.Builder(this).setTitle("${platform.label} session")
            .setMessage("Import a Netscape cookies file from your own browser session. Tellawy keeps the ${platform.label} cookies on this device and uses them when you choose a session download.")
            .setNegativeButton("Close", null).setPositiveButton("Import file") { _, _ ->
                pendingCookiePlatform = platform
                pickDocument(PICK_SOCIAL_COOKIES, Intent(Intent.ACTION_OPEN_DOCUMENT).apply { type = "*/*" })
            }
        if (socialCookies.sessionId(platform) != null) dialog.setNeutralButton("Remove session") { _, _ ->
            libraryWork("Removing session…", { socialCookies.removeSession(platform) }) {
                refreshSocialSession?.invoke()
                toast("${platform.label} session removed")
            }
        }
        dialog.show()
    }

    private fun addLinkField(
        content: LinearLayout,
        label: String,
        value: String,
        linkFromClipboard: (String) -> String? = Engine::link,
    ): EditText {
        content.addView(text(label, 15, strong = true))
        content.gap(8)
        val link = input("https://", value, url = true).apply {
            background = null
            setPadding(dp(2), dp(10), dp(2), dp(10))
            contentDescription = label
        }
        content.addView(row().apply {
            gravity = Gravity.CENTER_VERTICAL
            background = shape(SURFACE, 12, BORDER)
            setPadding(dp(8), 0, dp(4), 0)
            addView(TellawyGlyph(this@MainActivity, TellawySymbol.LINK, MUTED), LinearLayout.LayoutParams(dp(34), dp(48)))
            addView(link, LinearLayout.LayoutParams(0, -2, 1f))
            addView(quietButton("Paste") {
                val shared = linkFromClipboard(clipboardText())
                if (shared == null) toast("No media link in your clipboard") else link.setText(shared)
            })
        })
        return link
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
        previewArtwork = null
        previewError = null
        if (link != null && SpotifyLink.parse(link) == null && !playlistOnly(link) && !DownloadLinks.isSocial(link)) {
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
                    if (result.isSuccess && !Thread.currentThread().isInterrupted) {
                        val art = PreviewArtwork.load(link)
                        if (art != null) handler.post {
                            if (!isDestroyed && token == generation) {
                                previewArtwork = art
                                renderPreview()
                            }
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
        val social = link != null && DownloadLinks.isSocial(link)
        val spotify = SpotifyLink.fromText(draft) != null
        val info = preview
        val error = previewError
        views.preview.visibility = if (link == null || directPlaylist || social || spotify) View.GONE else View.VISIBLE
        if (previewArtwork == null) {
            views.art.setImageDrawable(null)
            views.art.visibility = View.GONE
        } else {
            views.art.setImageBitmap(previewArtwork)
            views.art.visibility = View.VISIBLE
        }
        views.output.visibility = if (directPlaylist || social || spotify) View.GONE else View.VISIBLE
        views.playlist.visibility = if (social || spotify) View.GONE else View.VISIBLE
        views.details.visibility = if (error == null) View.GONE else View.VISIBLE
        views.download.visibility = if (directPlaylist) View.GONE else View.VISIBLE
        views.download.isEnabled = link != null || spotify
        views.download.text = when {
            spotify -> "Open Spotify tab"
            social -> "Open Social tab"
            format == MediaKind.AUDIO -> "Download MP3"
            else -> "Download MP4"
        }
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
        YouTubePlaylistLink.canonicalUrl(link) != null && YouTubeLink.videoId(link) == null

    private fun queueSingle() {
        SpotifyLink.fromText(draft)?.let { spotify ->
            showLink(Page.SPOTIFY, spotify.url)
            return
        }
        val link = Engine.link(draft) ?: return
        if (DownloadLinks.isSocial(link)) {
            showLink(Page.SOCIAL, link)
            return
        }
        if (playlistOnly(link)) {
            showPlaylistForm(link)
            return
        }
        val title = preview?.title?.takeIf { resultUrl == link }.orEmpty()
        enqueueSingle(MediaRequest(link, title, format, DownloadSettings.height(videoIndex), DownloadSettings.audioQuality(audioIndex)))
    }

    private fun enqueueSingle(request: MediaRequest, submittedLink: String = request.url) {
        if (!editStore { queueDownloads.enqueue(request) }) return
        clearQueuedLink(submittedLink)
        queueFilter = QueueFilter.ALL
        navigate(Page.QUEUE)
        editStore { startQueue() }
    }

    private fun clearQueuedLink(link: String, isPlaylist: Boolean = false) {
        fun matches(value: String): Boolean = when {
            isPlaylist -> YouTubePlaylistLink.canonicalUrl(value) == link
            SpotifyLink.parse(link) != null -> SpotifyLink.fromText(value)?.url == link
            else -> Engine.link(value) == link
        }
        if (matches(draft)) {
            draft = ""
            downloader?.link?.setText("")
        }
        if (matches(socialDraft)) {
            socialDraft = ""
            socialLink?.setText("")
        }
        if (matches(spotifyDraft)) {
            spotifyDraft = ""
            spotifyLink?.setText("")
        }
    }

    private fun listScreen(): View {
        val view = column().apply {
            setPadding(dp(24), dp(19), dp(24), 0)
            isFocusableInTouchMode = true
        }
        val selected = playlistId
        val folder = folderId
        if (page == Page.PLAYLISTS && selected != null) {
            view.addView(quietButton("‹   Playlists") { playlistId = null; show(Page.PLAYLISTS) },
                LinearLayout.LayoutParams(-2, -2))
        }
        if (page == Page.FOLDERS) {
            view.addView(quietButton(if (folder == null) "‹   Library" else "‹   Folders") {
                if (folder == null) navigate(Page.LIBRARY) else navigate(Page.FOLDERS)
            }, LinearLayout.LayoutParams(-2, -2))
        }
        val title = heading(when (page) {
            Page.PLAYLISTS -> if (selected == null) "Playlists" else ""
            Page.QUEUE -> "Queue"
            Page.LIBRARY -> "Library"
            Page.FOLDERS -> if (folder == null) "Folders" else ""
            Page.DOWNLOAD, Page.SOCIAL, Page.SPOTIFY -> error("Link entry uses its own screen")
        })
        val options = when (page) {
            Page.PLAYLISTS -> if (selected == null) {
                iconControl(TellawySymbol.ADD, "Add playlist", filled = true) { showPlaylistSource() }
            } else iconControl(TellawySymbol.MORE, "Playlist options") { anchor ->
                store.playlists().firstOrNull { it.id == selected }?.let { showPlaylistActions(it, anchor) }
            }
            Page.QUEUE -> iconControl(TellawySymbol.MORE, "Queue options", tap = ::showQueueOptions)
            Page.LIBRARY -> iconControl(TellawySymbol.MORE, "Library options") { anchor ->
                showActions(anchor, listOf(
                    "Manage storage" to ::showLibraryStorage,
                    "Back up library" to ::chooseBackup,
                    "Restore backup" to ::chooseRestore,
                    "Open Android Downloads" to ::openAndroidDownloads,
                ))
            }
            Page.FOLDERS -> if (folder == null) {
                iconControl(TellawySymbol.ADD, "Create folder", filled = true) { folderForm() }
            } else iconControl(TellawySymbol.MORE, "Folder options") { anchor ->
                store.folders().firstOrNull { it.id == folder }?.let { showFolderActions(it, anchor) }
            }
            Page.DOWNLOAD, Page.SOCIAL, Page.SPOTIFY -> null
        }
        view.addView(row().apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(title, LinearLayout.LayoutParams(0, -2, 1f))
            if (page == Page.PLAYLISTS && selected == null) addView(iconControl(TellawySymbol.MORE, "Library backup options") { anchor ->
                showActions(anchor, listOf("Back up library" to ::chooseBackup, "Restore backup" to ::chooseRestore))
            })
            if (options != null) addView(options)
        })
        val summary = text("", 14, MUTED)
        if (page == Page.QUEUE || selected != null || folder != null) {
            view.gap(3)
            view.addView(summary)
        }
        if (page == Page.QUEUE) {
            view.gap(12)
            view.addView(filterRail(QueueFilter.entries.map { it.label }, queueFilter.ordinal) {
                queueFilter = QueueFilter.entries[it]
                refreshList(force = true)
                list?.items?.setSelection(0)
            })
        }
        if (page == Page.LIBRARY) {
            view.gap(12)
            view.addView(librarySearch())
            view.gap(8)
            val kinds = listOf(null, MediaKind.AUDIO, MediaKind.VIDEO)
            view.addView(filterRail(listOf("All", "Audio", "Video"), kinds.indexOf(libraryKind)) {
                libraryKind = kinds[it]
                refreshList(force = true)
                list?.items?.setSelection(0)
            })
        }
        val action = when {
            page == Page.QUEUE -> quietButton("Resume queue") { editStore { startQueue() } }
            page == Page.LIBRARY -> quietButton("Import files", tap = ::chooseImport)
            folder != null -> quietButton("Add files") { showAddFolderFiles(folder) }
            selected != null -> quietButton("Add files") {
                val playlist = store.playlists().firstOrNull { it.id == selected } ?: return@quietButton
                if (playlist.isLocal) showAddFiles(playlist) else syncPlaylist(selected)
            }
            else -> null
        }
        val play = if (selected != null || folder != null || page == Page.LIBRARY) {
            quietButton("▶   Play all") {
                val jobs = when {
                    selected != null -> store.playlistJobs(selected)
                    folder != null -> store.folderJobs(folder)
                    else -> libraryJobs()
                }
                val tracks = audioTracks(jobs)
                (tracks.firstOrNull() ?: jobs.firstOrNull(::isReady))?.let { playFile(it, tracks, selected) }
            }
        } else null
        val regularActions = if (play != null || action != null) {
            row().apply {
                gravity = Gravity.CENTER_VERTICAL
                if (page == Page.LIBRARY) {
                    listOfNotNull(play, action, quietButton("Folders") { navigate(Page.FOLDERS) }).forEach {
                        addView(it, LinearLayout.LayoutParams(0, -2, 1f))
                    }
                } else {
                    if (play != null) addView(play)
                    if (action != null) addView(action)
                }
            }.also(view::addView)
        } else null
        val resume = if (page == Page.LIBRARY) quietButton("Continue playback") {
            val job = store.savedJob(bookmarks.latest()) ?: return@quietButton
            playFile(job, audioTracks(store.savedJobs()))
        }.apply {
            visibility = View.GONE
            view.addView(this, LinearLayout.LayoutParams(-2, -2))
        } else null
        val selectionCount = text("", 15, strong = true)
        val selectionAll = quietButton("Select all") {
            val candidates = list?.adapter?.selectableFiles().orEmpty()
            selectedFiles.addAll(candidates.map(DownloadJob::id))
            refreshList(force = true)
        }
        val selection = if (page == Page.LIBRARY || folder != null || selected != null) row().apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(50)
            background = shape(CONTROL, 10)
            addView(iconControl(TellawySymbol.CLOSE, "Clear selection") { clearSelection() })
            addView(selectionCount, LinearLayout.LayoutParams(0, -2, 1f))
            addView(selectionAll)
            addView(iconControl(TellawySymbol.MORE, "Selected file actions", tap = ::showSelectionActions))
            visibility = View.GONE
            view.addView(this)
        } else null
        view.gap(7)
        val adapter = Rows()
        val items = ListView(this).apply {
            divider = null
            itemsCanFocus = true
            setPadding(0, 0, 0, dp(10))
            clipToPadding = false
            this.adapter = adapter
        }
        view.addView(items, LinearLayout.LayoutParams(-1, 0, 1f))
        list = ListViews(title, summary, action, play, options, adapter, items, resume,
            selection, selectionCount, selectionAll, regularActions)
        view.requestFocus()
        return view
    }

    private fun librarySearch(): View = row().apply {
        gravity = Gravity.CENTER_VERTICAL
        background = shape(SURFACE, 12, BORDER)
        setPadding(dp(5), 0, dp(3), 0)
        addView(TellawyGlyph(this@MainActivity, TellawySymbol.SEARCH, MUTED, 20),
            LinearLayout.LayoutParams(dp(37), dp(48)))
        val query = input("Search your downloads", libraryQuery).apply {
            contentDescription = "Search your downloads"
            background = null
            setPadding(dp(2), dp(7), dp(2), dp(7))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener { _, action, _ ->
                if (action != android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) return@setOnEditorActionListener false
                hideKeyboard()
                clearFocus()
                true
            }
        }
        addView(query, LinearLayout.LayoutParams(0, -2, 1f))
        val clear = iconControl(TellawySymbol.CLOSE, "Clear search") { query.text.clear() }.apply {
            visibility = if (libraryQuery.isEmpty()) View.INVISIBLE else View.VISIBLE
        }
        addView(clear)
        query.changed {
            libraryQuery = it
            clear.visibility = if (it.isEmpty()) View.INVISIBLE else View.VISIBLE
            refreshList(force = true)
            list?.items?.setSelection(0)
        }
    }

    private fun refreshList(force: Boolean = false) {
        val views = list ?: return
        val rev = store.revision
        val active = DownloadService.active
        if (!force && rev == lastRevision && active == serviceActive) return
        lastRevision = rev
        serviceActive = active
        var playableTracks = emptyList<DownloadJob>()
        var displayedPlaylist: SavedPlaylist? = null
        val rows = when (page) {
            Page.PLAYLISTS -> {
                val id = playlistId
                if (id == null) store.playlists().map(Row::Playlist).ifEmpty {
                    listOf(Row.Empty("No playlists yet", "Create a playlist from your downloads or link one from YouTube."))
                } else {
                    val playlist = store.playlists().firstOrNull { it.id == id }
                    if (playlist == null) {
                        playlistId = null
                        show(Page.PLAYLISTS)
                        return
                    }
                    displayedPlaylist = playlist
                    val jobs = store.playlistJobs(id)
                    val ready = jobs.count { it.state == DownloadState.COMPLETE }
                    val tracks = audioTracks(jobs)
                    playableTracks = tracks
                    views.play?.visibility = if (tracks.isEmpty()) View.GONE else View.VISIBLE
                    views.title.text = playlistTitle(playlist)
                    views.summary.text = if (playlist.isLocal) {
                        if (jobs.size == 1) "1 offline file" else "${jobs.size} offline files"
                    } else {
                        listOf("$ready of ${jobs.size} offline", playlist.message)
                            .filter(String::isNotBlank).joinToString("\n")
                    }
                    views.action?.apply {
                        isEnabled = !playlist.syncing
                        text = when {
                            playlist.isLocal -> "Add files"
                            playlist.syncing -> "Checking playlist…"
                            playlist.kind == MediaKind.AUDIO -> "Update offline"
                            else -> "Download videos"
                        }
                    }
                    jobs.map(Row::Media).ifEmpty {
                        listOf(Row.Empty(
                            "No offline items",
                            if (playlist.isLocal) "Choose files from your downloads." else "Sync the playlist to queue its available items.",
                        ))
                    }
                }
            }
            Page.QUEUE -> {
                val jobs = store.queueJobs()
                val waiting = jobs.count { it.state == DownloadState.QUEUED }
                val running = jobs.any { it.state == DownloadState.RUNNING }
                val pending = store.hasPending()
                val history = jobs.filter(::isQueueHistory)
                views.summary.text = when {
                    running && waiting > 0 -> "One in progress · $waiting waiting"
                    running -> "One download in progress"
                    active -> "Preparing downloads…"
                    pending -> "Queue paused"
                    else -> "No downloads running"
                }
                views.action?.visibility = if (!active && pending) View.VISIBLE else View.GONE
                views.options?.visibility = if (history.isEmpty()) View.INVISIBLE else View.VISIBLE
                val matching = when (queueFilter) {
                    QueueFilter.ALL -> jobs
                    QueueFilter.ACTIVE -> jobs.filterNot(::isQueueHistory)
                    QueueFilter.HISTORY -> history
                }
                matching.map(Row::Media).ifEmpty {
                    listOf(when {
                        queueFilter == QueueFilter.HISTORY -> Row.Empty("No failed or canceled items", "Downloads you cancel and downloads that fail appear here.")
                        active -> Row.Empty("Preparing downloads", "Items will appear here as they enter the queue.")
                        else -> Row.Empty("No pending downloads", "Completed downloads are in your library.")
                    })
                }
            }
            Page.LIBRARY -> {
                val jobs = libraryJobs()
                val tracks = audioTracks(jobs)
                playableTracks = tracks
                views.play?.visibility = if (tracks.isEmpty()) View.GONE else View.VISIBLE
                val latest = store.savedJob(bookmarks.latest())
                views.resume?.visibility = if (latest == null) View.GONE else View.VISIBLE
                if (latest != null) views.resume?.contentDescription = "Continue playback: ${jobTitle(latest)}"
                jobs.map(Row::Media).ifEmpty {
                    if (libraryQuery.isNotBlank()) listOf(Row.Empty("No matches", "Try another title or media type."))
                    else listOf(Row.Empty(when (libraryKind) {
                        MediaKind.AUDIO -> "No offline audio"
                        MediaKind.VIDEO -> "No offline videos"
                        null -> "No offline files"
                    }, "Saved downloads appear here."))
                }
            }
            Page.FOLDERS -> {
                val id = folderId
                if (id == null) store.folders().map(Row::Folder).ifEmpty {
                    listOf(Row.Empty("No folders yet", "Create a folder to group audio and video from your library."))
                } else {
                    val folder = store.folders().firstOrNull { it.id == id }
                    if (folder == null) {
                        navigate(Page.FOLDERS)
                        return
                    }
                    val jobs = store.folderJobs(id)
                    playableTracks = audioTracks(jobs)
                    views.title.text = folder.name
                    views.summary.text = if (jobs.size == 1) "1 file" else "${jobs.size} files"
                    views.play?.visibility = if (jobs.isEmpty()) View.GONE else View.VISIBLE
                    jobs.map(Row::Media).ifEmpty {
                        listOf(Row.Empty("This folder is empty", "Add audio or video from your library."))
                    }
                }
            }
            Page.DOWNLOAD, Page.SOCIAL, Page.SPOTIFY -> emptyList()
        }
        val selectable = rows.mapNotNull { (it as? Row.Media)?.item?.takeIf(::isReady)?.id }
        val changed = selectedFiles.retainAll(selectable.toSet())
        val selecting = selectedFiles.isNotEmpty()
        views.selection?.visibility = if (selecting) View.VISIBLE else View.GONE
        views.selectionCount?.text = "${selectedFiles.size} selected"
        views.selectionAll?.apply {
            isEnabled = selectedFiles.size < selectable.size
            alpha = if (isEnabled) 1f else .5f
        }
        views.regularActions?.visibility = if (selecting) View.GONE else View.VISIBLE
        if (selecting) views.resume?.visibility = View.GONE
        views.adapter.submit(rows, playableTracks, displayedPlaylist, force || changed)
    }

    private fun libraryJobs() = store.savedJobs().filter {
        (libraryKind == null || it.request.kind == libraryKind) &&
            (libraryQuery.isBlank() || jobTitle(it).contains(libraryQuery.trim(), ignoreCase = true))
    }

    private fun isQueueHistory(job: DownloadJob) = job.state == DownloadState.FAILED || job.state == DownloadState.CANCELED

    private fun isReady(job: DownloadJob) = job.state == DownloadState.COMPLETE && job.uri != null

    private fun audioTracks(jobs: List<DownloadJob>) =
        jobs.filter { it.state == DownloadState.COMPLETE && it.request.kind == MediaKind.AUDIO && it.uri != null }

    private sealed interface Row {
        data class Folder(val item: LibraryFolder) : Row
        data class Playlist(val item: SavedPlaylist) : Row
        data class Media(val item: DownloadJob) : Row
        data class Empty(val title: String, val message: String) : Row
    }

    private inner class Rows : BaseAdapter() {
        private var data = emptyList<Row>()
        private var playableTracks = emptyList<DownloadJob>()
        private var playlist: SavedPlaylist? = null

        fun submit(rows: List<Row>, tracks: List<DownloadJob>, owner: SavedPlaylist?, force: Boolean) {
            playableTracks = tracks
            playlist = owner
            if (force || data != rows) {
                data = rows
                notifyDataSetChanged()
            }
        }

        override fun getCount() = data.size
        fun selectableFiles() = data.mapNotNull { (it as? Row.Media)?.item?.takeIf(::isReady) }
        override fun getItem(position: Int) = data[position]
        override fun getItemId(position: Int) = when (val row = data[position]) {
            is Row.Folder -> row.item.id
            is Row.Playlist -> row.item.id
            is Row.Media -> row.item.id
            is Row.Empty -> -2L
        }
        override fun hasStableIds() = true

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val wrapper = (convertView as? FrameLayout ?: FrameLayout(this@MainActivity)).apply { removeAllViews() }
            val view = when (val row = data[position]) {
                is Row.Folder -> folderRow(row.item)
                is Row.Playlist -> playlistRow(row.item)
                is Row.Media -> jobRow(row.item, playableTracks, playlist)
                is Row.Empty -> emptyState(row.title, row.message)
            }
            wrapper.addView(view, FrameLayout.LayoutParams(-1, -2))
            return wrapper
        }
    }

    private fun playlistRow(playlist: SavedPlaylist): View {
        val audio = playlist.kind == MediaKind.AUDIO
        val source = when {
            playlist.isLocal -> "On device"
            SpotifyLink.parse(playlist.url) != null -> "Spotify"
            else -> "YouTube"
        }
        val caption = if (playlist.syncing) "Checking $source…" else "${if (audio) "Audio" else "Video"} · $source"
        return mediaRow(
            title = playlistTitle(playlist),
            caption = caption,
            media = if (audio) TellawySymbol.AUDIO else TellawySymbol.VIDEO,
            color = if (audio) ACCENT else VIOLET,
            tile = if (audio) ACTIVE else VIDEO_TINT,
            primary = {
                playlistId = playlist.id
                show(Page.PLAYLISTS)
            },
            options = { showPlaylistActions(playlist, it) },
        )
    }

    private fun folderRow(folder: LibraryFolder): View = mediaRow(
        title = folder.name,
        caption = if (folder.fileCount == 1) "1 file" else "${folder.fileCount} files",
        media = TellawySymbol.FOLDER,
        color = ACCENT,
        tile = ACTIVE,
        primary = {
            selectedFiles.clear()
            folderId = folder.id
            show(Page.FOLDERS)
        },
        options = { showFolderActions(folder, it) },
    )

    private fun jobRow(job: DownloadJob, tracks: List<DownloadJob>, playlist: SavedPlaylist?): View {
        val ready = isReady(job)
        val choosing = ready && selectedFiles.isNotEmpty()
        val selected = job.id in selectedFiles
        val audio = job.request.kind == MediaKind.AUDIO
        val format = when (job.mimeType) {
            null -> if (audio) "MP3" else "MP4"
            "audio/mpeg" -> "MP3"
            "audio/mp4" -> "M4A"
            else -> job.mimeType.substringAfter('/').removePrefix("x-").uppercase(Locale.ROOT)
        }
        val status = when (job.state) {
            DownloadState.RUNNING -> if (job.progress < 0) job.message.ifEmpty { "Downloading" }
                else "Downloading · ${job.progress.coerceIn(0, 100)}%"
            DownloadState.QUEUED -> "Waiting"
            DownloadState.COMPLETE -> when {
                !ready -> "Media not on this device"
                !audio && bookmarks.completed(job.id) -> "Watched"
                bookmarks.position(job.id) > 0 -> "Resume at ${time(bookmarks.position(job.id))}"
                else -> "On device"
            }
            DownloadState.FAILED -> "Failed"
            DownloadState.CANCELED -> "Canceled"
        }
        val actions: (View) -> Unit = { anchor ->
            if (choosing) toggleSelection(job.id)
            else if (ready) showFileActions(job, playlist, anchor)
            else showJobActions(job, playlist, anchor)
        }
        return mediaRow(
            title = jobTitle(job),
            caption = "$format · $status",
            media = if (audio) TellawySymbol.AUDIO else TellawySymbol.VIDEO,
            color = if (audio) ACCENT else VIOLET,
            tile = if (audio) ACTIVE else VIDEO_TINT,
            captionColor = if (job.state == DownloadState.FAILED) ACCENT else MUTED,
            transfer = job.progress.takeIf { job.state == DownloadState.RUNNING },
            choosing = choosing,
            selected = selected,
            onHold = if (ready) ({ toggleSelection(job.id) }) else null,
            primary = { anchor ->
                if (choosing) toggleSelection(job.id)
                else if (ready) playFile(job, tracks, playlist?.id)
                else actions(anchor)
            },
            options = actions,
        )
    }

    private fun mediaRow(
        title: String,
        caption: String,
        media: TellawySymbol,
        color: Int,
        tile: Int,
        captionColor: Int = MUTED,
        transfer: Int? = null,
        choosing: Boolean = false,
        selected: Boolean = false,
        onHold: (() -> Unit)? = null,
        primary: (View) -> Unit,
        options: (View) -> Unit,
    ): View = column().apply {
        val more = when {
            selected -> iconControl(TellawySymbol.CHECK, "Deselect $title", filled = true, tap = options)
            choosing -> iconControl(TellawySymbol.ADD, "Select $title", tap = options)
            else -> iconControl(TellawySymbol.MORE, "Options for $title", tap = options)
        }
        addView(row().apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(68)
            setPadding(0, dp(8), 0, dp(8))
            background = ripple(if (selected) ACTIVE else BG, 9)
            isFocusable = true
            isSelected = selected
            if (onHold != null) accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_LONG_CLICK, "Select file"))
                }
            }
            setOnClickListener { primary(more) }
            setOnLongClickListener {
                if (onHold == null) options(more) else onHold()
                true
            }
            addView(TellawyGlyph(this@MainActivity, media, color, 22).apply {
                background = shape(tile, 9)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(46), dp(46)))
            addView(column().apply {
                addView(text(title, 16, strong = true).apply {
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                })
                gap(4)
                addView(text(caption, 14, captionColor).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
                if (transfer != null) {
                    gap(6)
                    addView(progress().apply {
                        isIndeterminate = transfer < 0
                        progress = transfer.coerceIn(0, 100)
                        contentDescription = "Download progress"
                    }, LinearLayout.LayoutParams(-1, dp(5)))
                }
            }, LinearLayout.LayoutParams(0, -2, 1f).apply {
                marginStart = dp(12)
                marginEnd = dp(2)
            })
            addView(more)
        })
        addView(rule(), LinearLayout.LayoutParams(-1, dp(1)).apply { marginStart = dp(58) })
    }

    private fun emptyState(title: String, message: String): View = column().apply {
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(16), dp(36), dp(16), dp(25))
        val symbol = when (page) {
            Page.QUEUE -> TellawySymbol.CHECK
            Page.PLAYLISTS -> TellawySymbol.AUDIO
            Page.FOLDERS -> TellawySymbol.FOLDER
            else -> if (libraryQuery.isBlank()) TellawySymbol.FOLDER else TellawySymbol.SEARCH
        }
        addView(TellawyGlyph(this@MainActivity, symbol, ACCENT, 25).apply {
            background = shape(ACTIVE, 13)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(52), dp(52)))
        gap(15)
        addView(text(title, 20, strong = true).apply { typeface = displayTypeface; gravity = Gravity.CENTER })
        gap(6)
        addView(text(message, 15, MUTED).apply { gravity = Gravity.CENTER })
    }

    private fun playlistTitle(playlist: SavedPlaylist) = playlist.title.ifBlank {
        when {
            SpotifyLink.parse(playlist.url) != null -> "Spotify playlist"
            playlist.kind == MediaKind.AUDIO -> "Audio playlist"
            else -> "Video playlist"
        }
    }

    private fun jobTitle(job: DownloadJob) = job.request.title.ifBlank { Uri.parse(job.request.url).host ?: "Saved media" }

    private fun showPlaylistSource() {
        AlertDialog.Builder(this).setTitle("Add playlist")
            .setItems(arrayOf("Create from library", "Link a YouTube playlist", "Link a Spotify playlist")) { _, index ->
                when (index) {
                    0 -> showLocalPlaylistForm()
                    1 -> showPlaylistForm("")
                    else -> navigate(Page.SPOTIFY)
                }
            }.show()
    }

    private fun showLocalPlaylistForm(initialFiles: List<DownloadJob> = emptyList()) {
        hideKeyboard()
        val name = input("Playlist name", "")
        var kind = initialFiles.firstOrNull()?.request?.kind ?: MediaKind.AUDIO
        val fields = column().apply {
            setPadding(dp(20), dp(10), dp(20), dp(12))
            addView(name)
            if (initialFiles.isEmpty()) {
                gap(10)
                addView(formatPicker(kind, MediaKind.AUDIO, showFormat = false) { kind = it })
            } else {
                gap(10)
                addView(text(initialFiles.singleOrNull()?.let(::jobTitle) ?: "${initialFiles.size} files", 14, MUTED))
            }
        }
        val dialog = AlertDialog.Builder(this).setTitle("New offline playlist")
            .setView(ScrollView(this).apply { addView(fields) })
            .setNegativeButton("Cancel", null).setPositiveButton("Create", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val title = name.text.toString().trim()
                if (title.isEmpty()) {
                    name.error = "Enter a playlist name"
                    return@setOnClickListener
                }
                val saved = editStore {
                    val id = store.createLocalPlaylist(title, kind)
                    if (initialFiles.isNotEmpty()) store.addPlaylistJobs(id, initialFiles.map(DownloadJob::id))
                    playlistId = id
                }
                if (saved) {
                    dialog.dismiss()
                    selectedFiles.clear()
                    show(Page.PLAYLISTS)
                    if (initialFiles.isEmpty()) store.playlists().firstOrNull { it.id == playlistId }?.let(::showAddFiles)
                }
            }
        }
        dialog.show()
    }

    private fun showAddFiles(playlist: SavedPlaylist) {
        val members = store.playlistJobs(playlist.id).mapTo(mutableSetOf()) { it.id }
        val available = store.jobs().filter {
            it.request.kind == playlist.kind && it.state == DownloadState.COMPLETE && it.uri != null && it.id !in members
        }
        val title = if (playlist.kind == MediaKind.AUDIO) "Add audio files" else "Add videos"
        if (available.isEmpty()) {
            val message = if (members.isEmpty()) "Download a file of this type to add it here."
                else "This playlist already includes all downloaded files of this type."
            AlertDialog.Builder(this).setTitle(title).setMessage(message)
                .setPositiveButton("Close", null).show()
            return
        }

        val chosen = linkedSetOf<Long>()
        val dialog = AlertDialog.Builder(this).setTitle(title)
            .setMultiChoiceItems(available.map(::jobTitle).toTypedArray(), null) { dialog, index, checked ->
                val id = available[index].id
                if (checked) chosen.add(id) else chosen.remove(id)
                (dialog as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = chosen.isNotEmpty()
            }.setNegativeButton("Cancel", null).setPositiveButton("Add files", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).apply {
                isEnabled = false
                setOnClickListener {
                    if (editStore {
                            val added = store.addPlaylistJobs(playlist.id, chosen.toList())
                            playlistChanged(playlist.id)
                            if (added == 0) toast("No new files added")
                        }) dialog.dismiss()
                }
            }
        }
        dialog.show()
    }

    private fun addFilesToPlaylist(jobs: List<DownloadJob>) {
        val kind = jobs.firstOrNull()?.request?.kind ?: return
        val targets = store.playlists().filter { it.isLocal && it.kind == kind }
        val choices = targets.map(::playlistTitle) + "New offline playlist…"
        AlertDialog.Builder(this).setTitle("Add to playlist").setItems(choices.toTypedArray()) { _, index ->
            val playlist = targets.getOrNull(index)
            if (playlist == null) showLocalPlaylistForm(jobs)
            else editStore {
                val added = store.addPlaylistJobs(playlist.id, jobs.map(DownloadJob::id))
                if (added > 0) {
                    playlistChanged(playlist.id)
                    clearSelection()
                    toast("$added added to ${playlistTitle(playlist)}")
                } else toast("These files are already in this playlist")
            }
        }.show()
    }

    private fun folderForm(folder: LibraryFolder? = null, initialFiles: List<Long> = emptyList()) {
        val name = input("Folder name", folder?.name.orEmpty())
        val content = column().apply {
            setPadding(dp(20), dp(10), dp(20), dp(12))
            addView(name)
        }
        val dialog = AlertDialog.Builder(this).setTitle(if (folder == null) "New folder" else "Rename folder")
            .setView(content).setNegativeButton("Cancel", null)
            .setPositiveButton(if (folder == null) "Create" else "Save", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val title = name.text.toString().trim()
                try {
                    if (folder != null) check(store.renameFolder(folder.id, title)) { "This folder is no longer available" }
                    else {
                        val id = store.createFolder(title)
                        if (initialFiles.isEmpty()) {
                            folderId = id
                            show(Page.FOLDERS)
                        } else addToFolder(id, title, initialFiles)
                    }
                    dialog.dismiss()
                    refreshList(force = true)
                } catch (error: Exception) {
                    name.error = error.message ?: "Could not save this folder"
                }
            }
        }
        dialog.show()
    }

    private fun showFolderActions(folder: LibraryFolder, anchor: View) {
        showActions(anchor, listOf("Rename folder" to { folderForm(folder) }, "Delete folder" to {
            AlertDialog.Builder(this).setTitle("Delete folder?")
                .setMessage("This removes the folder “${folder.name}” and its file shortcuts.")
                .setNegativeButton("Keep", null).setPositiveButton("Delete folder") { _, _ ->
                    editStore { if (store.deleteFolder(folder.id) && folderId == folder.id) navigate(Page.FOLDERS) }
                }.show()
        }))
    }

    private fun chooseFolder(jobIds: List<Long>) {
        val folders = store.folders()
        val choices = folders.map(LibraryFolder::name) + "New folder…"
        AlertDialog.Builder(this).setTitle("Add to folder").setItems(choices.toTypedArray()) { _, index ->
            val folder = folders.getOrNull(index)
            if (folder == null) folderForm(initialFiles = jobIds)
            else editStore { addToFolder(folder.id, folder.name, jobIds) }
        }.show()
    }

    private fun addToFolder(id: Long, name: String, jobIds: List<Long>) {
        val count = store.addFolderJobs(id, jobIds)
        if (count > 0) {
            clearSelection()
            toast("$count added to $name")
        } else toast("No new files added")
    }

    private fun showAddFolderFiles(id: Long) {
        val folder = store.folders().firstOrNull { it.id == id } ?: return
        val members = store.folderJobs(id).mapTo(mutableSetOf(), DownloadJob::id)
        val available = store.savedJobs().filterNot { it.id in members }
        if (available.isEmpty()) {
            toast("No more files to add from your library")
            return
        }
        val checked = BooleanArray(available.size)
        val dialog = AlertDialog.Builder(this).setTitle("Add files to ${folder.name}")
            .setMultiChoiceItems(available.map(::jobTitle).toTypedArray(), checked) { popup, index, value ->
                checked[index] = value
                (popup as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = checked.any { it }
            }.setNegativeButton("Cancel", null)
            .setNeutralButton("Select all", null).setPositiveButton("Add files", null).create()
        dialog.setOnShowListener {
            val add = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            add.isEnabled = false
            add.setOnClickListener {
                val ids = available.filterIndexed { index, _ -> checked[index] }.map(DownloadJob::id)
                if (editStore { addToFolder(id, folder.name, ids) }) dialog.dismiss()
            }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                checked.fill(true)
                checked.indices.forEach { dialog.listView.setItemChecked(it, true) }
                add.isEnabled = true
            }
        }
        dialog.show()
    }

    private fun toggleSelection(id: Long) {
        if (!selectedFiles.add(id)) selectedFiles.remove(id)
        refreshList(force = true)
    }

    private fun clearSelection() {
        if (selectedFiles.isEmpty()) return
        selectedFiles.clear()
        refreshList(force = true)
    }

    private fun showSelectionActions(anchor: View) {
        val jobs = list?.adapter?.selectableFiles().orEmpty().filter { it.id in selectedFiles }
        if (jobs.isEmpty()) return
        val ids = jobs.map(DownloadJob::id)
        showActions(anchor, buildList {
            add("Add to folder" to { chooseFolder(ids) })
            if (jobs.all { it.request.kind == jobs.first().request.kind }) {
                add("Add to playlist" to { addFilesToPlaylist(jobs) })
            }
            folderId?.let { id -> add("Remove from folder" to {
                editStore { store.removeFolderJobs(id, ids); clearSelection() }
            }) }
            playlistId?.let { id -> add("Remove from playlist" to {
                libraryWork("Removing from playlist…", { ids.count { store.removePlaylistJob(id, it) } }, { count ->
                    playlistChanged(id)
                    clearSelection()
                    toast("$count removed from playlist")
                })
            }) }
            add("Share files" to { shareFiles(jobs) })
            add("Delete from device" to { confirmDelete(jobs) })
        })
    }

    private fun renamePlaylist(playlist: SavedPlaylist) {
        val name = input("Playlist name", playlistTitle(playlist))
        val fields = column().apply {
            setPadding(dp(20), dp(10), dp(20), dp(12))
            addView(name)
        }
        val dialog = AlertDialog.Builder(this).setTitle("Rename playlist").setView(fields)
            .setNegativeButton("Cancel", null).setPositiveButton("Save", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val title = name.text.toString().trim()
                if (title.isEmpty()) name.error = "Enter a playlist name"
                else if (editStore { check(store.renamePlaylist(playlist.id, title)) { "Playlist is no longer available" } }) dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun playlistChanged(id: Long) {
        if (PlaybackService.state?.playlistId != id) return
        try {
            PlaybackService.updatePlaylistOrder(this, id, store.playlistJobs(id))
        } catch (_: IllegalStateException) {
            toast("Playlist saved. Play it again to use the updated queue.")
        }
    }

    private fun removeFileFromPlaylist(playlistId: Long, jobId: Long) {
        editStore {
            if (store.removePlaylistJob(playlistId, jobId)) {
                playlistChanged(playlistId)
                toast("Removed from playlist")
            }
        }
    }

    private fun showPlaylistOrder(id: Long) {
        val items = store.playlistJobs(id).toMutableList()
        if (items.size < 2) {
            toast("Add two or more files to edit the order")
            return
        }
        val orderRows = PlaylistOrderRows(items)
        val orderList = ListView(this).apply {
            divider = null
            itemsCanFocus = true
            adapter = orderRows
        }
        val stopDrag = orderRows.enableDrop(orderList)
        val content = column().apply {
            setPadding(dp(16), dp(2), dp(16), dp(6))
            addView(text("Drag the handle to move a file, or tap it to enter a position.", 14, MUTED))
            gap(8)
            addView(orderList, LinearLayout.LayoutParams(-1, dp(orderListHeight())))
        }
        val dialog = AlertDialog.Builder(this).setTitle("Edit playlist order").setView(content)
            .setNegativeButton("Cancel", null).setPositiveButton("Save order", null).create()
        dialog.setOnDismissListener { stopDrag() }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (editStore {
                        check(store.reorderPlaylist(id, items.map { it.id })) { "Playlist is no longer available" }
                        playlistChanged(id)
                    }) dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun orderListHeight() = (resources.configuration.screenHeightDp * 0.44f).toInt().coerceIn(116, 380)

    private data class PlaylistDrag(val jobId: Long)

    private inner class PlaylistOrderRows(private val items: MutableList<DownloadJob>) : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = getItem(position).id
        override fun hasStableIds() = true

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val job = getItem(position)
            val label = text(jobTitle(job), 15, strong = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
            val wrapper = row().apply {
                minimumHeight = dp(58)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), 0, dp(4), 0)
                background = shape(SURFACE, 10)
                addView(text((position + 1).toString(), 14, MUTED).apply {
                    minWidth = dp(30)
                    maxLines = 1
                })
                addView(label, LinearLayout.LayoutParams(0, -2, 1f))
                addView(iconControl(TellawySymbol.ORDER, "Move ${jobTitle(job)}") { showPosition(job) }.apply {
                    enableDragHandle(label, job.id)
                }, LinearLayout.LayoutParams(dp(50), -2).apply { marginStart = dp(4) })
            }
            return wrapper
        }

        fun enableDrop(list: ListView): () -> Unit {
            var highlighted: View? = null
            var pointerY = 0f
            var direction = 0

            fun targetAt(y: Float): Int {
                val position = list.pointToPosition(list.width / 2, y.toInt())
                if (position != ListView.INVALID_POSITION || list.childCount == 0) return position
                return if (y < list.getChildAt(0).top) list.firstVisiblePosition else list.lastVisiblePosition
            }

            fun highlight(position: Int) {
                val target = list.getChildAt(position - list.firstVisiblePosition)
                if (target === highlighted) return
                highlighted?.background = shape(SURFACE, 10)
                target?.background = shape(ACTIVE, 10)
                highlighted = target
            }

            val scroll = object : Runnable {
                override fun run() {
                    if (direction == 0 || !list.canScrollList(direction)) return
                    list.scrollListBy(dp(8) * direction)
                    highlight(targetAt(pointerY))
                    list.postOnAnimation(this)
                }
            }
            val stop = {
                direction = 0
                list.removeCallbacks(scroll)
                highlight(ListView.INVALID_POSITION)
            }
            list.setOnDragListener { _, event ->
                val moved = event.localState as? PlaylistDrag ?: return@setOnDragListener false
                when (event.action) {
                    DragEvent.ACTION_DRAG_LOCATION -> {
                        pointerY = event.y
                        highlight(targetAt(pointerY))
                        val edge = minOf(dp(44), list.height / 3)
                        val nextDirection = when {
                            pointerY < edge -> -1
                            pointerY > list.height - edge -> 1
                            else -> 0
                        }
                        if (direction != nextDirection) {
                            direction = nextDirection
                            list.removeCallbacks(scroll)
                            if (direction != 0) list.postOnAnimation(scroll)
                        }
                    }
                    DragEvent.ACTION_DRAG_EXITED, DragEvent.ACTION_DRAG_ENDED -> stop()
                    DragEvent.ACTION_DROP -> {
                        val destination = targetAt(event.y)
                        stop()
                        move(moved.jobId, destination)
                    }
                }
                true
            }
            return stop
        }

        private fun View.enableDragHandle(shadow: View, jobId: Long) {
            val slop = ViewConfiguration.get(context).scaledTouchSlop
            var downX = 0f
            var downY = 0f
            var moved = false
            setOnTouchListener { handle, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.x
                        downY = event.y
                        moved = false
                        handle.isPressed = true
                        handle.parent.requestDisallowInterceptTouchEvent(true)
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (!moved && (kotlin.math.abs(event.x - downX) > slop || kotlin.math.abs(event.y - downY) > slop)) {
                            moved = true
                            handle.isPressed = false
                            handle.startDragAndDrop(null, View.DragShadowBuilder(shadow), PlaylistDrag(jobId), 0)
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        handle.isPressed = false
                        handle.parent?.requestDisallowInterceptTouchEvent(false)
                        if (event.actionMasked == MotionEvent.ACTION_UP && !moved) handle.performClick()
                    }
                    MotionEvent.ACTION_POINTER_DOWN -> {
                        moved = true
                        handle.isPressed = false
                    }
                }
                true
            }
        }

        private fun move(id: Long, position: Int) {
            val before = items.indexOfFirst { it.id == id }
            if (before == -1 || position !in items.indices || before == position) return
            items.add(position, items.removeAt(before))
            notifyDataSetChanged()
        }

        private fun showPosition(job: DownloadJob) {
            val before = items.indexOfFirst { it.id == job.id }
            if (before == -1) return
            val position = input("Enter a position", (before + 1).toString()).apply {
                inputType = InputType.TYPE_CLASS_NUMBER
                setSelectAllOnFocus(true)
            }
            val fields = column().apply {
                setPadding(dp(20), dp(6), dp(20), dp(10))
                addView(text("Choose a position from 1 to ${items.size}.", 14, MUTED))
                gap(6)
                addView(position)
            }
            val dialog = AlertDialog.Builder(this@MainActivity).setTitle("Move to position").setView(fields)
                .setNegativeButton("Cancel", null).setPositiveButton("Move", null).create()
            dialog.setOnShowListener {
                position.requestFocus()
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val target = position.text.toString().toIntOrNull()
                    if (target == null || target !in 1..items.size) position.error = "Enter a valid position"
                    else {
                        move(job.id, target - 1)
                        dialog.dismiss()
                    }
                }
            }
            dialog.show()
        }
    }

    private fun showPlaylistForm(prefill: String) {
        hideKeyboard()
        val fields = column().apply { setPadding(dp(20), dp(10), dp(20), dp(12)) }
        val url = input("YouTube playlist link", YouTubePlaylistLink.canonicalUrl(prefill).orEmpty(), url = true)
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
                val link = YouTubePlaylistLink.canonicalUrl(url.text.toString())
                when {
                    link == null -> url.error = "Enter a valid YouTube playlist link"
                    YouTubePlaylistLink.isLikedVideos(link) ->
                        url.error = "Liked videos is private. Use a public or unlisted playlist for your tracks."
                    else -> if (editStore {
                        val id = store.savePlaylist(link, name.text.toString().trim(), kind,
                            DownloadSettings.height(video), DownloadSettings.audioQuality(audio))
                        store.requestSync(id)
                        startQueue()
                        playlistId = id
                    }) {
                        clearQueuedLink(link, isPlaylist = true)
                        dialog.dismiss()
                        show(Page.PLAYLISTS)
                    }
                }
            }
        }
        dialog.show()
    }

    private fun showPlaylistActions(playlist: SavedPlaylist, anchor: View) {
        val choices = buildList<Pair<String, () -> Unit>> {
            if (playlist.isLocal) add("Add files" to { showAddFiles(playlist) })
            else if (!playlist.syncing) add(
                (if (playlist.kind == MediaKind.AUDIO) "Update offline" else "Download videos") to { syncPlaylist(playlist.id) },
            )
            if (!playlist.isLocal) add("Open on YouTube" to {
                open(Intent(Intent.ACTION_VIEW, Uri.parse(playlist.url)), "Could not open YouTube")
            })
            add("Rename playlist" to { renamePlaylist(playlist) })
            if (store.playlistJobs(playlist.id).size > 1) add("Edit order" to { showPlaylistOrder(playlist.id) })
            add("Remove playlist" to {
                AlertDialog.Builder(this@MainActivity).setTitle("Remove this playlist?")
                    .setMessage("Its downloaded files will stay in your offline library.")
                    .setNegativeButton("Keep", null)
                    .setPositiveButton("Remove") { _, _ ->
                        editStore {
                            check(store.removePlaylist(playlist.id)) { "Try again after playlist sync finishes" }
                            playlistChanged(playlist.id)
                        }
                    }.show()
            })
        }
        showActions(anchor, choices)
    }

    private fun showQueueOptions(anchor: View) {
        if (store.queueJobs().none(::isQueueHistory)) return
        showActions(anchor, listOf("Clear failed and canceled" to {
            AlertDialog.Builder(this)
                .setTitle("Clear failed and canceled downloads?")
                .setMessage("Removes those entries from the queue. Downloaded files stay in your library.")
                .setNegativeButton("Keep", null)
                .setPositiveButton("Clear") { _, _ ->
                    editStore {
                        val removed = store.clearFinishedQueue()
                        if (removed > 0) toast(if (removed == 1) "1 item cleared" else "$removed items cleared")
                    }
                }.show()
        }))
    }

    private fun showJobActions(job: DownloadJob, playlist: SavedPlaylist?, anchor: View) {
        val choices = buildList<Pair<String, () -> Unit>> {
            if (playlist != null) add("Remove from playlist" to {
                removeFileFromPlaylist(playlist.id, job.id)
            })
            if (job.state == DownloadState.COMPLETE && job.uri == null && Engine.link(job.request.url) == job.request.url) {
                add("Download file" to { editStore { queueDownloads.enqueue(job.request); startQueue() } })
            }
            when (job.state) {
                DownloadState.QUEUED, DownloadState.RUNNING -> add("Cancel download" to {
                    editStore { DownloadService.cancel(this@MainActivity, job.id) }
                })
                DownloadState.FAILED, DownloadState.CANCELED -> {
                    add("Retry download" to {
                        editStore { if (queueDownloads.retry(job.id)) startQueue() }
                    })
                    val platform = SocialCookiePlatform.forUrl(job.request.url)
                    if (job.request.kind == MediaKind.VIDEO && platform != null && socialCookies.sessionId(platform) != null) {
                        add("Retry with ${platform.label} session" to {
                            val sessionId = socialCookies.sessionId(platform)
                            if (sessionId == null) toast("Import a session for ${platform.label} first")
                            else editStore { if (queueDownloads.retry(job.id, socialSessionId = sessionId)) startQueue() }
                        })
                    }
                    if (job.state == DownloadState.FAILED) add("View error details" to {
                        showDownloadError(job)
                    })
                    if (playlist == null) add("Remove from queue" to {
                        editStore { if (store.dismissQueueJob(job.id)) toast("Removed from queue") }
                    })
                }
                DownloadState.COMPLETE -> Unit
            }
        }
        showActions(anchor, choices)
    }

    private fun showActions(anchor: View, choices: List<Pair<String, () -> Unit>>) {
        if (choices.isEmpty()) return
        PopupMenu(this, anchor, Gravity.END).apply {
            choices.forEachIndexed { index, choice -> menu.add(0, index + 1, index, choice.first) }
            setOnMenuItemClickListener {
                choices[it.itemId - 1].second()
                true
            }
            show()
        }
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

    private fun playFile(job: DownloadJob, tracks: List<DownloadJob>, sourcePlaylistId: Long? = null) {
        if (job.uri == null) return
        if (job.request.kind == MediaKind.AUDIO) {
            try {
                PlaybackService.play(
                    this, tracks.takeIf { it.any { track -> track.id == job.id } } ?: listOf(job), job.id, sourcePlaylistId,
                )
            } catch (_: IllegalStateException) {
                toast("Could not start audio playback")
            }
        } else {
            startActivity(Intent(this, VideoActivity::class.java).apply {
                putExtra("job_id", job.id)
                sourcePlaylistId?.let { putExtra("playlist_id", it) }
                folderId?.let { putExtra("folder_id", it) }
            })
        }
    }

    private fun showFileActions(job: DownloadJob, playlist: SavedPlaylist?, anchor: View) {
        if (job.uri == null) return
        val source = Engine.link(job.request.url)
        val choices = buildList<Pair<String, () -> Unit>> {
            add("Add to folder" to { chooseFolder(listOf(job.id)) })
            add("Add to playlist" to { addFilesToPlaylist(listOf(job)) })
            folderId?.let { id -> add("Remove from folder" to {
                editStore { if (store.removeFolderJobs(id, listOf(job.id)) > 0) toast("Removed from folder") }
            }) }
            if (playlist != null) add("Remove from playlist" to {
                removeFileFromPlaylist(playlist.id, job.id)
            })
            add("Share file" to { shareFiles(listOf(job)) })
            if (job.request.kind == MediaKind.VIDEO) add("Open with…" to {
                val intent = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(job.uri), job.mimeType ?: "video/*")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                open(Intent.createChooser(intent, "Play video with"), "No other video player is available")
            })
            if (source != null) add("Open source link" to {
                open(Intent(Intent.ACTION_VIEW, Uri.parse(source)), "Could not open the source link")
            })
            add("Delete from device" to { confirmDelete(job) })
        }
        showActions(anchor, choices)
    }

    private fun shareFiles(jobs: List<DownloadJob>) {
        val uris = ArrayList(jobs.mapNotNull { it.uri?.let(Uri::parse) })
        if (uris.isEmpty()) return
        val exactMime = jobs.map(DownloadJob::mimeType).distinct().singleOrNull()
        val kinds = jobs.map { it.request.kind }.distinct()
        val share = Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
            type = exactMime ?: when (kinds.singleOrNull()) {
                MediaKind.AUDIO -> "audio/*"
                MediaKind.VIDEO -> "video/*"
                null -> "*/*"
            }
            if (uris.size == 1) putExtra(Intent.EXTRA_STREAM, uris.first())
            else putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            clipData = ClipData.newUri(contentResolver, "Tellawy media", uris.first()).apply {
                for (index in 1 until uris.size) addItem(ClipData.Item(uris[index]))
            }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        open(Intent.createChooser(share, "Share files"), "Could not share the selected media")
    }

    private fun openAndroidDownloads() {
        open(Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS), "Open Downloads in your file manager")
    }

    private fun chooseImport() = pickDocument(PICK_MEDIA, Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        type = "*/*"
        putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("audio/*", "video/*"))
        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
    })

    private fun chooseBackup() {
        AlertDialog.Builder(this).setTitle("Back up library")
            .setItems(arrayOf("Playlists and folders only", "Include media files")) { _, option ->
                pickDocument(if (option == 0) SAVE_PLAYLIST_BACKUP else SAVE_FULL_BACKUP,
                    Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                        type = "application/zip"
                        putExtra(Intent.EXTRA_TITLE, if (option == 0) "Tellawy-collections.zip" else "Tellawy-library.zip")
                    })
            }.show()
    }

    private fun chooseRestore() = pickDocument(OPEN_BACKUP, Intent(Intent.ACTION_OPEN_DOCUMENT).apply { type = "*/*" })

    @Suppress("DEPRECATION")
    private fun pickDocument(request: Int, intent: Intent) {
        try {
            startActivityForResult(intent.addCategory(Intent.CATEGORY_OPENABLE), request)
        } catch (_: ActivityNotFoundException) {
            toast("Android could not open the file picker")
        }
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == PICK_SOCIAL_COOKIES) {
            val platform = pendingCookiePlatform
            pendingCookiePlatform = null
            val uri = data?.data
            if (resultCode == RESULT_OK && platform != null && uri != null) {
                libraryWork("Importing ${platform.label} session…", { socialCookies.importSession(platform, uri) }) {
                    refreshSocialSession?.invoke()
                    toast("${platform.label} session saved")
                }
            }
            return
        }
        if (resultCode != RESULT_OK || data == null) return
        if (requestCode == PICK_MEDIA) {
            val clips = data.clipData
            val selection = if (clips == null) listOfNotNull(data.data)
                else List(clips.itemCount) { clips.getItemAt(it).uri }.filterNotNull().distinct()
            libraryWork("Importing media…", {
                var added = 0
                var skipped = 0
                var failed = 0
                selection.forEach { uri ->
                    try {
                        if (files.import(uri)) added++ else skipped++
                    } catch (_: Exception) {
                        failed++
                    }
                }
                "$added imported · $skipped already in library · $failed failed"
            }, { toast(it) })
            return
        }
        val uri = data.data ?: return
        when (requestCode) {
            SAVE_PLAYLIST_BACKUP, SAVE_FULL_BACKUP -> libraryWork("Creating backup…", {
                archives.export(uri, requestCode == SAVE_FULL_BACKUP)
            }, { result ->
                val unavailable = if (result.unavailable > 0) " · ${result.unavailable} unavailable files skipped" else ""
                toast("${result.playlists} playlists · ${result.folders} folders · ${result.media} files backed up$unavailable")
            })
            OPEN_BACKUP -> libraryWork("Restoring backup…", { archives.restore(uri) }, { result ->
                val waiting = if (result.unavailable > 0) " · ${result.unavailable} playlists syncing and skipped" else ""
                toast("${result.playlists} playlists · ${result.folders} folders · ${result.media} files restored$waiting")
            })
        }
    }

    private fun showLibraryStorage() = libraryWork("Checking saved media…", files::storage, ::displayLibraryStorage)

    private fun displayLibraryStorage(entries: List<StoredMedia>) {
        val audio = entries.filter { it.job.request.kind == MediaKind.AUDIO }.sumOf { it.bytes ?: 0 }
        val video = entries.filter { it.job.request.kind == MediaKind.VIDEO }.sumOf { it.bytes ?: 0 }
        val unknown = entries.count { it.bytes == null }
        val info = if (entries.isEmpty()) "No media saved on this device." else buildString {
            append("Audio ${Formatter.formatFileSize(this@MainActivity, audio)} · Video ${Formatter.formatFileSize(this@MainActivity, video)}")
            if (unknown > 0) append("\n$unknown files with unknown size")
        }
        val content = column().apply {
            setPadding(dp(20), dp(12), dp(20), 0)
            addView(text(info, 15, MUTED))
        }
        val dialog = AlertDialog.Builder(this).setTitle("Manage storage").setView(content).setPositiveButton("Done", null).create()
        if (entries.isNotEmpty()) content.addView(ListView(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_list_item_1, entries.map { item ->
                val size = item.bytes?.let { Formatter.formatFileSize(this@MainActivity, it) } ?: "Unknown size"
                "${jobTitle(item.job)}\n$size"
            })
            setOnItemClickListener { _, _, index, _ ->
                dialog.dismiss()
                confirmDelete(entries[index].job, returnToStorage = true)
            }
        }, LinearLayout.LayoutParams(-1, dp((resources.configuration.screenHeightDp / 2).coerceIn(140, 440))))
        dialog.show()
    }

    private fun confirmDelete(job: DownloadJob, returnToStorage: Boolean = false) = confirmDelete(listOf(job), returnToStorage)

    private fun confirmDelete(jobs: List<DownloadJob>, returnToStorage: Boolean = false) {
        val subject = jobs.singleOrNull()?.let { "“${jobTitle(it)}”" } ?: "${jobs.size} files"
        AlertDialog.Builder(this).setTitle("Delete from device?")
            .setMessage("$subject will be deleted from Downloads and removed from any Tellawy folders and playlists that use the files.")
            .setNegativeButton("Keep") { _, _ -> if (returnToStorage) showLibraryStorage() }
            .setPositiveButton("Delete") { _, _ ->
                val playing = PlaybackService.state
                if (jobs.any { it.id == playing?.jobId }) PlaybackService.stop(this)
                libraryWork("Deleting media…", {
                    jobs.count { job -> runCatching { files.delete(job) }.getOrDefault(false) }
                }, { removed ->
                    playing?.playlistId?.let(::playlistChanged)
                    val errors = jobs.size - removed
                    toast(if (errors == 0) "$removed deleted from device" else "$removed deleted · $errors could not be deleted")
                    if (returnToStorage) showLibraryStorage()
                })
            }.show()
    }

    private fun <T> libraryWork(title: String, perform: () -> T, finished: (T) -> Unit) {
        libraryProgress?.dismiss()
        val progress = AlertDialog.Builder(this).setMessage(title).setCancelable(false).show()
        libraryProgress = progress
        libraryExecutor.execute {
            val result = runCatching(perform)
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                progress.dismiss()
                if (libraryProgress === progress) libraryProgress = null
                refreshList(force = true)
                result.onSuccess(finished).onFailure { error ->
                    AlertDialog.Builder(this).setTitle("Could not complete the operation")
                        .setMessage(error.message?.take(240) ?: "Try again with a file stored on this device.")
                        .setPositiveButton("OK", null).show()
                }
            }
        }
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

    private fun showDownloadError(job: DownloadJob) {
        val details = job.errorDetails ?: job.message
        val original = Engine.link(job.request.url)?.takeIf(DownloadLinks::isSocial)
        val issue = original?.let { DownloadFailure.socialIssue(details) }
        val message = if (issue == null || details == issue.title) issue?.guidance ?: details
            else "${issue.guidance}\n\nTechnical details\n$details"
        showDetails(issue?.title ?: "Download error", message, copy = true, copyMessage = details, original = original)
    }

    private fun showDetails(title: String, message: String, copy: Boolean, copyMessage: String = message, original: String? = null) {
        val details = text(message, 14).apply {
            setPadding(dp(20), dp(13), dp(20), dp(16))
            setTextIsSelectable(true)
        }
        val dialog = AlertDialog.Builder(this).setTitle(title)
            .setView(ScrollView(this).apply { addView(details) }).setPositiveButton("Close", null)
        if (original != null) dialog.setNegativeButton("Open original") { _, _ ->
            open(Intent(Intent.ACTION_VIEW, Uri.parse(original)), "Could not open the original video")
        }
        if (copy) dialog.setNeutralButton("Copy details") { _, _ ->
            val formatted = "Tellawy downloader ${BuildConfig.VERSION_NAME}\nEngine: ${Engine.version(this)}\nAndroid: ${Build.VERSION.RELEASE}\n\n$copyMessage"
            getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Download error", formatted))
            toast("Details copied")
        }
        dialog.show()
    }

    private fun acceptShare(intent: Intent) {
        if (intent.action != Intent.ACTION_SEND) return
        val shared = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()
        SpotifyLink.fromText(shared)?.let { spotify ->
            showLink(Page.SPOTIFY, spotify.url)
            return
        }
        val link = Engine.link(shared) ?: return
        if (playlistOnly(link)) {
            navigate(Page.PLAYLISTS)
            showPlaylistForm(link)
        } else showLink(if (DownloadLinks.isSocial(link)) Page.SOCIAL else Page.DOWNLOAD, link)
    }

    private fun showLink(destination: Page, link: String) {
        navigate(destination)
        val field = when (destination) {
            Page.SOCIAL -> socialLink
            Page.SPOTIFY -> spotifyLink
            else -> downloader?.link
        }
        field?.setText(link)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        acceptShare(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("page", page.ordinal)
        outState.putLong("playlist", playlistId ?: -1)
        outState.putLong("folder", folderId ?: -1)
        outState.putLongArray("selectedFiles", selectedFiles.toLongArray())
        outState.putString("draft", draft)
        outState.putString("socialDraft", socialDraft)
        outState.putString("spotifyDraft", spotifyDraft)
        outState.putString("cookiePlatform", pendingCookiePlatform?.name)
        outState.putInt("format", format.ordinal)
        outState.putInt("video", videoIndex)
        outState.putInt("audio", audioIndex)
        outState.putInt("filter", libraryKind?.ordinal ?: -1)
        outState.putString("libraryQuery", libraryQuery)
        outState.putInt("queueFilter", queueFilter.ordinal)
        outState.putBoolean("notifications", askedNotifications)
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        Engine.autoUpdate(applicationContext)
        refreshList(force = true)
        handler.post(refresh)
    }

    override fun onStop() {
        handler.removeCallbacks(refresh)
        super.onStop()
    }

    override fun onDestroy() {
        cancelPreview()
        inspector.shutdownNow()
        libraryProgress?.dismiss()
        nowPlaying.dismiss()
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (selectedFiles.isNotEmpty()) clearSelection()
        else if (page == Page.FOLDERS) navigate(if (folderId == null) Page.LIBRARY else Page.FOLDERS)
        else if (playlistId != null) {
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

    private fun formatPicker(
        initial: MediaKind,
        first: MediaKind,
        showFormat: Boolean = true,
        select: (MediaKind) -> Unit,
    ): LinearLayout {
        val options = listOf(first, if (first == MediaKind.VIDEO) MediaKind.AUDIO else MediaKind.VIDEO)
        val labels = options.map { kind ->
            val media = if (kind == MediaKind.AUDIO) "Audio" else "Video"
            val prefix = if (kind == MediaKind.AUDIO) "MP3" else "MP4"
            if (showFormat) "$media · $prefix" else media
        }
        return filterRail(labels, options.indexOf(initial)) { select(options[it]) }
    }

    private fun filterRail(labels: List<String>, selected: Int, onSelect: (Int) -> Unit): LinearLayout = row().apply {
        setPadding(dp(3), dp(3), dp(3), dp(3))
        background = shape(CONTROL, 11)
        val choices = labels.map { quietButton(it) {} }
        fun select(index: Int) {
            choices.forEachIndexed { position, choice ->
                val active = position == index
                choice.isSelected = active
                choice.setTextColor(if (active) ACCENT else MUTED)
                choice.background = ripple(if (active) SURFACE else CONTROL, 8, if (active) BORDER else null)
            }
        }
        for ((position, choice) in choices.withIndex()) {
            addView(choice, LinearLayout.LayoutParams(0, -2, 1f))
            choice.setOnClickListener {
                select(position)
                onSelect(position)
            }
        }
        select(selected)
    }

    private fun heading(title: String) = text(title, 39, strong = true).apply {
        typeface = displayTypeface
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
        setTextColor(ColorStateList(arrayOf(enabled, intArrayOf()), intArrayOf(if (primary) SURFACE else TEXT, MUTED)))
        background = StateListDrawable().apply {
            addState(enabled, ripple(if (primary) ACCENT else SURFACE, 10, if (primary) null else BORDER))
            addState(intArrayOf(), shape(CONTROL, 10, BORDER))
        }
        setOnClickListener { tap() }
    }

    private fun quietButton(label: String, tap: () -> Unit) = button(label, tap = tap).apply {
        setTextColor(ACCENT)
        background = ripple(BG, 8)
        stateListAnimator = null
    }

    private fun lineButton(label: String, tap: () -> Unit) = button(label, tap = tap).apply {
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        setPadding(dp(13), dp(9), dp(13), dp(9))
        stateListAnimator = null
    }

    private fun iconControl(
        symbol: TellawySymbol,
        description: String,
        filled: Boolean = false,
        tap: (View) -> Unit,
    ): View = TellawyGlyph(this, symbol, if (filled) SURFACE else TEXT).apply {
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        minimumHeight = dp(48)
        minimumWidth = dp(48)
        contentDescription = description
        tooltipText = description
        isFocusable = true
        background = ripple(if (filled) ACCENT else BG, 10)
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = Button::class.java.name
            }
        }
        setOnClickListener { tap(it) }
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

    private fun rule() = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(-1, dp(1))
        setBackgroundColor(BORDER)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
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
        RippleDrawable(ColorStateList.valueOf(0x1B1D1C1A), shape(fill, radius, border), null)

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
        val libraryExecutor = Executors.newSingleThreadExecutor()
        const val PICK_MEDIA = 201
        const val SAVE_PLAYLIST_BACKUP = 202
        const val SAVE_FULL_BACKUP = 203
        const val OPEN_BACKUP = 204
        const val PICK_SOCIAL_COOKIES = 205
        val BG = 0xFFF7F3EB.toInt()
        val SURFACE = 0xFFFFFCF7.toInt()
        val INPUT = SURFACE
        val CONTROL = 0xFFF0EAE0.toInt()
        val BORDER = 0xFFE5DED3.toInt()
        val ACTIVE = 0xFFF6E2D8.toInt()
        val TEXT = 0xFF1D1C1A.toInt()
        val MUTED = 0xFF625D55.toInt()
        val ACCENT = 0xFFAD3926.toInt()
        val VIOLET = 0xFF4A5140.toInt()
        val VIDEO_TINT = 0xFFE9EBDD.toInt()
    }
}
