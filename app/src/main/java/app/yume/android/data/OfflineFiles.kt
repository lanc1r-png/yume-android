package app.yume.android.data

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.*
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resumeWithException

internal data class DownloadKey(val owner: String, val site: Site, val title: Int, val chapter: Int) {
    init {
        require(site.isBook && title > 0 && chapter > 0)
        require(owner.matches(Regex("[a-zA-Z0-9_-]+")) && owner != "pending")
    }
    val id get() = site.key + "." + title + "." + chapter
    fun matches(s: Session) = s.site == site && s.owner == owner
}

internal data class SavedContent(val pages: List<MangaPage> = emptyList(), val blocks: List<Block> = emptyList())
internal class SpaceLimit : IOException("Недостаточно места. Проверьте лимит и свободную память.")
internal class PartialDownload : IOException("Загружены не все страницы. Повторите для ремонта.")
internal class WifiRequired : IOException("Ожидание Wi-Fi")

internal class OfflineFiles(ctx: Context, val key: DownloadKey) {
    val folder = File(ctx.filesDir, "Offline08/" + key.owner + "/" + key.site.key + "/" + key.title + "/" + key.chapter)
    private val index = File(folder, "index.json")
    private val text = File(folder, "chapter.json")
    fun bytes() = folder.listFiles()?.sumOf { it.length() } ?: 0L
    private fun digest(data: ByteArray) = hex(MessageDigest.getInstance("SHA-256").digest(data))
    private fun hex(data: ByteArray) = data.joinToString("") { "%02x".format(it) }
    private fun hash(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().buffered().use { input ->
            val buf = ByteArray(65536)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return hex(md.digest())
    }

    private fun image(name: String): File {
        require(name.matches(Regex("[a-f0-9]{64}")))
        return File(folder, "$name.img")
    }

    private fun stamp(f: File) = File(folder, f.name + ".sha256")
    private fun valid(f: File) = f.isFile && f.length() > 0 && stamp(f).isFile && stamp(f).readText() == hash(f)
    private fun move(source: File, dest: File) {
        Files.move(source.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun write(f: File, value: String) {
        val tmp = File.createTempFile("new", ".tmp", folder)
        try {
            tmp.outputStream().use { it.write(value.toByteArray()); it.fd.sync() }
            move(tmp, f)
        } finally { tmp.delete() }
    }

    private fun seal(f: File, value: String) {
        write(f, value)
        write(stamp(f), digest(value.toByteArray()))
    }

    companion object {
        fun decodes(f: File): Boolean = runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                val bitmap = android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(f)) { decoder, info, _ ->
                    decoder.setTargetSampleSize((maxOf(info.size.width, info.size.height) / 512).coerceAtLeast(1))
                    decoder.setOnPartialImageListener { false }
                }
                bitmap.recycle()
            } else {
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(f.path, options)
                require(options.outWidth > 0 && options.outHeight > 0)
                options.inJustDecodeBounds = false
                options.inSampleSize = (maxOf(options.outWidth, options.outHeight) / 512).coerceAtLeast(1)
                requireNotNull(BitmapFactory.decodeFile(f.path, options)).recycle()
            }
            true
        }.getOrDefault(false)
    }

    // Only publish original response bytes after length, decode and SHA-256 checks.
    internal suspend fun receive(name: String, input: InputStream, length: Long, budget: Long, check: () -> Unit) {
        folder.mkdirs()
        val dest = image(name)
        val tmp = File.createTempFile("part", ".tmp", folder)
        try {
            val md = MessageDigest.getInstance("SHA-256")
            tmp.outputStream().use { output ->
                val buf = ByteArray(65536)
                var count = 0L
                while (true) {
                    coroutineContext.ensureActive()
                    check()
                    val n = input.read(buf)
                    if (n < 0) break
                    count += n
                    if (count > budget || folder.usableSpace < 16L * 1024 * 1024 + n) throw SpaceLimit()
                    output.write(buf, 0, n)
                    md.update(buf, 0, n)
                }
                require(count > 0 && (length < 0 || count == length))
                output.fd.sync()
            }
            require(decodes(tmp) && hash(tmp) == hex(md.digest())) { "Повреждённое изображение" }
            coroutineContext.ensureActive()
            check()
            move(tmp, dest)
            write(stamp(dest), hash(dest))
        } finally { tmp.delete() }
    }

    suspend fun network(url: String, name: String, budget: Long, check: () -> Unit) {
        for (attempt in 1..3) {
            check()
            try {
                transfer(url, name, budget, check)
                return
            } catch (e: ApiException) {
                if (attempt == 3 || (e.code != 429 && e.code !in 500..599)) throw e
                val pause = retryMillis(e.retryAfter, System.currentTimeMillis(), 1500L * attempt)
                if (pause > 60000L) throw e
                delay(pause)
            } catch (e: IOException) {
                if (attempt == 3 || e is SpaceLimit || e is WifiRequired) throw e
                delay(1500L * attempt)
            }
        }
    }

