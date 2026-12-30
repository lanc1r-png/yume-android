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
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.CancellationException
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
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
class Vision12Test {
    @get:org.junit.Rule val compose = createEmptyComposeRule()
    private val full = Area(0,0,1600,2400)
    private val black = android.graphics.Color.BLACK
    private val white = android.graphics.Color.WHITE

    @Before fun init() {
        KV.init(RuntimeEnvironment.getApplication())
        DownloadManager.workScheduler = {}
        Sessions.start("guest", null)
        Sessions.switch("user-1", null)
        Prefs.selectPlatform("manga")
    }

    @Test fun letterboxAndStableEdges() {
        val view = full.fit(800,600)
        assertEquals(Area(200,0,600,600),view)
        assertEquals(Area(0,0,800,1200),Area(200,0,400,300).project(view,full))
        val first=full.lens(800,1200,4f)
        assertSame(first,full.lens(802,1199,4f,first))
        assertEquals(Area(1200,2080,1600,2400),full.lens(1599,2399,4f))
        assertEquals(0,full.lens(-5,-4,3f).l)
    }

    private fun sample(): IntArray {
        val a=IntArray(160*240) { white }
        fun frame(l: Int,t: Int,r: Int,b: Int) {
            for (y in t..b) for (x in l..r) {
                if (x==l || x==r || y==t || y==b) a[y*160+x]=black
            }
        }
        frame(3,2,51,147)
        frame(60,2,155,65)
        frame(60,74,155,147)
        frame(3,156,155,237)
        for (x in listOf(80,85,90,95)) frame(x,27,x+2,32)
        return a
    }

    @Test fun asymmetricStripRespectsSubtreesInBothDirections() {
        val left=VisionScan.scan(160,240,sample(),full,false).panels
        val right=VisionScan.scan(160,240,sample(),full,true).panels
        assertEquals(4,left.size)
        assertEquals(listOf(left[1],left[2],left[0],left[3]),right)
        assertTrue(left[0].h > left[1].h)
        assertEquals(2400,right.last().b)
    }

    @Test fun textClusterInOriginalPixelsAndBlankFallback() {
        val a=VisionScan.scan(160,240,sample(),full,true).bubbles.single()
        assertTrue(a.l in 600..800 && a.r in 980..1300 && a.t<=270 && a.b>=330)
        val empty=VisionScan.scan(160,240,IntArray(160*240){white},full,false)
        assertTrue(empty.panels.isEmpty() && empty.bubbles.isEmpty())
    }

    @Test fun cancelledScanNeverReturnsPartialRegions() {
        var calls=0
        val result=runCatching {
            VisionScan.scan(160,240,sample(),full,false) {
                if (++calls==4) throw CancellationException("next page")
            }
        }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertEquals(4,calls)
    }

    private fun source(): File {
        val file=File(KV.context.filesDir,"Offline08/user-1/manga/fixture.png")
        file.parentFile!!.mkdirs()
        val bitmap=Bitmap.createBitmap(sample(),160,240,Bitmap.Config.ARGB_8888)
        file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) }
        return file
    }

    @Test fun regionIsLosslessAndRejectsStaleOwnerAndWrongRoot() {
        val file=source()
        val bytes=file.readBytes()
        val page=VisionPage(Sessions.current,2,0,Uri.fromFile(file).toString())
        val part=page.decode(KV.context,Area(60,2,120,100)).bitmap
        assertEquals(60,part.width)
        assertEquals(98,part.height)
        assertEquals(black,part.getPixel(0,0))
        assertEquals(white,part.getPixel(1,1))
        assertArrayEquals(bytes,file.readBytes())
        Prefs.selectPlatform("hentai")
        assertTrue(runCatching { page.decode(KV.context) }.exceptionOrNull() is CancellationException)
        assertTrue(runCatching { page.copy(session=Sessions.current).decode(KV.context) }.isFailure)
        Sessions.switch("user-2",null)
        assertTrue(runCatching { page.copy(session=Sessions.current).decode(KV.context) }.isFailure)
    }

    private fun waitForText(label: String) {
        try { compose.waitUntil(15000) {
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            compose.mainClock.advanceTimeBy(100)
            compose.waitForIdle()
            compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
        } } catch (timeout: Throwable) {
            throw AssertionError(label+" — "+compose.onAllNodes(hasText("",substring=true)).fetchSemanticsNodes().map { it.config[androidx.compose.ui.semantics.SemanticsProperties.Text] },timeout)
        }
    }
    private fun tap(label: String) {
        compose.onNodeWithText(label).performSemanticsAction(SemanticsActions.OnClick)
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
    }

    @Test fun readerSettingsToPanelsAndBack() {
        val book=Title.fromJson(JSONObject("""{"id":12,"name":"Манга","slug_url":"12-book"}"""))!!
        val route=Route.Reader(book,listOf(Chapter(9,"1","2","")),0)
        val url=Uri.fromFile(source()).toString()
        val host=Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            compose.mainClock.autoAdvance=false
            host.get().setContent {
                MaterialTheme {
                    ReaderScreen(route,{}) { _,_,_ -> listOf(MangaPage(0,listOf(url),160f,240f,"page")) }
                }
            }
            waitForText("1 / 1")
            compose.onNodeWithContentDescription("Режим чтения").performClick()
            waitForText("Добавить закладку")
            tap("Reader Vision")
            waitForText("Лупа")
            tap("Панели")
            waitForText("1 из 4")
            tap("Далее")
            waitForText("2 из 4")
            tap("Исправить")
            compose.onNodeWithContentDescription("Навигатор страницы").performTouchInput {
                swipe(center,center + androidx.compose.ui.geometry.Offset(35f,55f),300)
            }
            waitForText("Исправить")
            tap("Smart Bubble")
            waitForText("Коснитесь рамки для перехода")
            waitForText("1 из 1")
            tap("Закрыть")
            waitForText("1 / 1")
            compose.onNodeWithText("Лупа").assertDoesNotExist()
        } finally { host.pause().stop().destroy() }
    }

    @Test fun pageChangeResetsToolsAndMissingPageClosesDialog() {
        val file=source()
        val current=mutableStateOf(VisionPage(Sessions.current,9,0,Uri.fromFile(file).toString()))
        val closed=mutableStateOf(false)
        val host=Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            compose.mainClock.autoAdvance=false
            host.get().setContent {
                MaterialTheme {
                    androidx.compose.material3.Text("Страница "+current.value.slot)
                    if (!closed.value) VisionDialog(current.value,false) { closed.value=true }
                    else androidx.compose.material3.Text("Обычная страница")
                }
            }
            waitForText("Лупа")
            compose.onNodeWithText("Панели").performClick()
            waitForText("1 из 4")
            compose.runOnIdle { current.value=current.value.copy(slot=4) }
            waitForText("Reader Vision · 5")
            compose.onNodeWithText("1 из 4").assertDoesNotExist()
            compose.runOnIdle { current.value=current.value.copy(slot=6,url=current.value.url+".missing") }
            waitForText("Обычная страница")
        } finally { host.pause().stop().destroy() }
    }
}
