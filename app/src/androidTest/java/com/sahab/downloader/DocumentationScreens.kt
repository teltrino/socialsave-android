package com.sahab.downloader

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.app.Instrumentation
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.VideoView
import com.sahab.downloader.core.download.QueueDownloads
import com.sahab.downloader.core.media.DownloadState
import com.sahab.downloader.core.media.MediaKind
import com.sahab.downloader.core.media.MediaRequest
import java.io.File
import org.json.JSONObject

class DocumentationScreens : Instrumentation() {
    private var captureRequested = false
    private var libraryVerificationRequested = false
    private var playbackVerificationRequested = false

    override fun onCreate(arguments: Bundle) {
        super.onCreate(arguments)
        captureRequested = arguments.getString("captureScreenshots") == "1"
        libraryVerificationRequested = arguments.getString("verifyLibrary") == "1"
        playbackVerificationRequested = arguments.getString("verifyPlaybackAndSessions") == "1"
        start()
    }

    override fun onStart() {
        val result = Bundle()
        try {
            check(listOf(captureRequested, libraryVerificationRequested, playbackVerificationRequested).count { it } == 1) {
                "Choose captureScreenshots, verifyLibrary, or verifyPlaybackAndSessions."
            }
            check(Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish") {
                "Documentation capture requires a disposable Android emulator."
            }
            val store = DownloadStore.get(targetContext)
            check(store.jobs().isEmpty() && store.playlists().isEmpty()) {
                "Verification requires a fresh app install."
            }
            if (libraryVerificationRequested) {
                LibraryVerification(targetContext, context).run()
                result.putString("stream", "\nTELLAWY LIBRARY VERIFIED\n")
                finish(Activity.RESULT_OK, result)
                return
            }
            if (playbackVerificationRequested) {
                verifyPlaybackAndSessions(store)
                result.putString("stream", "\nTELLAWY PLAYBACK AND SESSIONS VERIFIED\n")
                finish(Activity.RESULT_OK, result)
                return
            }
            seed(store)
            val activity = startActivitySync(Intent(Intent.ACTION_SEND).apply {
                setClassName(targetContext, MainActivity::class.java.name)
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, "https://youtu.be/$VIDEO_ID")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
            try {
                waitFor("video preview") { findNode { it.text?.startsWith("Big Buck Bunny") == true } }
                dismissKeyboard(activity)
                waitFor("navigation after dismissing the keyboard") {
                    findNode { it.contentDescription?.toString() == "Queue" }
                }
                capture("01-download.png")

                click("Queue") { it.contentDescription?.toString() == "Queue" }
                waitFor("queue entries") { findNode { it.text?.toString() == "Lighting reference" } }
                capture("02-queue.png")

                click("Playlists") { it.contentDescription?.toString() == "Playlists" }
                waitFor("playlist entries") { findNode { it.text?.toString() == "Evening rotation" } }
                capture("03-playlists.png")

                click("Library") { it.contentDescription?.toString() == "Library" }
                waitFor("library entries") { findNode { it.text?.toString() == "Motion study" } }
                capture("04-library.png")

                click("Motion study video") { it.text?.toString() == "Motion study" }
                click("pause video for capture") { it.contentDescription?.toString() == "Pause video" }
                capture("07-video-player.png")
                click("return to Library") { it.contentDescription?.toString() == "Back to library" }

                if (!findNode { it.text?.toString() == FEATURED_TRACK }) {
                    click("Audio filter") { it.text?.toString() == "Audio" }
                }
                click(FEATURED_TRACK) { it.text?.toString() == FEATURED_TRACK }
                waitFor("playing demo track") { PlaybackService.state?.playing == true }
                click("mini-player") { it.contentDescription?.endsWith("open player", ignoreCase = true) == true }
                waitFor("Now Playing") { findNode { it.text?.toString() == "Now Playing" } }
                capture("05-now-playing.png")
                click("close Now Playing") { it.contentDescription?.toString() == "Close player" }
                click("Social") { it.contentDescription?.toString() == "Social" }
                click("browser cookies settings") { it.text?.toString() == "Browser cookies" }
                capture("06-social.png")
            } finally {
                runOnMainSync {
                    PlaybackService.stop(activity)
                    activity.finish()
                }
            }
            result.putString("stream", "\nTELLAWY CAPTURE COMPLETE\n")
            finish(Activity.RESULT_OK, result)
        } catch (error: Throwable) {
            result.putString("stream", "\nDocumentation capture failed:\n${error.stackTraceToString()}\n")
            finish(Activity.RESULT_CANCELED, result)
        }
    }

    private fun verifyPlaybackAndSessions(store: DownloadStore) {
        SessionVerification(targetContext).run()
        val title = "Playback verification"
        val audioTitle = "Audio skip verification"
        seedFile(store, title, MediaKind.VIDEO, "playback.mp4", "video/mp4")
        seedFile(store, audioTitle, MediaKind.AUDIO, "audio.mp3", "audio/mpeg")
        targetContext.getSharedPreferences("engine", Context.MODE_PRIVATE).edit()
            .putLong("lastLaunchCheck", System.currentTimeMillis()).commit()
        val activity = startActivitySync(Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            waitFor("launch with keyboard hidden") {
                var ready = false
                runOnMainSync {
                    val insets = activity.window.decorView.rootWindowInsets
                    ready = insets != null && !insets.isVisible(WindowInsets.Type.ime()) && activity.currentFocus !is EditText
                }
                ready
            }
            click("Library") { it.contentDescription?.toString() == "Library" }
            val monitor = addMonitor(VideoActivity::class.java.name, null, false)
            click(title) { it.text?.toString() == title }
            val player = checkNotNull(waitForMonitorWithTimeout(monitor, 15_000)) { "VideoActivity did not open" }
            waitForHiddenStatusBar(player)
            fun findVideo(view: View): VideoView? {
                if (view is VideoView) return view
                if (view is ViewGroup) repeat(view.childCount) { index -> findVideo(view.getChildAt(index))?.let { return it } }
                return null
            }
            waitFor("video clock to advance") {
                var played = false
                runOnMainSync {
                    val video = findVideo(player.findViewById(android.R.id.content))
                    played = video != null && video.isPlaying && video.currentPosition >= 1_000
                }
                played
            }
            waitFor("pause the running video") {
                if (findNode(click = true) { it.contentDescription?.toString() == "Pause video" }) true
                else {
                    findNode(click = true) { it.contentDescription?.toString() == "Show or hide video controls" }
                    false
                }
            }
            waitFor("paused video") { findNode { it.contentDescription?.toString() == "Play video" } }
            runCatching { capture("video-player.png") }
            waitFor("seek to start") {
                findNode { node ->
                    node.contentDescription?.toString() == "Video position" && node.performAction(
                        AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id,
                        Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, 0f) },
                    )
                }
            }
            waitFor("start of paused video") {
                findNode { it.contentDescription?.toString() == "Video position" && (it.rangeInfo?.current ?: 1_000f) < 500f }
            }
            clickVideoSkip("Forward 10 seconds")
            waitFor("video to seek forward") {
                findNode { it.contentDescription?.toString() == "Video position" && (it.rangeInfo?.current ?: 0f) >= 10_000f }
            }
            clickVideoSkip("Back 10 seconds")
            waitFor("video to seek back") {
                findNode { it.contentDescription?.toString() == "Video position" && (it.rangeInfo?.current ?: 10_000f) < 10_000f }
            }
            verifyVideoGestures(player)
            click("Fullscreen") { it.contentDescription?.toString() == "Fullscreen" }
            waitFor("fullscreen controls") { findNode { it.contentDescription?.toString() == "Exit fullscreen" } }
            click("Exit fullscreen") { it.contentDescription?.toString() == "Exit fullscreen" }
            waitForHiddenStatusBar(player)
            click("Fullscreen before system Back") { it.contentDescription?.toString() == "Fullscreen" }
            check(uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
            waitFor("system Back to exit fullscreen") { findNode { it.contentDescription?.toString() == "Fullscreen" } }
            fun selectVideoOption(option: String, value: String) {
                click("video options") { it.contentDescription?.toString() == "Video options" }
                click(option) { it.text?.toString() == option }
                click(value) { it.text?.toString() == value }
            }
            for (mode in listOf("Crop to fill", "16:9", "4:3", "19:6", "Stretch to screen", "Original size", "Fit")) {
                click("video scaling") { it.contentDescription?.toString() == "Video scaling" }
                click(mode) { it.text?.toString() == mode }
            }
            click("subtitles shortcut") { it.contentDescription?.toString() == "Audio and subtitles" }
            click("subtitles off") { it.text?.toString() == "Off" }
            val landscape = videoTouchBounds().let { it.width() > it.height() }
            click("rotate video") { it.contentDescription?.toString() == "Rotate video" }
            waitFor("video layout to rotate") { videoTouchBounds().let { (it.width() > it.height()) != landscape } }
            val density = targetContext.resources.displayMetrics.density
            val seekTop = viewBounds("Video position").top
            val optionsBottom = viewBounds("Video options").bottom
            check(optionsBottom - seekTop <= 100 * density + 2) { "The video controls exceed two compact rows." }
            runCatching { capture("video-compact.png") }
            click("rotate video back") { it.contentDescription?.toString() == "Rotate video" }
            waitFor("original orientation") { videoTouchBounds().let { (it.width() > it.height()) == landscape } }
            click("video options") { it.contentDescription?.toString() == "Video options" }
            click("lock controls") { it.text?.toString() == "Lock controls" }
            waitFor("hidden controls") { !findNode { it.contentDescription?.toString() == "Video options" } }
            click("unlock controls") { it.contentDescription?.toString() == "Unlock controls" }
            selectVideoOption("Playback speed", playbackRateLabel(150))
            click("resume video") { it.contentDescription?.toString() == "Play video" }
            waitFor("video to resume at a different speed") { findNode { it.contentDescription?.toString() == "Pause video" } }
            click("Back to library") { it.contentDescription?.toString() == "Back to library" }
            click(title) { it.text?.toString() == title }
            waitFor("video to start after reopening") { findNode { it.contentDescription?.toString() == "Pause video" } }
            click("Back to library") { it.contentDescription?.toString() == "Back to library" }
            verifyAudioSkips(activity, audioTitle)
            verifyDownloadFields(store)
        } finally {
            runOnMainSync {
                PlaybackService.stop(activity)
                activity.finish()
            }
        }
    }

