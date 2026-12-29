package dev.homedroid

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.database.Cursor
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.DateFormat
import java.util.Date

/**
 * Isolated SAF diagnostic screen. It tests the Android document-provider interface;
 * it deliberately does not pretend a content:// URI is a POSIX mount for Alpine.
 */
class UsbSafDiagnosticActivity : Activity() {
    private lateinit var output: TextView
    private var tree: Uri? = null
    private val requestTree = 7311

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "USB SAF diagnostic"
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 24)
        }
        output = TextView(this).apply { textSize = 14f; text = "Select the Kingston USB drive to begin."; setTextIsSelectable(true) }
        val scroll = ScrollView(this).apply { addView(output) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(Button(this).apply {
            text = "Select USB drive"
            setOnClickListener {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                }
                @Suppress("DEPRECATION")
                startActivityForResult(intent, requestTree)
            }
        }, LinearLayout.LayoutParams(-1, -2))
        root.addView(Button(this).apply {
            text = "Run read/write test"
            setOnClickListener { runTest() }
        }, LinearLayout.LayoutParams(-1, -2))
        root.addView(Button(this).apply {
            text = "Recheck saved permission"
            setOnClickListener { reportPersisted() }
        }, LinearLayout.LayoutParams(-1, -2))
        setContentView(root)
        reportPersisted()
    }

    @Deprecated("Legacy result callback is retained for Android 11 compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != requestTree || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val flags = (data.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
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
        grants.forEach { log("  ${it.uri} read=${it.isReadPermission} write=${it.isWritePermission}") }
        if (tree == null) tree = grants.firstOrNull { it.isReadPermission }?.uri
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
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_FLAGS
            )
            var count = 0
            contentResolver.query(children, columns, null, null, null)?.use { c ->
                while (c.moveToNext() && count < 30) {
                    log("  ${c.getString(1)} | ${c.getString(2)} | size=${if (c.isNull(3)) "?" else c.getLong(3).toString()}")
                    count++
                }
            }
            log("Listed entries: $count (maximum 30 shown)")
            log("Note: SAF does not guarantee total capacity/free-space information.")
        } catch (e: Exception) {
            log("Listing failed: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun runTest() {
        val uri = tree ?: contentResolver.persistedUriPermissions.firstOrNull { it.isWritePermission }?.uri
        if (uri == null) { log("Select the USB drive first."); return }
        try {
            val docId = DocumentsContract.getTreeDocumentId(uri)
            val parent = DocumentsContract.buildDocumentUriUsingTree(uri, docId)
            val name = "homedroid-saf-test-${System.currentTimeMillis()}.txt"
            val file = DocumentsContract.createDocument(contentResolver, parent, "text/plain", name)
                ?: throw IllegalStateException("DocumentProvider did not create the test file")
            val payload = "Homedroid SAF test ${DateFormat.getDateTimeInstance().format(Date())}\n".toByteArray(Charsets.UTF_8)
            contentResolver.openOutputStream(file, "wt")?.use { it.write(payload); it.flush() }
                ?: throw IllegalStateException("Could not open test file for writing")
            val read = contentResolver.openInputStream(file)?.use { it.readBytes() }
                ?: throw IllegalStateException("Could not open test file for reading")
            if (!read.contentEquals(payload)) throw IllegalStateException("Read-back content differs from written content")
            log("WRITE: OK (${payload.size} bytes)")
            log("READ-BACK: OK")
            val deleted = DocumentsContract.deleteDocument(contentResolver, file)
            log("DELETE: ${if (deleted) "OK" else "provider returned false"}")
            log("SAF test complete. No existing files were modified.")
        } catch (e: Exception) {
            log("READ/WRITE TEST FAILED: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun log(message: String) {
        runOnUiThread {
            val stamp = DateFormat.getTimeInstance().format(Date())
            output.append("\n[$stamp] $message")
        }
    }
}
