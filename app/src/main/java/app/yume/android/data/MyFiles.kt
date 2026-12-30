package app.yume.android.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.AtomicFile
import android.util.Base64
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.*
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipFile
import kotlin.math.*

internal const val PAGE_LIMIT = 1500
private const val MB = 1048576L
private const val IMAGE_LIMIT = 48*MB
private const val BOOK_LIMIT = 512*MB
private const val RESERVE = 64*MB
private val images = setOf("png","jpg","jpeg","webp","gif")
private val chunks = Regex("[0-9]+|[^0-9]+")
private val gate = Mutex()

internal val pageOrder = Comparator<String> { a,b ->
    val left = chunks.findAll(a.lowercase()).iterator()
    val right = chunks.findAll(b.lowercase()).iterator()
    while (left.hasNext() && right.hasNext()) {
        val x = left.next().value
        val y = right.next().value
        if (x == y) continue
        if (x.first() in '0'..'9' && y.first() in '0'..'9') {
            val m = x.trimStart('0')
            val n = y.trimStart('0')
            if (m.length != n.length) return@Comparator m.length.compareTo(n.length)
            if (m != n) return@Comparator m.compareTo(n)
        } else return@Comparator x.compareTo(y)
    }
    left.hasNext().compareTo(right.hasNext()).takeIf { it != 0 } ?: a.compareTo(b)
}

internal data class Picked(val name: String, val open: () -> InputStream)
internal data class Selection(val files: List<Picked>, val errors: Int = 0, val folder: String? = null)
internal data class ImportResult(val books: Int, val rejected: Int)
internal data class ImportedBook(val id: String, val name: String, val kind: String, val count: Int,
                              val page: Int = 0, val notes: Map<Int,String> = emptyMap(), val offset: Int = 0) {
    val isText get() = kind in textKinds
    init {
        require(UUID.fromString(id).toString() == id && count in 1..(if (isText) MAX_BLOCKS else PAGE_LIMIT) && offset in 0..4096 && page in 0 until count)
        require(notes.all { it.key in 0 until count && it.value.length<=2000 })
    }
    fun json() = JSONObject().put("name",name).put("kind",kind).put("count",count)
        .put("page",page).put("offset",offset).put("notes",JSONObject(notes.mapKeys { it.key.toString() }))
    companion object {
        fun read(id: String, o: JSONObject): ImportedBook {
            val notes=o.getJSONObject("notes")
            return ImportedBook(id,o.getString("name"),o.getString("kind"),o.getInt("count"),o.getInt("page"),
                notes.keys().asSequence().associate { it.toInt() to notes.getString(it) },o.optInt("offset",0))
        }
    }
}

internal interface LocalPdf {
    fun pages(file: File, checkActive: ()->Unit): Int
    fun render(file: File, index: Int, limit: Int): Bitmap
}

internal object AndroidPdf : LocalPdf {
    private fun <T> pdf(file: File, block: (PdfRenderer)->T): T {
        return ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use(block)
        }
    }

    override fun pages(file: File, checkActive: ()->Unit): Int = pdf(file) { doc ->
        require(doc.pageCount in 1..PAGE_LIMIT)
        repeat(doc.pageCount) { i ->
            checkActive()
            doc.openPage(i).use { require(it.width>0 && it.height>0) }
        }
        doc.pageCount
    }

    override fun render(file: File,index: Int,limit: Int): Bitmap = pdf(file) { doc ->
        doc.openPage(index).use { page ->
            val scale=min(limit.toDouble()/max(page.width,page.height),
                sqrt(8_000_000.0/page.width/page.height))
            val target=Bitmap.createBitmap(max(1,(page.width*scale).roundToInt()),
                max(1,(page.height*scale).roundToInt()),Bitmap.Config.ARGB_8888)
            target.eraseColor(Color.WHITE)
            page.render(target,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            target
        }
    }
}

