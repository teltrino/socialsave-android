package com.sahab.downloader

import android.app.Activity
import android.app.Instrumentation
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import org.json.JSONObject
import java.io.File

class DocumentationScreens : Instrumentation() {
    private var captureRequested = false
    private var libraryVerificationRequested = false

    override fun onCreate(arguments: Bundle) {
        super.onCreate(arguments)
        captureRequested = arguments.getString("captureScreenshots") == "1"
        libraryVerificationRequested = arguments.getString("verifyLibrary") == "1"
        start()
    }

    override fun onStart() {
        val result = Bundle()
        try {
            check(captureRequested != libraryVerificationRequested) {
                "Choose -e captureScreenshots 1 or -e verifyLibrary 1."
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

                if (!findNode { it.text?.toString() == FEATURED_TRACK }) {
                    click("Audio filter") { it.text?.toString() == "Audio" }
                }
                click(FEATURED_TRACK) { it.text?.toString() == FEATURED_TRACK }
                waitFor("playing demo track") { PlaybackService.state?.playing == true }
                click("mini-player") { it.contentDescription?.endsWith("open player", ignoreCase = true) == true }
                waitFor("Now Playing") { findNode { it.text?.toString() == "Now Playing" } }
                capture("05-now-playing.png")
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
        val video = seedFile(store, "Motion study", MediaKind.VIDEO, "video.mp4", "video/mp4")
        val learning = store.createLocalPlaylist("Animation study", MediaKind.VIDEO)
        check(store.addPlaylistJobs(learning, listOf(video)) == 1)
        val listening = store.createLocalPlaylist("Evening rotation", MediaKind.AUDIO)
        check(store.addPlaylistJobs(listening, audio) == audio.size)
        store.savePlaylist("https://www.youtube.com/playlist?list=PL-Tellawy-Demo", "Saved from YouTube", MediaKind.AUDIO, 0, "0")

        store.enqueue(MediaRequest("https://example.com/lighting", "Lighting reference", MediaKind.VIDEO))
        val canceled = store.enqueue(MediaRequest("https://example.com/color", "Color grading notes", MediaKind.VIDEO))
        check(store.cancelQueued(canceled))
        val failed = store.enqueue(MediaRequest("https://example.com/acoustic", "Acoustic sketches", MediaKind.AUDIO))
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
            return store.enqueue(MediaRequest("https://example.com/demo/${Uri.encode(title)}", title, kind)).also { id ->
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
