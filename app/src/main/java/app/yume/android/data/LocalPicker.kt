package app.yume.android.data

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract as Docs
import android.provider.OpenableColumns
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException

/** Names from providers are display metadata only, never filesystem paths. */
internal suspend fun localSelection(resolver: ContentResolver, uris: List<Uri>, tree: Boolean): Selection {
    val job=currentCoroutineContext()
    val picked=mutableListOf<Picked>()
    var skipped=0
    var folder: String?=null
    fun add(uri: Uri,name: String) {
        require(uri.scheme=="content" && !uri.authority.isNullOrBlank())
        picked.add(Picked(name) { resolver.openInputStream(uri) ?: throw IOException() })
    }
    fun label(uri: Uri): String {
        val name=resolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
        return name?.takeIf { it.length in 1..255 } ?: throw IOException()
    }
    if (tree) {
        val root=uris.single()
        require(root.scheme=="content" && Docs.isTreeUri(root))
        val seen=hashSetOf<String>()
        var budget=PAGE_LIMIT
        fun walk(id: String,prefix: String,depth: Int) {
            job.ensureActive()
            if (depth>8) { skipped++; return }
            val children=Docs.buildChildDocumentsUriUsingTree(root,id)
            val fields=arrayOf(Docs.Document.COLUMN_DOCUMENT_ID,OpenableColumns.DISPLAY_NAME,Docs.Document.COLUMN_MIME_TYPE)
            try {
                requireNotNull(resolver.query(children,fields,null,null,null)).use { cursor ->
                    while (cursor.moveToNext()) {
                        job.ensureActive()
                        if (--budget<0) { skipped++; break }
                        val key=cursor.getString(0)
                        val name=cursor.getString(1)
                        if (key.isNullOrBlank() || key.length>4096 || !seen.add(key) ||
                            name.isNullOrBlank() || name.length>255 || '/' in name) { skipped++; continue }
                        if (cursor.getString(2)==Docs.Document.MIME_TYPE_DIR) walk(key,prefix+name+"/",depth+1)
                        else add(Docs.buildDocumentUriUsingTree(root,key),prefix+name)
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { skipped++ }
        }
        val rootId=Docs.getTreeDocumentId(root)
        seen.add(rootId)
        folder=runCatching { label(Docs.buildDocumentUriUsingTree(root,rootId)) }.getOrDefault("Папка")
        walk(rootId,"",0)
    } else {
        skipped=(uris.size-PAGE_LIMIT).coerceAtLeast(0)
        for (uri in uris.take(PAGE_LIMIT).distinct()) {
            job.ensureActive()
            try {
                require(uri.scheme=="content")
                add(uri,label(uri))
            } catch (_: Exception) { skipped++ }
        }
    }
    return Selection(picked,skipped,folder)
}
