package me.zhanghai.android.files.storage

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.lifecycle.LiveData
import java8.nio.file.Path
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.compat.registerReceiverCompat
import me.zhanghai.android.files.provider.document.createDocumentTreeRootPath

data class SystemDocumentRoot(
    val authority: String,
    val rootId: String,
    val documentId: String,
    val title: String,
    val localOnly: Boolean
) {
    val path: Path
        get() = DocumentsContract.buildTreeDocumentUri(authority, documentId)
            .createDocumentTreeRootPath()
}

/** Provider queries run off the main thread because a provider may contact a server. */
object SystemDocumentRootsLiveData : LiveData<List<SystemDocumentRoot>>(emptyList()) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var refreshJob: Job? = null
    private var receiverRegistered = false
    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = refresh()
    }
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = refresh()
    }

    override fun onActive() {
        if (application.checkSelfPermission(Manifest.permission.MANAGE_DOCUMENTS)
            != PackageManager.PERMISSION_GRANTED) {
            return
        }
        application.registerReceiverCompat(receiver, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        receiverRegistered = true
        refresh()
    }

    override fun onInactive() {
        refreshJob?.cancel()
        application.contentResolver.unregisterContentObserver(observer)
        if (receiverRegistered) {
            application.unregisterReceiver(receiver)
            receiverRegistered = false
        }
    }

    private fun refresh() {
        refreshJob?.cancel()
        refreshJob = scope.launch {
            val resolver = application.contentResolver
            resolver.unregisterContentObserver(observer)
            val roots = mutableListOf<SystemDocumentRoot>()
            val providers = application.packageManager.queryIntentContentProviders(
                Intent(DocumentsContract.PROVIDER_INTERFACE), 0
            )
            for (resolved in providers) {
                coroutineContext.ensureActive()
                val provider = resolved.providerInfo ?: continue
                if (provider.readPermission != Manifest.permission.MANAGE_DOCUMENTS
                    || provider.writePermission != Manifest.permission.MANAGE_DOCUMENTS) {
                    continue
                }
                for (authority in provider.authority.split(';')) {
                    if (authority == "${BuildConfig.APPLICATION_ID}.documents") continue
                    val uri = DocumentsContract.buildRootsUri(authority)
                    try {
                        withContext(Dispatchers.Main.immediate) {
                            resolver.registerContentObserver(uri, true, observer)
                        }
                        resolver.query(uri, PROJECTION, null, null, null)?.use { cursor ->
                            while (cursor.moveToNext()) {
                                val documentId = cursor.getString(1) ?: continue
                                val flags = cursor.getInt(3)
                                roots += SystemDocumentRoot(
                                    authority, cursor.getString(0), documentId,
                                    cursor.getString(2) ?: provider.loadLabel(
                                        application.packageManager
                                    ).toString(),
                                    flags and DocumentsContract.Root.FLAG_LOCAL_ONLY != 0
                                )
                            }
                        }
                    } catch (e: Exception) {
                        Log.w("SystemDocumentRoots", "Cannot load roots for $authority", e)
                    }
                }
            }
            coroutineContext.ensureActive()
            postValue(roots.sortedBy { it.title })
        }
    }

    private val PROJECTION = arrayOf(
        DocumentsContract.Root.COLUMN_ROOT_ID,
        DocumentsContract.Root.COLUMN_DOCUMENT_ID,
        DocumentsContract.Root.COLUMN_TITLE,
        DocumentsContract.Root.COLUMN_FLAGS
    )
}