internal class MyFiles(ctx: Context, private val session: Session,
                       private val pdfReader: LocalPdf = AndroidPdf,
                       private val available: (File)->Long = { it.usableSpace }) {
    private val owner = Base64.encodeToString(session.owner.toByteArray(),Base64.URL_SAFE or Base64.NO_WRAP)
    private val root = File(ctx.noBackupFilesDir,"MyFiles16/$owner")
    private fun checkOwner() {
        session.checkCurrent()
        require(session.owner.isNotBlank() && session.owner!="pending")
    }
    private fun write(dir: File, book: ImportedBook) {
        val file = AtomicFile(File(dir,"book.json"))
        val encoded = book.json().toString().toByteArray()
        val out = file.startWrite()
        try {
            out.write(encoded)
            out.fd.sync()
            checkOwner()
            file.finishWrite(out)
        } catch (e: Throwable) { file.failWrite(out); throw e }
        check(file.readFully().contentEquals(encoded))
    }
    suspend fun list(): List<ImportedBook> = gate.withLock {
        checkOwner()
        root.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith(".") }
            .mapNotNull { dir ->
                try {
                    val raw = AtomicFile(File(dir,"book.json")).readFully()
                    ImportedBook.read(dir.name,JSONObject(raw.decodeToString()))
                } catch (_: Exception) { null }
            }.sortedWith { a,b -> pageOrder.compare(a.name,b.name) }.also { checkOwner() }
    }
    suspend fun save(book: ImportedBook) = gate.withLock {
        checkOwner()
        val dir=File(root,book.id)
        require(dir.isDirectory)
        write(dir,book)
    }

    private fun validatePdf(file: File) {
        RandomAccessFile(file,"r").use { input ->
            require(input.readInt()==0x25504446 && input.read()==45)
            val tail=ByteArray(min(input.length(),1024L).toInt())
            input.seek(input.length()-tail.size)
            input.readFully(tail)
            require("%%EOF" in tail.decodeToString())
        }
    }

    // Check the end record before ZipFile allocates the central directory.
    // Multi-disk, ZIP64 and unusually large metadata are outside the mobile import limits.
    private fun checkDirectory(src: File) {
        RandomAccessFile(src,"r").use { file ->
            val end=ByteArray(min(file.length(),65557L).toInt())
            file.seek(file.length()-end.size)
            file.readFully(end)
            fun u16(i: Int)=(end[i].toInt() and 255) or ((end[i+1].toInt() and 255) shl 8)
            fun u32(i: Int)=u16(i)+65536L*u16(i+2)
            val offset=(end.size-22 downTo 0).first {
                u32(it)==0x06054b50L && it+22+u16(it+20)==end.size
            }
            require(u32(offset+4)==0L && u16(offset+8)==u16(offset+10))
            require(u16(offset+10) in 1..PAGE_LIMIT*2 && u32(offset+12)<=4*MB)
            require(u32(offset+16)+u32(offset+12)==file.length()-end.size+offset)
        }
    }

    private fun verifyImage(file: File) {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds=true }
        BitmapFactory.decodeFile(file.path,size)
        require(size.outWidth in 1..65535 && size.outHeight in 1..65535 &&
            size.outWidth.toLong()*size.outHeight <= 120_000_000)
        RandomAccessFile(file,"r").use { input ->
            when (size.outMimeType) {
                "image/png" -> { input.seek(input.length()-8); require(input.readInt()==0x49454e44 && input.readInt()==0xae426082.toInt()) }
                "image/jpeg" -> { input.seek(input.length()-2); require(input.readUnsignedShort()==0xffd9) }
                "image/webp" -> { input.seek(4); require(Integer.reverseBytes(input.readInt()).toLong()+8==input.length()) }
                "image/gif" -> { input.seek(input.length()-1); require(input.read()==0x3b) }
                else -> error("Неподдерживаемый формат")
            }
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize=1
            while (max(size.outWidth,size.outHeight)>1024*inSampleSize) inSampleSize*=2
        }
        requireNotNull(BitmapFactory.decodeFile(file.path,opts)).recycle()
    }

    fun text(book: ImportedBook): List<Block> {
        checkOwner()
        val blocks=LocalText.read(File(root,book.id+"/source"),book.kind)
        checkOwner()
        require(blocks.size==book.count)
        return blocks
    }

    fun render(book: ImportedBook, index: Int, zoom: Boolean): Bitmap {
        checkOwner()
        require(index in 0 until book.count)
        val dir=File(root,book.id)
        val limit=if (zoom) 4096 else 2560
        val bitmap = if (book.kind=="PDF") {
            pdfReader.render(File(dir,"source"),index,limit)
        } else {
            val file=File(dir,"page-$index")
            val size=BitmapFactory.Options().apply { inJustDecodeBounds=true }
            BitmapFactory.decodeFile(file.path,size)
            require(size.outWidth>0 && size.outHeight>0)
            val opts=BitmapFactory.Options().apply {
                inSampleSize=1
                while (max(size.outWidth,size.outHeight)>limit*inSampleSize ||
                    size.outWidth.toLong()*size.outHeight>8_000_000L*inSampleSize*inSampleSize) inSampleSize*=2
            }
            requireNotNull(BitmapFactory.decodeFile(file.path,opts))
        }
        checkOwner()
        return bitmap
    }

    suspend fun ingest(selection: Selection): ImportResult = gate.withLock {
        checkOwner()
        require(root.mkdirs() || root.isDirectory)
        require(selection.files.size<=PAGE_LIMIT)
        // Only unfinished private staging directories are eligible for cleanup.
        root.listFiles()?.filter { it.name.startsWith(".incoming-") }?.forEach { it.deleteRecursively() }
        val job=currentCoroutineContext()
        fun active() { job.ensureActive(); checkOwner() }
        var remaining=1024*MB
        var rejected=selection.errors
        var committed=0
        fun copy(input: InputStream, file: File, limit: Long, crc: CRC32?=null) {
            input.use { stream ->
                val buffer=ByteArray(65536)
                FileOutputStream(file).use { output ->
                    var total=0L
                    var allowance=0L
                    while (true) {
                        active()
                        val n=stream.read(buffer)
                        if (n<0) break
                        require(n>0)
                        total+=n
                        remaining-=n
                        require(total<=limit && remaining>=0)
                        if (allowance<n) allowance=available(root)-RESERVE
                        require(allowance>=n)
                        allowance-=n
                        crc?.update(buffer,0,n)
                        output.write(buffer,0,n)
                    }
                    require(total>0)
                    output.fd.sync()
                }
            }
        }
        fun attempt(name: String, kind: String, create: (File)->Int) {
            active()
            val id=UUID.randomUUID().toString()
            val stage=File(root,".incoming-$id")
            try {
                check(stage.mkdir())
                val count=create(stage)
                if (count==0) return
                active()
                write(stage,ImportedBook(id,name.take(240),kind,count))
                active()
                check(stage.renameTo(File(root,id)))
                committed++
            } catch (e: CancellationException) { throw e }
            catch (_: OutOfMemoryError) { rejected++ }
            catch (_: Exception) { rejected++ }
            finally { if (stage.exists()) stage.deleteRecursively() }
        }
        fun unzip(src: File, dir: File): Int {
            checkDirectory(src)
            ZipFile(src).use { zip ->
                require(zip.size() in 1..PAGE_LIMIT*2)
                val names=hashSetOf<String>()
                var expanded=0L
                val entries=zip.entries().asSequence().filter { item ->
                    active()
                    val path=item.name
                    require(path.length in 1..512 && !path.startsWith('/') && '\\' !in path && ':' !in path &&
                        path.none { it.isISOControl() } && path.trimEnd('/').split('/').none { it in setOf("",".","..") })
                    require(names.add(path.lowercase()))
                    require(item.size in 0..IMAGE_LIMIT && item.compressedSize>=0 &&
                        item.size<=max(1L,item.compressedSize)*200)
                    expanded+=item.size
                    require(expanded<=BOOK_LIMIT)
                    !item.isDirectory && path.substringAfterLast('.',"").lowercase() in images
                }.toList().sortedWith { a,b -> pageOrder.compare(a.name,b.name) }
                require(entries.size in 1..PAGE_LIMIT)
                entries.forEachIndexed { index,entry ->
                    val crc=CRC32()
                    val file=File(dir,"page-$index")
                    copy(zip.getInputStream(entry),file,entry.size,crc)
                    require(file.length()==entry.size && crc.value==entry.crc)
                    verifyImage(file)
                }
                return entries.size
            }
        }
        val pictures=mutableListOf<Picked>()
        for (picked in selection.files) {
            active()
            val ext=picked.name.substringAfterLast('.',"").lowercase()
            when (ext) {
                in images -> pictures.add(picked)
                "txt","html","htm","xhtml" -> attempt(picked.name,ext.uppercase()) { dir ->
                    val source=File(dir,"source")
                    copy(picked.open(),source,TEXT_LIMIT)
                    active()
                    LocalText.read(source,ext.uppercase()).size
                }
                "zip","cbz","pdf" -> attempt(picked.name,ext.uppercase()) { dir ->
                    val src=File(dir,"source")
                    copy(picked.open(),src,BOOK_LIMIT)
                    if (ext=="pdf") {
                        validatePdf(src)
                        pdfReader.pages(src,::active)
                    } else unzip(src,dir)
                }
                else -> rejected++
            }
        }
        if (pictures.isNotEmpty()) {
            pictures.sortWith { a,b -> pageOrder.compare(a.name,b.name) }
            attempt(selection.folder ?: pictures.first().name,"Изображения") { dir ->
                var count=0
                var used=0L
                for (pic in pictures) {
                    val dest=File(dir,"page-$count")
                    try {
                        active()
                        copy(pic.open(),dest,min(IMAGE_LIMIT,BOOK_LIMIT-used))
                        verifyImage(dest)
                        used+=dest.length()
                        count++
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { dest.delete(); rejected++ }
                }
                count
            }
        }
        active()
        ImportResult(committed,rejected)
    }
}
