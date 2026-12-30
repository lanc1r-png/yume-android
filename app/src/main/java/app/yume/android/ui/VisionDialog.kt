package app.yume.android.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.yume.android.data.Session
import coil3.SingletonImageLoader
import java.io.File
import kotlinx.coroutines.*
import kotlin.math.*

internal data class VisionPage(val session: Session, val chapter: Int, val slot: Int, val url: String)
internal data class VisionImage(val bounds: Area, val bitmap: Bitmap)

@Suppress("DEPRECATION")
internal fun VisionPage.decode(ctx: Context, crop: Area? = null): VisionImage {
    session.checkCurrent()
    fun read(file: File): VisionImage {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds=true }
        BitmapFactory.decodeFile(file.path,bounds)
        val original = Area(0,0,bounds.outWidth,bounds.outHeight)
        val region = crop ?: original
        require(region.r<=original.r && region.b<=original.b)
        // A bounded overview also works with formats without region support.
        if (crop == null || max(original.w,original.h)<=1280) {
            val opts = BitmapFactory.Options().apply {
                inSampleSize=1
                while (max(original.w,original.h).toLong()>1280L*inSampleSize) inSampleSize*=2
            }
            val decoded=requireNotNull(BitmapFactory.decodeFile(file.path,opts))
            session.checkCurrent()
            val bitmap = if (crop == null) decoded else
                Bitmap.createBitmap(decoded,region.l,region.t,region.w,region.h)
            return VisionImage(region,bitmap)
        }
        val decoder = requireNotNull(BitmapRegionDecoder.newInstance(file.path,false))
        try {
            val limit = 3072
            val options = BitmapFactory.Options().apply {
                inSampleSize = 1
                while (max(region.w,region.h).toLong() > limit.toLong()*inSampleSize ||
                    region.w.toLong()*region.h > 4_000_000L*inSampleSize*inSampleSize) inSampleSize *= 2
            }
            val image = requireNotNull(decoder.decodeRegion(Rect(region.l,region.t,region.r,region.b),options))
            session.checkCurrent()
            return VisionImage(region,image)
        } finally { decoder.recycle() }
    }
    if (url.startsWith("file:")) {
        val file = File(requireNotNull(Uri.parse(url).path)).canonicalFile
        val root = File(ctx.filesDir,"Offline08/"+session.owner+"/"+session.site.key).canonicalFile
        require(file.path.startsWith(root.path+"/"))
        return read(file)
    }
    val cache = requireNotNull(SingletonImageLoader.get(ctx).diskCache)
    return requireNotNull(cache.openSnapshot(readerImageKey(session,url))).use { read(it.data.toFile()) }
}

private fun DrawScope.render(image: VisionImage, area: Area): Area {
    val bitmap=image.bitmap
    val pixels=Area(0,0,bitmap.width,bitmap.height)
    val src=area.project(image.bounds,pixels)
    val dst=area.fit(size.width.toInt(),size.height.toInt())
    drawImage(bitmap.asImageBitmap(),IntOffset(src.l,src.t),IntSize(src.w,src.h),
        IntOffset(dst.l,dst.t),IntSize(dst.w,dst.h),filterQuality=FilterQuality.High)
    return dst
}

@Composable
internal fun VisionDialog(page: VisionPage, direction: Boolean, close: () -> Unit) {
    val ctx=LocalContext.current
    Dialog(onDismissRequest=close, properties=DialogProperties(usePlatformDefaultWidth=false)) {
        key(page) {
            var image by remember { mutableStateOf<VisionImage?>(null) }
            fun failed() {
                close()
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    Toast.makeText(ctx.applicationContext,"Фрагмент недоступен. Открыта обычная страница.",Toast.LENGTH_SHORT).show()
                }
            }
            LaunchedEffect(Unit) {
                try { image=withContext(Dispatchers.IO) { page.decode(ctx) } }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { failed() }
                catch (_: OutOfMemoryError) { failed() }
            }
            Surface(Modifier.fillMaxSize()) {
                val loaded=image
                if (loaded==null) Box(contentAlignment=Alignment.Center) { CircularProgressIndicator() }
                else VisionTools(page, loaded, direction, close, ::failed)
            }
        }
    }
}

private enum class Tool(val label: String) {
    LENS("Лупа"), SELECT("Выделить"), PANELS("Панели"), TEXT("Smart Bubble")
}

