package dev.homedroid
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** Experimental SAF destination registry. A content:// URI is not a POSIX mount. */
class SafStorageActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("saf_storage_experiment", MODE_PRIVATE) }
    private lateinit var status: TextView
    private var target: Uri? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Homedroid SAF storage (experimental)"
        target = restoreTarget()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32,32,32,32) }
        status = TextView(this).apply { textSize = 16f }
        root.addView(status, LinearLayout.LayoutParams(-1,0,1f))
        root.addView(button("Choose external storage destination") { chooseTarget() })
        root.addView(button("Open file synchronization") { startActivity(Intent(this, UsbSafSyncBridgeActivity::class.java)) })
        root.addView(button("Clear selected destination") { target=null; prefs.edit().remove(KEY_TARGET).apply(); refresh() })
        setContentView(root); refresh()
    }
    private fun button(label:String, action:()->Unit) = Button(this).apply { text=label; setOnClickListener { action() } }
    private fun chooseTarget() {
        val intent=Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQUEST_TARGET)
    }
    @SuppressLint("WrongConstant")
    @Deprecated("Legacy callback retained for Android 11 compatibility")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode!=REQUEST_TARGET || resultCode!=RESULT_OK) return
        val uri=data?.data ?: return
        val flags=data.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        try {
            contentResolver.takePersistableUriPermission(uri,flags); target=uri
            prefs.edit().putString(KEY_TARGET,uri.toString()).apply(); refresh()
        } catch(e:Exception) { status.text="Could not persist SAF permission: ${e.javaClass.simpleName}: ${e.message}" }
    }
    private fun restoreTarget():Uri? {
        val raw=prefs.getString(KEY_TARGET,null) ?: return null
        val uri=Uri.parse(raw)
        return uri.takeIf { saved -> contentResolver.persistedUriPermissions.any { it.uri==saved && it.isReadPermission && it.isWritePermission } }
    }
    private fun refresh() {
        status.text=if(target==null) "No external destination selected.\n\nChoose any folder exposed by Android SAF. This does not mount USB as a Linux filesystem or move service data."
        else "Logical external destination selected:\n$target\n\nPermission: persisted. Services continue using their current paths. Use explicit synchronization to copy files; no service data has been moved."
    }
    companion object { private const val REQUEST_TARGET=7510; private const val KEY_TARGET="logical_destination_tree" }
}