    private fun waitForHiddenStatusBar(activity: Activity) {
        waitFor("video with the status bar hidden") {
            var hidden = false
            runOnMainSync { hidden = activity.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.statusBars()) == false }
            hidden
        }
    }

    private fun clickVideoSkip(name: String) {
        if (findNode(click = true) { it.contentDescription?.toString() == name }) return
        click("video options") { it.contentDescription?.toString() == "Video options" }
        click(name) { it.text?.toString() == name }
    }

    private fun verifyAudioSkips(activity: Activity, title: String) {
        click(title) { it.text?.toString() == title }
        waitFor("playing MP3 fixture") { PlaybackService.state?.playing == true }
        click("mini-player") { it.contentDescription?.endsWith("open player", ignoreCase = true) == true }
        click("pause audio") { it.contentDescription?.toString() == "Pause" }
        waitFor("audio paused") { PlaybackService.state?.playing == false }
        runOnMainSync { PlaybackService.seek(activity, 10_000) }
        waitFor("audio at ten seconds") { (PlaybackService.state?.positionMs ?: -1) in 9_500L..10_500L }
        click("audio +5") { it.contentDescription?.toString() == "Forward 5 seconds" }
        waitFor("audio at fifteen seconds") { (PlaybackService.state?.positionMs ?: -1) in 14_500L..15_500L }
        click("audio −5") { it.contentDescription?.toString() == "Back 5 seconds" }
        waitFor("audio back to ten seconds") { (PlaybackService.state?.positionMs ?: -1) in 9_500L..10_500L }
        runOnMainSync { PlaybackService.seek(activity, 1_500) }
        waitFor("audio near start") { (PlaybackService.state?.positionMs ?: -1) in 1_250L..1_750L }
        click("rewind at the start") { it.contentDescription?.toString() == "Back 5 seconds" }
        waitFor("audio clamped at zero") { (PlaybackService.state?.positionMs ?: -1) in 0L..250L }
        click("close the audio player") { it.contentDescription?.toString() == "Close player" }
        runOnMainSync { PlaybackService.stop(activity) }
    }

    private fun verifyDownloadFields(store: DownloadStore) {
        fun setLink(label: String, url: String) {
            waitFor("fill $label") {
                findNode { node ->
                    node.contentDescription?.toString() == label && node.performAction(
                        AccessibilityNodeInfo.ACTION_SET_TEXT,
                        Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, url) },
                    )
                }
            }
        }
        fun verifyEmpty(label: String) {
            waitFor("cleared $label") {
                findNode { it.contentDescription?.toString() == label && (it.text.isNullOrEmpty() || it.isShowingHintText) }
            }
        }
        val youtube = "https://youtu.be/$VIDEO_ID"
        val social = "https://www.facebook.com/reel/2211334455"
        click("YouTube tab") { it.contentDescription?.toString() == "YouTube" }
        setLink("Media link", youtube)
        click("enqueue YouTube video") { it.text?.toString() == "Download MP4" && it.isEnabled }
        waitFor("queued YouTube link") { store.queueJobs().any { it.request.url == youtube } }
        click("return to YouTube") { it.contentDescription?.toString() == "YouTube" }
        verifyEmpty("Media link")
        setLink("Media link", social)
        click("route video to Social") { it.text?.toString() == "Open Social tab" && it.isEnabled }
        click("enqueue social video") { it.text?.toString() == "Download MP4" && it.isEnabled }
        waitFor("queued social link") { store.queueJobs().any { it.request.url == social } }
        click("return to Social") { it.contentDescription?.toString() == "Social" }
        verifyEmpty("Social video link")
        click("return to the source form") { it.contentDescription?.toString() == "YouTube" }
        verifyEmpty("Media link")
    }

    private fun verifyVideoGestures(player: Activity) {
        val bounds = videoTouchBounds()
        val left = bounds.left + bounds.width() * 0.24f
        val right = bounds.left + bounds.width() * 0.76f
        val center = bounds.exactCenterY()
        val doubleTap = listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP, MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)
        sendGesture(right, doubleTap, List(4) { center }, listOf(0L, 30L, 115L, 145L), listOf(0L, 0L, 115L, 115L))
        waitFor("double-tap right to seek forward") {
            findNode { it.contentDescription?.toString() == "Video position" && (it.rangeInfo?.current ?: 0f) >= 10_000f }
        }
        sendGesture(left, doubleTap, List(4) { center }, listOf(0L, 30L, 115L, 145L), listOf(0L, 0L, 115L, 115L))
        waitFor("double-tap left to seek back") {
            findNode { it.contentDescription?.toString() == "Video position" && (it.rangeInfo?.current ?: 10_000f) < 10_000f }
        }

        val systemBrightness = Settings.System.getInt(targetContext.contentResolver, Settings.System.SCREEN_BRIGHTNESS, -1)
        val swipe = listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP)
        val y = listOf(.64f, .47f, .24f, .24f).map { bounds.top + bounds.height() * it }
        val times = listOf(0L, 40L, 85L, 115L)
        sendGesture(left, swipe, y, times, List(4) { 0L })
        waitFor("player window brightness override") {
            var brightness = -1f
            runOnMainSync { brightness = player.window.attributes.screenBrightness }
            brightness in .04f..1f
        }
        check(systemBrightness == Settings.System.getInt(targetContext.contentResolver, Settings.System.SCREEN_BRIGHTNESS, -1))

        val audio = targetContext.getSystemService(AudioManager::class.java)
        val stream = AudioManager.STREAM_MUSIC
        check(!audio.isVolumeFixed) { "The test emulator has fixed media volume" }
        val initialVolume = audio.getStreamVolume(stream)
        try {
            val levels = if (initialVolume < audio.getStreamMaxVolume(stream)) y
            else listOf(y[2], y[1], y[0], y[0])
            sendGesture(right, swipe, levels, times, List(4) { 0L })
            waitFor("right swipe changes Android media volume") { audio.getStreamVolume(stream) != initialVolume }
        } finally {
            audio.setStreamVolume(stream, initialVolume, 0)
        }
    }

    private fun videoTouchBounds() = viewBounds("Show or hide video controls")

    private fun viewBounds(description: String): Rect {
        val bounds = Rect()
        waitFor(description) {
            findNode {
                if (it.contentDescription?.toString() != description) false
                else {
                    it.getBoundsInScreen(bounds)
                    !bounds.isEmpty
                }
            }
        }
        return bounds
    }

    private fun sendGesture(x: Float, actions: List<Int>, y: List<Float>, times: List<Long>, down: List<Long>) {
        val base = SystemClock.uptimeMillis() - times.last()
        for (index in actions.indices) {
            val event = MotionEvent.obtain(base + down[index], base + times[index], actions[index], x, y[index], 0)
            try {
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                check(uiAutomation.injectInputEvent(event, false)) { "Could not inject video touch event" }
            } finally {
                event.recycle()
            }
        }
    }

    private fun dismissKeyboard(activity: Activity) {
        fun preventSoftInput(view: View) {
            when (view) {
                is EditText -> view.showSoftInputOnFocus = false
                is ViewGroup -> repeat(view.childCount) { preventSoftInput(view.getChildAt(it)) }
            }
        }
        runOnMainSync {
            val window = activity.window
            val root = activity.findViewById<ViewGroup>(android.R.id.content)
            activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
            preventSoftInput(root)
            root.isFocusableInTouchMode = true
            root.requestFocus()
            activity.getSystemService(InputMethodManager::class.java)
                .hideSoftInputFromWindow(root.windowToken, 0)
            window.insetsController?.hide(WindowInsets.Type.ime())
        }
        SystemClock.sleep(750)
    }

    private fun seed(store: DownloadStore) {
        val audio = listOf("Late train", "Window seat", FEATURED_TRACK).map { title ->
            seedFile(store, title, MediaKind.AUDIO, "audio.mp3", "audio/mpeg")
        }
        val video = seedFile(store, "Motion study", MediaKind.VIDEO, "playback.mp4", "video/mp4")
        val learning = store.createLocalPlaylist("Animation study", MediaKind.VIDEO)
        check(store.addPlaylistJobs(learning, listOf(video)) == 1)
        val listening = store.createLocalPlaylist("Evening rotation", MediaKind.AUDIO)
        check(store.addPlaylistJobs(listening, audio) == audio.size)
        store.savePlaylist("https://www.youtube.com/playlist?list=PL-Tellawy-Demo", "Saved from YouTube", MediaKind.AUDIO, 0, "0")

        QueueDownloads(store).enqueue(MediaRequest("https://example.com/lighting", "Lighting reference", MediaKind.VIDEO))
        val canceled = QueueDownloads(store).enqueue(MediaRequest("https://example.com/color", "Color grading notes", MediaKind.VIDEO))
        check(store.cancelQueued(canceled))
        val failed = QueueDownloads(store).enqueue(MediaRequest("https://example.com/acoustic", "Acoustic sketches", MediaKind.AUDIO))
        check(store.writableDatabase.update("jobs", ContentValues().apply {
            put("state", DownloadState.FAILED.name)
            put("message", "Source unavailable")
        }, "id = ?", arrayOf(failed.toString())) == 1)

        val now = System.currentTimeMillis()
        targetContext.getSharedPreferences("previews", Context.MODE_PRIVATE).edit()
            .putString(VIDEO_ID, JSONObject().put("title", "Big Buck Bunny")
                .put("creator", "Blender Foundation").put("cachedAt", now).toString())
            .commit()
        targetContext.getSharedPreferences("engine", Context.MODE_PRIVATE).edit().putLong("lastLaunchCheck", now).commit()
    }

    private fun seedFile(store: DownloadStore, title: String, kind: MediaKind, asset: String, mime: String): Long {
        val resolver = targetContext.contentResolver
        val uri = checkNotNull(resolver.insert(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "$title.${asset.substringAfterLast('.')}")
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/Tellawy demo")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        try {
            context.assets.open("capture/$asset").use { input ->
                checkNotNull(resolver.openOutputStream(uri)).use { input.copyTo(it) }
            }
            check(resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) == 1)
            return QueueDownloads(store).enqueue(MediaRequest("https://example.com/demo/${Uri.encode(title)}", title, kind)).also { id ->
                check(store.writableDatabase.update("jobs", ContentValues().apply {
                    put("state", DownloadState.COMPLETE.name)
                    put("progress", 100)
                    put("message", "Saved for offline use")
                    put("uri", uri.toString())
                    put("mime", mime)
                }, "id = ?", arrayOf(id.toString())) == 1)
            }
        } catch (error: Exception) {
            resolver.delete(uri, null, null)
            throw error
        }
    }

    private fun click(label: String, matches: (AccessibilityNodeInfo) -> Boolean) {
        waitFor("click $label") { findNode(click = true, matches = matches) }
    }

    @Suppress("DEPRECATION")
    private fun findNode(click: Boolean = false, matches: (AccessibilityNodeInfo) -> Boolean): Boolean {
        fun visit(node: AccessibilityNodeInfo): Boolean {
            if (node.isVisibleToUser && matches(node)) {
                if (!click) return true
                if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                var parent = node.parent
                while (parent != null) {
                    if (parent.isClickable && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        parent.recycle()
                        return true
                    }
                    val next = parent.parent
                    parent.recycle()
                    parent = next
                }
            }
            return (0 until node.childCount).any { index ->
                val child = node.getChild(index) ?: return@any false
                try {
                    visit(child)
                } finally {
                    child.recycle()
                }
            }
        }
        val root = uiAutomation.rootInActiveWindow ?: return false
        return try {
            visit(root)
        } finally {
            root.recycle()
        }
    }

    private fun waitFor(label: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 15_000
        do {
            if (condition()) return
            SystemClock.sleep(140)
        } while (SystemClock.uptimeMillis() < deadline)
        val labels = linkedSetOf<String>()
        runCatching {
            findNode { node ->
                listOfNotNull(node.text, node.contentDescription).forEach { value ->
                    if (labels.size < 24 && value.isNotBlank()) labels += value.toString().take(80)
                }
                false
            }
        }
        error("Timed out waiting for $label. Visible labels: ${labels.joinToString(" | ")}")
    }

    private fun capture(name: String) {
        waitForIdleSync()
        SystemClock.sleep(900)
        val file = File(File(targetContext.filesDir, "documentation-screens").apply { mkdirs() }, name)
        val image = checkNotNull(uiAutomation.takeScreenshot()) { "Screenshot unavailable: $name" }
        try {
            file.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            image.recycle()
        }
    }

    private companion object {
        const val VIDEO_ID = "aqz-KE-bpKQ"
        const val FEATURED_TRACK = "After the rain"
    }
}