@Composable
private fun VisionTools(page: VisionPage, preview: VisionImage, direction: Boolean,
                        close: () -> Unit, failed: () -> Unit) {
    val ctx=LocalContext.current
    val full=preview.bounds
    var zoom by remember { mutableFloatStateOf(3f) }
    var crop by remember { mutableStateOf(full.lens(full.w/2,full.h/2,zoom)) }
    var sharp by remember { mutableStateOf<VisionImage?>(null) }
    var rtl by remember { mutableStateOf(direction) }
    var tool by remember { mutableStateOf(Tool.LENS) }
    var regions by remember { mutableStateOf<List<Area>>(emptyList()) }
    var current by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var empty by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    val guided=tool==Tool.PANELS || tool==Tool.TEXT

    LaunchedEffect(crop) {
        if (preview.bitmap.width == full.w && preview.bitmap.height == full.h) return@LaunchedEffect
        delay(80)
        val target=crop
        try { sharp=withContext(Dispatchers.IO) { page.decode(ctx,target) } }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed() }
        catch (_: OutOfMemoryError) { failed() }
    }
    LaunchedEffect(tool,rtl) {
        editing=false
        empty=false
        regions=emptyList()
        current=0
        busy=guided
        if (!guided) return@LaunchedEffect
        try {
            val result=withContext(Dispatchers.Default) {
                val b=preview.bitmap
                val data=IntArray(b.width*b.height)
                b.getPixels(data,0,b.width,0,0,b.width,b.height)
                VisionScan.scan(b.width,b.height,data,full,rtl) {
                    ensureActive()
                    page.session.checkCurrent()
                }
            }
            page.session.checkCurrent()
            regions=if (tool==Tool.TEXT) result.bubbles else result.panels
            empty=regions.isEmpty()
            crop=regions.firstOrNull() ?: full
            busy=false
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed() }
        catch (_: OutOfMemoryError) { failed() }
    }
    fun choose(i: Int) { current=i; crop=regions[i]; editing=false }
    fun move(i: Int) {
        val copy=regions.toMutableList()
        copy.add(i,copy.removeAt(current))
        regions=copy
        choose(i)
    }
    val accent=MaterialTheme.colorScheme.primary
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal=10.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            Text("Reader Vision · "+(page.slot+1),Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
            TextButton(close) { Text("Закрыть") }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            for (option in Tool.entries) FilterChip(selected=tool==option,onClick={
                tool=option
                if (option==Tool.LENS) crop=full.lens((crop.l+crop.r)/2,(crop.t+crop.b)/2,zoom)
            },label={ Text(option.label) })
        }
        Canvas(Modifier.fillMaxWidth().weight(if (tool==Tool.SELECT || editing) 1f else 2f)
            .background(Color.Black).semantics { contentDescription="Фрагмент страницы" }) {
            render(sharp?.takeIf { it.bounds==crop } ?: preview,crop)
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        val hint=when {
            busy -> "Поиск областей на устройстве…"
            empty -> "Областей нет. Выберите «Выделить»."
            editing || tool==Tool.SELECT -> "Обведите фрагмент на странице"
            guided -> "Коснитесь рамки для перехода"
            else -> "Ведите пальцем по странице"
        }
        Text(hint,style=MaterialTheme.typography.bodySmall,modifier=Modifier.padding(vertical=4.dp))
        Canvas(Modifier.fillMaxWidth().weight(1f).background(Color.Black)
            .semantics { contentDescription="Навигатор страницы" }
            .pointerInput(tool,editing,busy,rtl) {
                if (busy || size.width==0 || size.height==0) return@pointerInput
                val dst=full.fit(size.width,size.height)
                fun x(p: Offset)=((p.x-dst.l)/dst.w*full.w).roundToInt().coerceIn(0,full.w-1)
                fun y(p: Offset)=((p.y-dst.t)/dst.h*full.h).roundToInt().coerceIn(0,full.h-1)
                awaitEachGesture {
                    val down=awaitFirstDown()
                    val start=down.position
                    if (start.x<dst.l || start.x>=dst.r || start.y<dst.t || start.y>=dst.b) return@awaitEachGesture
                    down.consume()
                    if (guided && !editing) {
                        val i=regions.indexOfFirst { x(start) in it.l until it.r && y(start) in it.t until it.b }
                        if (i>=0) choose(i)
                        return@awaitEachGesture
                    }
                    var p=start
                    var moved=false
                    while (true) {
                        if (tool==Tool.LENS) crop=full.lens(x(p),y(p),zoom,crop)
                        else if (moved || (p-start).getDistance()>viewConfiguration.touchSlop) {
                            moved=true
                            crop=Area(min(x(start),x(p)),min(y(start),y(p)),max(x(start),x(p))+1,max(y(start),y(p))+1)
                        }
                        val c=awaitPointerEvent().changes.firstOrNull { it.id==down.id } ?: break
                        c.consume()
                        if (!c.pressed) break
                        p=c.position
                    }
                    if (editing && moved && current in regions.indices) {
                        regions=regions.toMutableList().also { it[current]=crop }
                        editing=false
                    }
                }
            }) {
            val dst=render(preview,full)
            fun outline(a: Area,color: Color,stroke: Float) {
                val box=a.project(full,dst)
                drawRect(color,Offset(box.l.toFloat(),box.t.toFloat()),Size(box.w.toFloat(),box.h.toFloat()),style=Stroke(stroke))
            }
            for (a in regions) outline(a,Color.White,1.dp.toPx())
            outline(crop,Color.Black,4.dp.toPx())
            outline(crop,accent,2.dp.toPx())
        }
        if (tool==Tool.LENS) Row(verticalAlignment=Alignment.CenterVertically) {
            Text("×"+zoom.roundToInt())
            Slider(zoom,{ zoom=it; crop=full.lens((crop.l+crop.r)/2,(crop.t+crop.b)/2,it) },
                Modifier.weight(1f),valueRange=1f..8f,steps=6)
        }
        if (guided) Row(Modifier.horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically) {
            TextButton({ rtl=!rtl }) { Text(if (rtl) "RTL" else "LTR") }
            if (regions.isNotEmpty()) {
                TextButton({ choose(current-1) },enabled=current>0) { Text("Назад") }
                Text("${current+1} из ${regions.size}")
                TextButton({ choose(current+1) },enabled=current<regions.lastIndex) { Text("Далее") }
                TextButton({ editing=!editing }) { Text(if (editing) "Отмена" else "Исправить") }
                TextButton({ move(current-1) },enabled=current>0) { Text("Раньше") }
                TextButton({ move(current+1) },enabled=current<regions.lastIndex) { Text("Позже") }
            }
        }
    }
}
