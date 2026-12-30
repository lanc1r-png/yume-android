package app.yume.android.ui

import kotlin.math.*

/** Pixel edges in the untrimmed source. Right and bottom are exclusive. */
internal data class Area(val l: Int, val t: Int, val r: Int, val b: Int) {
    init { require(l >= 0 && t >= 0 && r > l && b > t) }
    val w get() = r - l
    val h get() = b - t

    fun project(from: Area, to: Area): Area {
        fun x(i: Int) = to.l + (i - from.l) * to.w.toDouble() / from.w
        fun y(i: Int) = to.t + (i - from.t) * to.h.toDouble() / from.h
        return Area(floor(x(l)).toInt(), floor(y(t)).toInt(), ceil(x(r)).toInt(), ceil(y(b)).toInt())
    }

    fun fit(width: Int, height: Int): Area {
        val s = min(width.toDouble()/w, height.toDouble()/h)
        val dx = (w*s).roundToInt().coerceAtLeast(1)
        val dy = (h*s).roundToInt().coerceAtLeast(1)
        val x = (width-dx)/2
        val y = (height-dy)/2
        return Area(x,y,x+dx,y+dy)
    }

    fun lens(x: Int, y: Int, zoom: Float, previous: Area? = null): Area {
        val dx = (w/zoom).roundToInt().coerceIn(1,w)
        val dy = min(h, (dx*0.8f).roundToInt().coerceAtLeast(1))
        val left = (x-dx/2).coerceIn(l,r-dx)
        val top = (y-dy/2).coerceIn(t,b-dy)
        if (previous != null && previous.w == dx && previous.h == dy &&
            abs(previous.l-left) <= dx/60 && abs(previous.t-top) <= dy/60) return previous
        return Area(left, top, left+dx, top+dy)
    }
}

internal data class VisionRegions(val panels: List<Area>, val bubbles: List<Area>)

/** Recursive white-gutter cuts. Keep the subtree order for asymmetric strips.
 * Within each panel, group nearby small ink components on light backgrounds.
 * No OCR or recognition of the words themselves. */
internal object VisionScan {
    fun scan(width: Int, height: Int, pixels: IntArray, source: Area, rtl: Boolean,
             check: () -> Unit = {}): VisionRegions {
        require(width in 1..2048 && height in 1..2048 && pixels.size == width*height)
        val frame = Area(0,0,width,height)
        val ink = BooleanArray(pixels.size) { i ->
            val c = pixels[i]
            (c ushr 24) > 96 && ((c shr 16 and 255)*3 + (c shr 8 and 255)*6 + (c and 255)) < 2050
        }
        val panels = mutableListOf<Area>()
        fun split(a: Area, depth: Int) {
            check()
            var gap = 0
            var edge = 0
            var horizontal = false
            if (depth < 7) for (rows in listOf(true,false)) {
                val end = if (rows) a.h else a.w
                val span = if (rows) a.w else a.h
                val minGap = max(2,min(width,height)/160)
                var start = -1
                var marked = false
                for (u in 0 until end) {
                    if (u % 32 == 0) check()
                    var count = 0
                    for (v in 0 until span) {
                        val i = if (rows) (a.t+u)*width+a.l+v else (a.t+v)*width+a.l+u
                        if (ink[i] && ++count > span/250) break
                    }
                    if (count <= span/250) {
                        if (marked && start < 0) start = u
                    } else {
                        val size = u-start
                        val margin = max(8,min(end/6,width/10))
                        if (start >= margin && end-u >= margin && size >= minGap && size > gap) {
                            gap = size
                            edge = start + size/2
                            horizontal = rows
                        }
                        start = -1
                        marked = true
                    }
                }
                if (gap > 0) break
            }
            if (gap == 0) { panels.add(a); return }
            if (horizontal) {
                split(a.copy(b=a.t+edge),depth+1)
                split(a.copy(t=a.t+edge),depth+1)
            } else {
                val left = a.copy(r=a.l+edge)
                val right = a.copy(l=a.l+edge)
                split(if (rtl) right else left,depth+1)
                split(if (rtl) left else right,depth+1)
            }
        }
        split(frame,0)
        val stack = IntArray(ink.size)
        val bubbles = mutableListOf<Area>()
        for (panel in panels) {
            val groups = mutableListOf<Pair<Area,Int>>()
            for (y in panel.t until panel.b) {
                check()
                for (x in panel.l until panel.r) {
                    if (!ink[y*width+x]) continue
                    var l=x; var r=x; var t=y; var b=y
                    var n=0
                    fun push(i: Int) { if (ink[i]) { stack[n++]=i; ink[i]=false } }
                    push(y*width+x)
                    var count = 0
                    while (n>0) {
                        if (++count%2048 == 0) check()
                        val i=stack[--n]
                        val col=i%width
                        val row=i/width
                        l=min(l,col); r=max(r,col); t=min(t,row); b=max(b,row)
                        if (col>panel.l) push(i-1)
                        if (col+1<panel.r) push(i+1)
                        if (row>panel.t) push(i-width)
                        if (row+1<panel.b) push(i+width)
                    }
                    val limit = max(10,width/14)
                    if (count<3 || r-l>limit || b-t>limit || groups.size>=256) continue
                    var box=Area(l,t,r+1,b+1)
                    val reach=max(3,max(box.w,box.h))
                    var letters=1
                    for (j in groups.indices.reversed()) {
                        val (g,k)=groups[j]
                        if (box.l>g.r+reach || g.l>box.r+reach || box.t>g.b+reach || g.t>box.b+reach) continue
                        box=Area(min(box.l,g.l),min(box.t,g.t),max(box.r,g.r),max(box.b,g.b))
                        letters+=k
                        groups.removeAt(j)
                    }
                    groups.add(box to letters)
                }
            }
            val pad=max(3,width/60)
            bubbles += groups.filter { it.second>=3 }.map { (a,_) ->
                Area(max(panel.l,a.l-pad),max(panel.t,a.t-pad),min(panel.r,a.r+pad),min(panel.b,a.b+pad))
            }.sortedWith(compareBy<Area> { it.t / pad }.thenBy { if (rtl) -it.r else it.l })
        }
        fun original(list: List<Area>) = list.map { it.project(frame,source) }
        return VisionRegions(original(panels).takeIf { it.size>1 }.orEmpty(),original(bubbles.take(128)))
    }
}
