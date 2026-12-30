package dev.homedroid

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.security.MessageDigest
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Isolated USB SAF benchmark. Uses only the selected DocumentProvider tree;
 * it does not mount content:// as a POSIX path or modify existing user files.
 */
class UsbSafDiagnosticActivity : Activity() {
    private lateinit var output: TextView
    private var tree: Uri? = null
    private val requestTree = 7311
    private val cancelled = AtomicBoolean(false)
    private val executor = Executors.newSingleThreadExecutor()
    @Volatile private var running = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "USB SAF Bridge 2.2"
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 24)
        }
        output = TextView(this).apply {
            textSize = 14f
            text = "USB SAF Bridge 2.2\nSelect the Kingston USB drive to begin."
            setTextIsSelectable(true)
        }
        root.addView(ScrollView(this).apply { addView(output) },
            LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(actionButton("Select USB drive") { selectTree() })
        root.addView(actionButton("Test 10 MB") { startBenchmark(10L * 1024 * 1024) })
        root.addView(actionButton("Test 100 MB") { startBenchmark(100L * 1024 * 1024) })
        root.addView(actionButton("Test 1 GB") { startBenchmark(1024L * 1024 * 1024) })
        root.addView(actionButton("Cancel test") { cancelled.set(true); log("Cancellation requested…") })
        root.addView(actionButton("Recheck saved permission") { reportPersisted() })
        setContentView(root)
        reportPersisted()
    }

    private fun actionButton(label: String, action: () -> Unit) =
        Button(this).apply { text = label; setOnClickListener { action() } }

    private fun selectTree() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, requestTree)
    }

    @SuppressLint("WrongConstant")
    @Deprecated("Legacy result callback is retained for Android 11 compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != requestTree || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val flags = data.flags and
            (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        try {
            contentResolver.takePersistableUriPermission(uri, flags)
            tree = uri
            log("SAF permission persisted. Flags=$flags")
            log("Tree URI: $uri")
            inspectTree(uri)
        } catch (e: Exception) {
            log("Could not persist SAF permission: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun reportPersisted() {
        val grants = contentResolver.persistedUriPermissions
        log("Persisted URI grants: ${grants.size}")
        grants.forEach {
            log("  ${it.uri} read=${it.isReadPermission} write=${it.isWritePermission}")
        }
        if (tree == null) tree = grants.firstOrNull { it.isReadPermission && it.isWritePermission }?.uri
        tree?.let { inspectTree(it) }
    }

    private fun inspectTree(uri: Uri) {
        log("Inspecting selected document tree…")
        try {
            val docId = DocumentsContract.getTreeDocumentId(uri)
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(uri, docId)
            val columns = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE
            )
            var count = 0
            contentResolver.query(children, columns, null, null, null)?.use { c ->
                while (c.moveToNext() && count < 30) {
                    val size = if (c.isNull(3)) "?" else c.getLong(3).toString()
                    log("  ${c.getString(1)} | ${c.getString(2)} | size=$size")
                    count++
                }
            }
            log("Listed entries: $count (maximum 30 shown)")
            log("Free space: not guaranteed by Android SAF; benchmark results are authoritative for actual writes.")
        } catch (e: Exception) {
            log("Listing failed: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun startBenchmark(bytes: Long) {
        val uri = tree ?: contentResolver.persistedUriPermissions
            .firstOrNull { it.isReadPermission && it.isWritePermission }?.uri
        if (uri == null) { log("Select the USB drive first."); return }
        if (running) { log("A test is already running."); return }
        cancelled.set(false)
        running = true
        log("Starting ${formatBytes(bytes)} test. Temporary file will be deleted afterwards.")
        executor.execute {
            try {
                benchmark(uri, bytes)
            } finally {
                running = false
                cancelled.set(false)
            }
        }
    }

    private fun benchmark(treeUri: Uri, totalBytes: Long) {
        var testFile: Uri? = null
        val start = System.nanoTime()
        try {
            val treeId = DocumentsContract.getTreeDocumentId(treeUri)
            val parent = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeId)
            val fileName = "homedroid-saf-benchmark-${totalBytes}-${System.currentTimeMillis()}.bin"
            testFile = DocumentsContract.createDocument(
                contentResolver, parent, "application/octet-stream", fileName
            ) ?: throw IllegalStateException("DocumentProvider did not create the temporary test file")

            val block = ByteArray(1024 * 1024)
            for (i in block.indices) block[i] = ((i * 31 + 17) and 0xff).toByte()
            val writeDigest = MessageDigest.getInstance("SHA-256")
            var written = 0L
            contentResolver.openOutputStream(testFile, "w")?.buffered(1024 * 1024)?.use { stream ->
                while (written < totalBytes) {
                    checkCancelled()
                    val count = minOf(block.size.toLong(), totalBytes - written).toInt()
                    stream.write(block, 0, count)
                    writeDigest.update(block, 0, count)
                    written += count
                    if (written % (8L * 1024 * 1024) == 0L || written == totalBytes) {
                        reportProgress("Writing", written, totalBytes, start)
                    }
                }
                stream.flush()
            } ?: throw IllegalStateException("Could not open temporary file for writing")

            val expectedHash = writeDigest.digest()
            val readDigest = MessageDigest.getInstance("SHA-256")
            var read = 0L
            val readStart = System.nanoTime()
            contentResolver.openInputStream(testFile)?.buffered(1024 * 1024)?.use { stream ->
                val buffer = ByteArray(1024 * 1024)
                while (true) {
                    checkCancelled()
                    val count = stream.read(buffer)
                    if (count < 0) break
                    readDigest.update(buffer, 0, count)
                    read += count
                    if (read % (8L * 1024 * 1024) < count || read == totalBytes) {
                        reportProgress("Reading", read, totalBytes, readStart)
                    }
                }
            } ?: throw IllegalStateException("Could not open temporary file for reading")

            val actualHash = readDigest.digest()
            if (read != totalBytes) {
                throw IllegalStateException("Read size mismatch: expected $totalBytes bytes, got $read")
            }
            val hashOk = expectedHash.contentEquals(actualHash)
            val elapsedSeconds = (System.nanoTime() - start) / 1_000_000_000.0
            val mbPerSecond = if (elapsedSeconds > 0) totalBytes / 1024.0 / 1024.0 / elapsedSeconds else 0.0
            log("WRITE: OK (${formatBytes(written)})")
            log("READ-BACK: OK (${formatBytes(read)})")
            log("SHA-256: ${if (hashOk) "MATCH" else "MISMATCH"}")
            log("Write + read elapsed: ${String.format(Locale.US, "%.1f", elapsedSeconds)} s")
            log("Average combined throughput: ${String.format(Locale.US, "%.2f", mbPerSecond)} MiB/s")
            log("SHA-256: ${actualHash.joinToString("") { "%02x".format(it) }}")
            if (!hashOk) throw IllegalStateException("SHA-256 mismatch: data integrity check failed")
            log("RESULT: PASS")
        } catch (e: Exception) {
            val reason = if (e is InterruptedException || cancelled.get()) "CANCELLED" else "FAILED"
            log("$reason: ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            if (testFile != null) {
                try {
                    val deleted = DocumentsContract.deleteDocument(contentResolver, testFile!!)
                    log("TEMP FILE CLEANUP: ${if (deleted) "OK" else "provider returned false"}")
                } catch (e: Exception) {
                    log("WARNING: could not delete temporary file automatically: ${e.message}")
                    log("Check the USB root for a file named homedroid-saf-benchmark-*.bin")
                }
            }
        }
    }

    private fun checkCancelled() {
        if (cancelled.get()) throw InterruptedException("Cancelled by user")
    }

    private fun reportProgress(label: String, done: Long, total: Long, startNanos: Long) {
        val seconds = ((System.nanoTime() - startNanos) / 1_000_000_000.0).coerceAtLeast(0.001)
        val speed = done / 1024.0 / 1024.0 / seconds
        log("$label: ${formatBytes(done)} / ${formatBytes(total)} (${String.format(Locale.US, "%.1f", done * 100.0 / total)}%) — ${String.format(Locale.US, "%.2f", speed)} MiB/s")
    }

    private fun formatBytes(bytes: Long): String =
        if (bytes >= 1024L * 1024 * 1024) String.format(Locale.US, "%.2f GiB", bytes / (1024.0 * 1024 * 1024))
        else String.format(Locale.US, "%.0f MiB", bytes / (1024.0 * 1024))

    private fun log(message: String) {
        runOnUiThread {
            val stamp = DateFormat.getTimeInstance().format(Date())
            output.append("\n[$stamp] $message")
        }
    }

    override fun onDestroy() {
        cancelled.set(true)
        executor.shutdownNow()
        super.onDestroy()
    }
}
