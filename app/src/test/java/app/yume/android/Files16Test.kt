package app.yume.android

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import app.yume.android.data.*
import app.yume.android.ui.*
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import android.content.*
import android.content.pm.ProviderInfo
import android.database.MatrixCursor
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.core.app.ActivityOptionsCompat
import org.robolectric.shadows.ShadowContentResolver
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Files16Test {
    @get:org.junit.Rule val compose = createEmptyComposeRule()
    private val ctx get()=KV.context
    private val root get()=File(ctx.noBackupFilesDir,"MyFiles16").listFiles()!!.single()
    private val shelf get()=MyFiles(ctx,Sessions.current)
    private val red=android.graphics.Color.RED
    private val blue=android.graphics.Color.BLUE
    private fun png(color: Int): ByteArray {
        val bytes=ByteArrayOutputStream()
        val b=Bitmap.createBitmap(64,96,Bitmap.Config.ARGB_8888)
        b.eraseColor(color)
        check(b.compress(Bitmap.CompressFormat.PNG,100,bytes))
        return bytes.toByteArray()
    }
    private fun zip(vararg entries: Pair<String,ByteArray>): ByteArray {
        val bytes=ByteArrayOutputStream()
        ZipOutputStream(bytes).use { out ->
            for ((name,data) in entries) {
                out.putNextEntry(ZipEntry(name))
                out.write(data)
                out.closeEntry()
            }
        }
        return bytes.toByteArray()
    }
    private fun pick(name: String,data: ByteArray)=Picked(name) { data.inputStream() }

    @Before fun setup() {
        KV.init(RuntimeEnvironment.getApplication())
        DownloadManager.workScheduler={}
        Sessions.start("guest",null)
        Sessions.switch("user-1",null)
        Prefs.selectPlatform("manga")
    }

    @Test fun cbzOrderAndBytesSurviveReopen() = runBlocking {
        val first=png(red)
        val archive=zip("ch1/10.png" to png(blue),"ch1/2.png" to first)
        val before=KV.all()
        assertEquals(ImportResult(1,0),shelf.ingest(Selection(listOf(pick("A.cbz",archive)))))
        val b=shelf.list().single()
        assertEquals(2,b.count)
        assertEquals(red,shelf.render(b,0,true).getPixel(1,1))
        assertEquals(blue,shelf.render(b,1,false).getPixel(1,1))
        shelf.save(b.copy(page=1,notes=mapOf(1 to "Здесь")))
        val reloaded=shelf.list().single()
        assertEquals(1,reloaded.page)
        assertEquals("Здесь",reloaded.notes[1])
        assertArrayEquals(archive,File(root,b.id+"/source").readBytes())
        assertArrayEquals(first,File(root,b.id+"/page-0").readBytes())
        assertEquals(before,KV.all())
        assertTrue(HistoryStore.items.isEmpty())
    }

    @Test fun unsafeZipAndBrokenPagesNeverCommit() = runBlocking {
        val page=png(red)
        val bad=listOf(zip("../bad.png" to page),zip("/bad.png" to page),
            zip("a\\b.png" to page),zip("ok.png" to page,"junk" to ByteArray(1024*1024)),
            zip("ok.png" to page,"broken.png" to page.copyOf(page.size-8)),
            zip("ok.png" to page,"OK.png" to page),zip("info.txt" to byteArrayOf(1)),
            zip("tiny.png" to page).copyOf(32))
        val batch=bad.mapIndexed { i,data -> pick("$i.zip",data) } +
            listOf(pick("good.png",page),pick("bad.pdf",page),pick("no.png",byteArrayOf(1)))
        assertEquals(ImportResult(1,bad.size+2),shelf.ingest(Selection(batch)))
        assertEquals("good.png",shelf.list().single().name)
        assertEquals(1,root.listFiles()!!.size)
        assertFalse(File(root,"bad.png").exists())
    }

    @Test fun interruptedReadNoSpaceAndStaleSessionProtectExistingBook() = runBlocking {
        val good=pick("keep.png",png(red))
        shelf.ingest(Selection(listOf(good)))
        val kept=shelf.list()
        assertEquals(ImportResult(0,1),MyFiles(ctx,Sessions.current) { 1L }.ingest(Selection(listOf(good))))
        val bad=Picked("interrupt.zip") { object : java.io.InputStream() {
            override fun read(): Int = throw java.io.IOException()
        } }
        assertEquals(ImportResult(0,1),shelf.ingest(Selection(listOf(bad))))
        assertEquals(kept,shelf.list())
        assertEquals(1,root.listFiles()!!.size)
        val stale=shelf
        Sessions.switch("user-2",null)
        assertTrue(shelf.list().isEmpty())
        assertTrue(runCatching { stale.save(kept.single().copy(notes=mapOf(0 to "чужое"))) }.isFailure)
        Sessions.switch("user-1",null)
        assertEquals(kept,shelf.list())
    }

    @Test fun naturalOrderHandlesHugeNumbers() {
        val files=listOf("10/1","2/12","2/3","2/999999999999999999999")
        assertEquals(listOf("2/3","2/12","2/999999999999999999999","10/1"),files.sortedWith(pageOrder))
    }

    @Test fun twoPagePdf() = runBlocking {
        val bytes=ByteArrayOutputStream()
        fun put(s: String) = bytes.write(s.toByteArray())
        fun fill(rgb: String): String {
            val commands="$rgb rg 0 0 120 160 re f\n"
            return "<< /Length ${commands.length} >>\nstream\n${commands}endstream"
        }
        val objects=listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 120 160] /Resources << >> /Contents 5 0 R >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 120 160] /Resources << >> /Contents 6 0 R >>",
            fill("1 0 0"),fill("0 0 1"))
        put("%PDF-1.4\n")
        val offsets=objects.mapIndexed { i,obj ->
            val offset=bytes.size()
            put("${i+1} 0 obj\n$obj\nendobj\n")
            offset
        }
        val xref=bytes.size()
        put("xref\n0 7\n0000000000 65535 f \n")
        offsets.forEach { put(it.toString().padStart(10,'0')+" 00000 n \n") }
        put("trailer\n<< /Size 7 /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        // Robolectric does not provide the device PDF renderer. Parse real PDF bytes on the JVM.
        val testPdf=object : LocalPdf {
            override fun pages(file: File,checkActive: ()->Unit): Int {
                checkActive()
                return org.apache.pdfbox.Loader.loadPDF(file).use { it.numberOfPages }
            }
            override fun render(file: File,index: Int,limit: Int): Bitmap =
                org.apache.pdfbox.Loader.loadPDF(file).use {
                    // AWT is present on the host JVM but absent from the Android compile SDK.
                    val renderer=org.apache.pdfbox.rendering.PDFRenderer(it)
                    val intType=Integer.TYPE
                    val raster=renderer.javaClass.getMethod("renderImage",intType).invoke(renderer,index)
                    val type=raster.javaClass
                    val w=type.getMethod("getWidth").invoke(raster) as Int
                    val h=type.getMethod("getHeight").invoke(raster) as Int
                    val rgb=type.getMethod("getRGB",intType,intType,intType,intType,
                        IntArray::class.java,intType,intType)
                    val pixels=rgb.invoke(raster,0,0,w,h,null,0,w) as IntArray
                    Bitmap.createBitmap(pixels,w,h,Bitmap.Config.ARGB_8888)
                }
        }
        val shelf=MyFiles(ctx,Sessions.current,testPdf)
        assertEquals(ImportResult(1,0),shelf.ingest(Selection(listOf(pick("comic.pdf",bytes.toByteArray())))))
        val b=shelf.list().single()
        assertEquals(2,b.count)
        assertEquals(blue,shelf.render(b,1,false).getPixel(50,50))
        assertArrayEquals(bytes.toByteArray(),File(root,b.id+"/source").readBytes())
    }

    private val authority="fixture.myfiles"
    private val tree get()=DocumentsContract.buildTreeDocumentUri(authority,"root")
    private fun install(): File {
        val dir=File(ctx.cacheDir,"fixtures").apply { mkdirs() }
        File(dir,"2.png").writeBytes(png(red))
        File(dir,"10.png").writeBytes(png(blue))
        val provider=object: ContentProvider() {
            override fun onCreate()=true
            override fun query(uri: Uri,projection: Array<out String>?,selection: String?,
                               args: Array<out String>?,order: String?): MatrixCursor {
                val result=MatrixCursor(projection!!.toList().toTypedArray())
                if (uri.lastPathSegment=="children") {
                    for (name in listOf("10.png","2.png")) result.addRow(arrayOf(name,name,"image/png"))
                } else result.addRow(arrayOf(uri.lastPathSegment))
                return result
            }
            override fun getType(uri: Uri)="image/png"
            override fun openFile(uri: Uri,mode: String): ParcelFileDescriptor {
                check(mode=="r")
                return ParcelFileDescriptor.open(File(dir,uri.lastPathSegment!!),ParcelFileDescriptor.MODE_READ_ONLY)
            }
            override fun insert(uri: Uri,values: ContentValues?): Uri?=error("read only")
            override fun delete(uri: Uri,selection: String?,args: Array<out String>?): Int=error("read only")
            override fun update(uri: Uri,values: ContentValues?,selection: String?,args: Array<out String>?): Int=error("read only")
        }
        provider.attachInfo(ctx,ProviderInfo().also { it.authority=authority })
        ShadowContentResolver.registerProviderInternal(authority,provider)
        return dir
    }

    @Test fun folderViaDocumentsContractKeepsSourceAndSorts() = runBlocking {
        val dir=install()
        val source=File(dir,"2.png").readBytes()
        val files=localSelection(ctx.contentResolver,listOf(tree),true)
        assertEquals(2,files.files.size)
        assertEquals(ImportResult(1,0),shelf.ingest(files))
        val book=shelf.list().single()
        assertEquals(red,shelf.render(book,0,false).getPixel(2,2))
        assertArrayEquals(source,File(dir,"2.png").readBytes())
        assertArrayEquals(source,File(root,book.id+"/page-0").readBytes())
    }

    @Test fun downloadsToSystemPickerAndReader() {
        val dir=install()
        val host=Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val registry=object: ActivityResultRegistryOwner {
            override val activityResultRegistry=object: ActivityResultRegistry() {
                override fun <I,O> onLaunch(requestCode: Int,contract: ActivityResultContract<I,O>,
                                            input: I,options: ActivityOptionsCompat?) {
                    val intent=contract.createIntent(ctx,input)
                    assertEquals(Intent.ACTION_OPEN_DOCUMENT,intent.action)
                    assertTrue(intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE,false))
                    val data=Intent()
                    val clip=ClipData.newRawUri("10",Uri.parse("content://$authority/10.png"))
                    clip.addItem(ClipData.Item(Uri.parse("content://$authority/2.png")))
                    data.clipData=clip
                    dispatchResult(requestCode,android.app.Activity.RESULT_OK,data)
                }
            }
        }
        try {
            compose.mainClock.autoAdvance=false
            host.get().setContent {
                MaterialTheme {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides registry) {
                        if (Nav.stack.lastOrNull() is Route.MyFiles) MyFilesScreen { Nav.pop() }
                        else OfflineLibraryScreen {}
                    }
                }
            }
            fun until(condition: ()->Boolean) {
                compose.waitUntil(15000) {
                    androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
                    compose.mainClock.advanceTimeBy(100)
                    compose.waitForIdle()
                    condition()
                }
            }
            fun tap(s: String) {
                until { compose.onAllNodesWithText(s).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText(s).performClick()
            }
            tap("Мои файлы")
            tap("Файлы")
            tap("2.png")
            until { compose.onAllNodesWithContentDescription("Локальная страница 1").fetchSemanticsNodes().isNotEmpty() }
            tap("Далее")
            until { compose.onAllNodesWithContentDescription("Локальная страница 2").fetchSemanticsNodes().isNotEmpty() }
            until { runBlocking { shelf.list().single().page==1 } }
            assertTrue(File(dir,"2.png").exists())
            assertTrue(HistoryStore.items.isEmpty())
        } finally { host.pause().stop().destroy() }
    }
}