    private suspend fun transfer(url: String, name: String, budget: Long, check: () -> Unit) {
        val request = Request.Builder().url(url).header("Referer", key.site.referer).header("User-Agent", Api.UA).build()
        require(request.url.isHttps)
        val call = Api.httpClient.newCall(request)
        val response = suspendCancellableCoroutine<okhttp3.Response> { c ->
            c.invokeOnCancellation { call.cancel() }
            call.enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: IOException) = c.resumeWithException(e)
                @OptIn(ExperimentalCoroutinesApi::class)
                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                    c.resume(response) { response.close() }
                }
            })
        }
        response.use { r ->
            if (!r.isSuccessful) throw ApiException(r.code, "Ошибка загрузки страницы", r.header("Retry-After"))
            val body = requireNotNull(r.body)
            coroutineScope {
                val watcher = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                    try { awaitCancellation() } finally { call.cancel() }
                }
                try { receive(name, body.byteStream(), body.contentLength(), budget, check) }
                finally { watcher.cancel() }
            }
        }
    }

    private fun imageKey(url: String) = digest(url.toByteArray())
    private fun novel(raw: String): List<Block> {
        val root = JSONObject(raw)
        val data = root.getJSONObject("data")
        require(Discovery.accepts(key.site, root) && Discovery.accepts(key.site, data))
        if (data.has("id")) require(J.int(data.opt("id")) == key.chapter)
        if (data.has("manga_id")) require(J.int(data.opt("manga_id")) == key.title)
        return ReaderParser.parseRaw(raw, strict = true).also { require(it.isNotEmpty()) }
    }

    suspend fun save(raw: String?, pages: List<MangaPage>, limit: Long, check: () -> Unit,
                     fetch: suspend (String, String, Long) -> Unit): SavedContent {
        check()
        folder.mkdirs()
        folder.listFiles()?.filter { it.name.endsWith(".tmp") }?.forEach { it.delete() }
        val inventory = JSONObject().put("version", 1).put("key", key.id)
        val assets = linkedMapOf<String, List<String>>()
        val list = JSONArray()
        if (key.site.isRanobe) {
            val content = requireNotNull(raw)
            val blocks = novel(content)
            val size = content.toByteArray().size
            if (size + 64L > limit - bytes() + text.length() + stamp(text).length() ||
                folder.usableSpace < 16777216L + size) throw SpaceLimit()
            seal(text, content)
            for (b in blocks.filterIsInstance<Block.Image>()) assets[imageKey(b.url)] = listOf(b.url)
        } else {
            require(pages.isNotEmpty())
            for (p in pages) {
                val name = digest((p.id.toString() + "|" + p.stable + "|" + p.urls.firstOrNull()).toByteArray())
                assets[name] = p.urls
                list.put(JSONObject().put("slot", p.id).put("page", p.postPage).put("stable", p.stable)
                    .put("width", p.width).put("height", p.height).put("file", name))
            }
        }
        inventory.put("pages", list)
        var incomplete = false
        for ((name, urls) in assets) {
            coroutineContext.ensureActive()
            check()
            if (valid(image(name))) continue
            for (url in urls) {
                try {
                    fetch(url, name, limit - bytes() - 4096)
                    if (valid(image(name))) break
                } catch (e: CancellationException) { throw e }
                catch (e: SpaceLimit) { throw e }
                catch (e: WifiRequired) { throw e }
                catch (e: ApiException) { if (e.code == 429) throw e }
                catch (_: Exception) { coroutineContext.ensureActive() }
            }
            if (!valid(image(name))) incomplete = true
        }
        if (incomplete) throw PartialDownload()
        val json = inventory.toString()
        if (json.toByteArray().size + 64L > limit - bytes() + index.length() + stamp(index).length()) throw SpaceLimit()
        check()
        seal(index, json)
        return read()
    }

    fun read(): SavedContent {
        require(valid(index))
        val record = JSONObject(index.readText())
        require(record.getInt("version") == 1 && record.getString("key") == key.id)
        fun local(name: String): String {
            val file = image(name)
            require(valid(file)) { "Повреждённая страница" }
            return Uri.fromFile(file).toString()
        }
        if (key.site.isRanobe) {
            require(valid(text))
            return SavedContent(blocks = novel(text.readText()).map {
                if (it is Block.Image) Block.Image(local(imageKey(it.url))) else it
            })
        }
        val pages = record.getJSONArray("pages")
        require(pages.length() > 0)
        return SavedContent(pages = List(pages.length()) { i ->
            val p = pages.getJSONObject(i)
            require(p.getInt("slot") == i)
            MangaPage(i, listOf(local(p.getString("file"))), p.getDouble("width").toFloat(),
                p.getDouble("height").toFloat(), J.str(p.opt("stable")), p.getInt("page"))
        })
    }
}
