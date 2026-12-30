package dev.homedroid

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * SAF-to-SAF folder synchronizer.
 *
 * It works with any storage exposed by Android's Storage Access Framework (USB,
 * SD cards, shared storage, and compatible document providers). It copies data;
 * it does not expose content:// URIs as POSIX mounts.
 */
class UsbSafSyncBridgeActivity : Activity() {
    private lateinit var output: TextView
    private var sourceTree: Uri? = null
    private var destinationTree: Uri? = null
    private val prefs by lazy { getSharedPreferences("storage_bridge", MODE_PRIVATE) }
    private val executor = Executors.newSingleThreadExecutor()
    private val cancelled = AtomicBoolean(false)
    @Volatile private var running = false

    companion object {
        private const val REQUEST_SOURCE = 7401
        private const val REQUEST_DESTINATION = 7402
        private const val KEY_SOURCE = "source_tree"
        private const val KEY_DESTINATION = "destination_tree"
        private const val DIRECTORY_MIME = "vnd.android.document/directory"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Homedroid Storage Bridge 2.3"
        sourceTree = restoreTree(KEY_SOURCE)
        destinationTree = restoreTree(KEY_DESTINATION)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 24)
        }
        output = TextView(this).apply {
            textSize = 14f
            setTextIsSelectable(true)
            text = "Homedroid Storage Bridge 2.3\n" +
                "Choose a source folder and a destination folder.\n" +
                "Works with storage locations offered by Android SAF."
        }
        root.addView(ScrollView(this).apply { addView(output) },
            LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(actionButton("Select SOURCE storage / folder") { chooseTree(REQUEST_SOURCE) })
        root.addView(actionButton("Select DESTINATION storage / folder") { chooseTree(REQUEST_DESTINATION) })
        root.addView(actionButton("Start copy / synchronization") { startSync() })
        root.addView(actionButton("Cancel") { cancelled.set(true); log("Cancellation requested…") })
        root.addView(actionButton("Show saved permissions") { reportState() })
        setContentView(root)
        reportState()
    }

    private fun actionButton(label: String, action: () -> Unit) =
        Button(this).apply { text = label; setOnClickListener { action() } }

    private fun chooseTree(request: Int) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, request)
    }

    @SuppressLint("WrongConstant")
    @Deprecated("Legacy callback retained for Android 11 compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val flags = data.flags and
            (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        try {
            contentResolver.takePersistableUriPermission(uri, flags)
            when (requestCode) {
                REQUEST_SOURCE -> {
                    sourceTree = uri
                    prefs.edit().putString(KEY_SOURCE, uri.toString()).apply()
                    log("Source permission saved: $uri")
                }
                REQUEST_DESTINATION -> {
                    destinationTree = uri
                    prefs.edit().putString(KEY_DESTINATION, uri.toString()).apply()
                    log("Destination permission saved: $uri")
                }
            }
            reportState()
        } catch (e: Exception) {
            log("Could not save permission: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun restoreTree(key: String): Uri? {
        val raw = prefs.getString(key, null) ?: return null
        val uri = Uri.parse(raw)
        val valid = contentResolver.persistedUriPermissions.any {
            it.uri == uri && it.isReadPermission && it.isWritePermission
        }
        return if (valid) uri else null
    }

    private fun reportState() {
        log("Persisted grants: ${contentResolver.persistedUriPermissions.size}")
        log("SOURCE: ${sourceTree ?: "not selected"}")
        log("DESTINATION: ${destinationTree ?: "not selected"}")
        log("Existing destination files are skipped; source files are never deleted.")
    }

    private fun startSync() {
        val source = sourceTree
        val destination = destinationTree
        if (source == null || destination == null) {
            log("Select both source and destination folders first.")
            return
        }
        if (source == destination) {
            log("Source and destination are the same folder. Choose two different folders.")
            return
        }
        if (running) {
            log("A synchronization is already running.")
            return
        }
        cancelled.set(false)
        running = true
        log("Starting copy. Existing files will be skipped; nothing will be deleted.")
        executor.execute {
            try {
                val sourceId = DocumentsContract.getTreeDocumentId(source)
                val destinationId = DocumentsContract.getTreeDocumentId(destination)
                val stats = Stats()
                copyDirectory(source, sourceId, destination, destinationId, stats, 0)
                log("FINISHED: copied ${stats.files} files (${formatBytes(stats.bytes)}); " +
                    "created ${stats.directories} folders; skipped ${stats.skipped} existing items.")
                if (cancelled.get()) log("Synchronization stopped by user.")
                else log("RESULT: SUCCESS")
            } catch (e: Exception) {
                log("SYNC FAILED: ${e.javaClass.simpleName}: ${e.message}")
            } finally {
                running = false
                cancelled.set(false)
            }
        }
    }

    private class Stats {
        var files = 0
        var directories = 0
        var skipped = 0
        var bytes = 0L
    }

    private data class Entry(
        val id: String,
        val name: String,
        val mime: String
    )

    private fun children(tree: Uri, parentId: String): List<Entry> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        val result = ArrayList<Entry>()
        contentResolver.query(childrenUri, columns, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                result += Entry(cursor.getString(0), cursor.getString(1) ?: "unnamed",
                    cursor.getString(2) ?: "application/octet-stream")
            }
        } ?: throw IllegalStateException("Document provider did not return a directory listing")
        return result
    }

    private fun copyDirectory(
        source: Uri,
        sourceParentId: String,
        destination: Uri,
        destinationParentId: String,
        stats: Stats,
        depth: Int
    ) {
        checkCancelled()
        if (depth > 64) throw IllegalStateException("Directory nesting exceeds 64 levels")
        val existing = children(destination, destinationParentId).associateBy { it.name }
        for (entry in children(source, sourceParentId)) {
            checkCancelled()
            val old = existing[entry.name]
            val isDirectory = entry.mime == DIRECTORY_MIME
            if (old != null) {
                if (isDirectory && old.mime == DIRECTORY_MIME) {
                    copyDirectory(source, entry.id, destination, old.id, stats, depth + 1)
                } else {
                    stats.skipped++
                    log("Skipped existing item: ${entry.name}")
                }
                continue
            }

            val destinationParent = DocumentsContract.buildDocumentUriUsingTree(
                destination, destinationParentId
            )
            if (isDirectory) {
                val created = DocumentsContract.createDocument(
                    contentResolver, destinationParent, DIRECTORY_MIME, entry.name
                ) ?: throw IllegalStateException("Could not create destination folder: ${entry.name}")
                val newId = DocumentsContract.getDocumentId(created)
                stats.directories++
                log("Folder: ${entry.name}")
                copyDirectory(source, entry.id, destination, newId, stats, depth + 1)
            } else {
                copyFile(source, entry, destinationParent, stats)
            }
        }
    }

    private fun copyFile(source: Uri, entry: Entry, destinationParent: Uri, stats: Stats) {
        val sourceDocument = DocumentsContract.buildDocumentUriUsingTree(source, entry.id)
        val target = DocumentsContract.createDocument(
            contentResolver, destinationParent, entry.mime, entry.name
        ) ?: throw IllegalStateException("Could not create destination file: ${entry.name}")
        try {
            val input = contentResolver.openInputStream(sourceDocument)
                ?: throw IllegalStateException("Could not read source file: ${entry.name}")
            val outputStream = contentResolver.openOutputStream(target, "w")
                ?: throw IllegalStateException("Could not write destination file: ${entry.name}")
            input.use { from ->
                outputStream.use { to ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        checkCancelled()
                        val count = from.read(buffer)
                        if (count < 0) break
                        to.write(buffer, 0, count)
                        stats.bytes += count
                    }
                    to.flush()
                }
            }
            stats.files++
            if (stats.files % 10 == 0) {
                log("Progress: ${stats.files} files copied; ${formatBytes(stats.bytes)}")
            }
        } catch (e: Exception) {
            // A partial destination file must not be mistaken for a completed copy on the next run.
            try { DocumentsContract.deleteDocument(contentResolver, target) } catch (_: Exception) {}
            throw e
        }
    }

    private fun checkCancelled() {
        if (cancelled.get()) throw InterruptedException("Cancelled")
    }

    private fun formatBytes(value: Long): String = when {
        value >= 1024L * 1024 * 1024 -> "%.2f GiB".format(value / (1024.0 * 1024 * 1024))
        value >= 1024L * 1024 -> "%.1f MiB".format(value / (1024.0 * 1024))
        value >= 1024L -> "%.1f KiB".format(value / 1024.0)
        else -> "$value B"
    }

    private fun log(message: String) {
        runOnUiThread {
            if (::output.isInitialized) output.append("\n$message")
        }
    }

    override fun onDestroy() {
        cancelled.set(true)
        executor.shutdownNow()
        super.onDestroy()
    }
}
