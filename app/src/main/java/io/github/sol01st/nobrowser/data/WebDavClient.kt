package io.github.sol01st.nobrowser.data

import io.github.sol01st.nobrowser.core.Str

import android.util.Base64
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * WebDAV 客户端。
 *
 * **为什么不用 HttpURLConnection**：Android 平台内置的 HttpURLConnection（OkHttp 的 HUC 实现）
 * 对请求方法有白名单，只允许 OPTIONS / GET / HEAD / POST / PUT / DELETE / TRACE / PATCH，
 * 发 PROPFIND 会直接抛
 * `Expected one of [...] but was PROPFIND`。
 * WebDAV 的「列目录」恰恰只有 PROPFIND 能做，所以这里用 SSLSocket 自己写了一个极简
 * HTTP/1.1 客户端（`Connection: close` + 按 Content-Length / chunked 读 body），
 * 支持任意方法名，而且不用引 OkHttp 之类的依赖。
 *
 * 已在坚果云（`https://dav.jianguoyun.com/dav/`）实测：MKCOL 201 / PUT 201 /
 * PROPFIND 207 / GET 200 / DELETE 204。
 */
data class DavConfig(
    val server: String = "",
    val user: String = "",
    val pass: String = "",
    val dir: String = DEFAULT_DIR,
) {
    /** 三要素齐全才认为可用；目录留空按默认值处理。 */
    val ready: Boolean get() = server.isNotBlank() && user.isNotBlank() && pass.isNotBlank()

    companion object {
        const val DEFAULT_DIR = "/ExLink/"
    }
}

/** 云端一个文件。 */
data class DavFile(
    val name: String,
    val size: Long,
    /** 服务器返回的 Last-Modified，解析失败为 0。 */
    val modified: Long,
)

class DavException(message: String) : Exception(message)

object WebDavClient {

    private const val TIMEOUT_MS = 15_000

    private const val PROPFIND_BODY =
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
            "<d:propfind xmlns:d=\"DAV:\"><d:prop>" +
            "<d:displayname/><d:getcontentlength/><d:getlastmodified/><d:resourcetype/>" +
            "</d:prop></d:propfind>"

    private data class DavResponse(val code: Int, val body: String, val location: String?)

    // ---------- URL 拼装 ----------

    private fun base(cfg: DavConfig): String {
        var s = cfg.server.trim()
        if (s.isEmpty()) throw DavException(Str.t("未填写服务器地址"))
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = "https://$s"
        if (!s.endsWith("/")) s += "/"
        return s
    }

    /** 远程目录规范化成 `a/b` 形式（不带首尾斜杠），空目录返回空串。 */
    private fun dirPath(cfg: DavConfig): String {
        val raw = cfg.dir.trim().ifBlank { DavConfig.DEFAULT_DIR }
        return raw.split('/').filter { it.isNotBlank() }.joinToString("/")
    }

    private fun dirUrl(cfg: DavConfig): String {
        val d = dirPath(cfg)
        return base(cfg) + if (d.isEmpty()) "" else "$d/"
    }

    private fun encodeSegment(s: String): String =
        URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private fun fail(code: Int): Nothing = throw DavException(
        when (code) {
            401 -> Str.t("账号或密码错误（坚果云要用应用密码）")
            403 -> Str.t("没有权限访问该目录")
            404 -> Str.t("目录不存在")
            405 -> Str.t("服务器不支持该操作")
            409 -> Str.t("远程目录不存在，且创建失败")
            507 -> Str.t("云端空间不足")
            in 500..599 -> Str.t("服务器错误 %d", code)
            else -> Str.t("服务器返回 %d", code)
        },
    )

    // ---------- 极简 HTTP/1.1 ----------

    /**
     * 发一个请求并读完整响应。
     *
     * 一律 `Connection: close`：省掉 keep-alive 状态机，body 读到 EOF 也不会挂住。
     */
    private fun execute(
        cfg: DavConfig,
        url: String,
        method: String,
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        redirects: Int = 0,
    ): DavResponse {
        val uri = runCatching { URI(url) }.getOrNull() ?: throw DavException(Str.t("地址格式不正确"))
        val host = uri.host ?: throw DavException(Str.t("地址里没有主机名"))
        val https = uri.scheme.equals("https", true)
        val port = if (uri.port > 0) uri.port else if (https) 443 else 80
        val target = buildString {
            append(uri.rawPath?.takeIf { it.isNotBlank() } ?: "/")
            uri.rawQuery?.let { append('?').append(it) }
        }

        val raw: Socket = if (https) {
            val plain = Socket()
            plain.connect(InetSocketAddress(host, port), TIMEOUT_MS)
            plain.soTimeout = TIMEOUT_MS
            val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                .createSocket(plain, host, port, true) as SSLSocket
            ssl.sslParameters = ssl.sslParameters.apply {
                // 证书校验走系统 CA，同时要求主机名匹配，避免中间人
                endpointIdentificationAlgorithm = "HTTPS"
                runCatching { serverNames = listOf(SNIHostName(host)) }
            }
            ssl.startHandshake()
            ssl
        } else {
            Socket().apply {
                connect(InetSocketAddress(host, port), TIMEOUT_MS)
                soTimeout = TIMEOUT_MS
            }
        }

        val response = raw.use { socket ->
            val out = socket.getOutputStream()
            val head = StringBuilder()
            head.append("$method $target HTTP/1.1\r\n")
            head.append("Host: ").append(if (port == 80 || port == 443) host else "$host:$port").append("\r\n")
            head.append("User-Agent: ExLink-WebDAV\r\n")
            head.append("Accept: */*\r\n")
            head.append("Connection: close\r\n")
            val token = Base64.encodeToString(
                "${cfg.user}:${cfg.pass}".toByteArray(Charsets.UTF_8),
                Base64.NO_WRAP,
            )
            head.append("Authorization: Basic ").append(token).append("\r\n")
            headers.forEach { (k, v) -> head.append(k).append(": ").append(v).append("\r\n") }
            if (body != null) head.append("Content-Length: ").append(body.size).append("\r\n")
            head.append("\r\n")
            out.write(head.toString().toByteArray(Charsets.UTF_8))
            if (body != null) out.write(body)
            out.flush()

            val input = BufferedInputStream(socket.getInputStream())
            val statusLine = input.readAsciiLine() ?: throw DavException(Str.t("服务器没有响应"))
            val parts = statusLine.split(' ')
            val status = parts.getOrNull(1)?.toIntOrNull()
                ?: throw DavException(Str.t("无法识别的响应：%s", statusLine))
            val respHeaders = HashMap<String, String>()
            while (true) {
                val line = input.readAsciiLine() ?: break
                if (line.isEmpty()) break
                val idx = line.indexOf(':')
                if (idx > 0) {
                    respHeaders[line.substring(0, idx).trim().lowercase(Locale.US)] =
                        line.substring(idx + 1).trim()
                }
            }
            val text = if (status in 200..299) {
                val bytes = when {
                    respHeaders["transfer-encoding"]?.contains("chunked", true) == true ->
                        input.readChunked()
                    respHeaders["content-length"]?.toIntOrNull()?.let { it >= 0 } == true ->
                        input.readExactly(respHeaders["content-length"]!!.toInt())
                    else -> input.readAll()
                }
                bytes.toString(Charsets.UTF_8)
            } else {
                ""
            }
            DavResponse(status, text, respHeaders["location"])
        }

        // 坚果云有时把 /dav 302 到 /dav/，跟随几次即可
        val location = response.location
        if (response.code in intArrayOf(301, 302, 303, 307, 308) &&
            !location.isNullOrBlank() && redirects < 3
        ) {
            val next = runCatching { URI(url).resolve(location).toString() }.getOrNull()
            if (next != null) {
                return execute(cfg, next, method, headers, body, redirects + 1)
            }
        }
        return response
    }

    // ---------- 对外方法 ----------

    /** 测试连通性：能列出目录即成功；目录不存在就先建出来。 */
    fun test(cfg: DavConfig) {
        if (!cfg.ready) throw DavException(Str.t("请先填写服务器、账号和密码"))
        var res = propfind(cfg, dirUrl(cfg), 0)
        if (res.code == 404) {
            mkcolAll(cfg)
            res = propfind(cfg, dirUrl(cfg), 0)
        }
        if (res.code !in 200..299) fail(res.code)
    }

    /** 列出远程目录下的文件（按名称倒序，上传的文件名带时间戳）。 */
    fun list(cfg: DavConfig): List<DavFile> {
        if (!cfg.ready) throw DavException(Str.t("请先填写服务器、账号和密码"))
        val url = dirUrl(cfg)
        var res = propfind(cfg, url, 1)
        if (res.code == 404) {
            mkcolAll(cfg)
            res = propfind(cfg, url, 1)
        }
        if (res.code !in 200..299) fail(res.code)
        val files = runCatching { parseList(res.body) }.getOrElse { e ->
            throw DavException(Str.t("解析云端列表失败：%s", e.message ?: e.javaClass.simpleName))
        }
        return files.sortedByDescending { it.name }
    }

    /** 上传一个文件；目录不存在自动创建，同名覆盖。 */
    fun upload(cfg: DavConfig, name: String, content: String) {
        if (!cfg.ready) throw DavException(Str.t("请先填写服务器、账号和密码"))
        val bytes = content.toByteArray(Charsets.UTF_8)
        val url = dirUrl(cfg) + encodeSegment(name)
        var res = put(cfg, url, bytes)
        if (res.code == 409 || res.code == 404) {
            mkcolAll(cfg)
            res = put(cfg, url, bytes)
        }
        if (res.code !in 200..299) fail(res.code)
    }

    /** 下载文本内容。 */
    fun download(cfg: DavConfig, name: String): String {
        if (!cfg.ready) throw DavException(Str.t("请先填写服务器、账号和密码"))
        val res = execute(cfg, dirUrl(cfg) + encodeSegment(name), "GET")
        if (res.code !in 200..299) fail(res.code)
        if (res.body.isBlank()) throw DavException(Str.t("云端文件是空的"))
        return res.body
    }

    fun delete(cfg: DavConfig, name: String) {
        if (!cfg.ready) throw DavException(Str.t("请先填写服务器、账号和密码"))
        val res = execute(cfg, dirUrl(cfg) + encodeSegment(name), "DELETE")
        if (res.code !in 200..299 && res.code != 404) fail(res.code)
    }

    // ---------- 内部实现 ----------

    private fun propfind(cfg: DavConfig, url: String, depth: Int): DavResponse =
        execute(
            cfg = cfg,
            url = url,
            method = "PROPFIND",
            headers = mapOf(
                "Depth" to depth.toString(),
                "Content-Type" to "text/xml; charset=utf-8",
            ),
            body = PROPFIND_BODY.toByteArray(Charsets.UTF_8),
        )

    private fun put(cfg: DavConfig, url: String, bytes: ByteArray): DavResponse =
        execute(
            cfg = cfg,
            url = url,
            method = "PUT",
            headers = mapOf("Content-Type" to "application/json; charset=utf-8"),
            body = bytes,
        )

    /** 逐级创建远程目录（`/a/b/` 先建 a 再建 b），已存在的 405 视为成功。 */
    private fun mkcolAll(cfg: DavConfig) {
        val segments = dirPath(cfg).split('/').filter { it.isNotBlank() }
        var acc = base(cfg)
        segments.forEach { seg ->
            acc += encodeSegment(seg) + "/"
            val res = execute(cfg, acc, "MKCOL")
            // 405 = 已存在；409 = 父目录还没建好（继续建下一级没意义但不致命）
            if (res.code !in 200..299 && res.code != 405 && res.code != 409) fail(res.code)
        }
    }

    /** 解析 PROPFIND 的 207 Multi-Status 响应。 */
    private fun parseList(xml: String): List<DavFile> {
        if (xml.isBlank()) return emptyList()
        val parser = Xml.newPullParser()
        parser.setInput(StringReader(xml))
        val out = mutableListOf<DavFile>()
        var href: String? = null
        var length = -1L
        var modified = 0L
        var isDir = false
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name.lowercase(Locale.US)) {
                    "response" -> {
                        href = null
                        length = -1L
                        modified = 0L
                        isDir = false
                    }
                    "href" -> href = parser.nextText()
                    "getcontentlength" -> length = parser.nextText().trim().toLongOrNull() ?: -1L
                    "getlastmodified" -> modified = parseHttpDate(parser.nextText().trim())
                    "collection" -> isDir = true
                }
                XmlPullParser.END_TAG -> if (parser.name.equals("response", true)) {
                    val raw = href
                    if (raw != null && !isDir) {
                        val decoded = runCatching {
                            URLDecoder.decode(raw.trim().trimEnd('/'), "UTF-8")
                        }.getOrDefault(raw)
                        val name = decoded.substringAfterLast('/')
                        if (name.isNotBlank()) out += DavFile(name, length, modified)
                    }
                }
            }
            event = parser.next()
        }
        return out
    }

    private fun parseHttpDate(text: String): Long {
        if (text.isBlank()) return 0L
        val patterns = listOf(
            "EEE, dd MMM yyyy HH:mm:ss zzz",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
        )
        patterns.forEach { p ->
            val value = runCatching {
                SimpleDateFormat(p, Locale.US).parse(text)?.time
            }.getOrNull()
            if (value != null) return value
        }
        return 0L
    }
}

/** 按 CRLF 读一行（ISO-8859-1，足够处理状态行和头）。 */
private fun BufferedInputStream.readAsciiLine(): String? {
    val sb = StringBuilder()
    while (true) {
        val b = read()
        if (b == -1) return if (sb.isEmpty()) null else sb.toString()
        if (b == '\n'.code) break
        if (b != '\r'.code) sb.append(b.toChar())
    }
    return sb.toString()
}

private fun BufferedInputStream.readExactly(size: Int): ByteArray {
    val buf = ByteArray(size)
    var read = 0
    while (read < size) {
        val n = read(buf, read, size - read)
        if (n <= 0) break
        read += n
    }
    return if (read == size) buf else buf.copyOf(read)
}

private fun BufferedInputStream.readAll(): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(8192)
    while (true) {
        val n = read(buf)
        if (n <= 0) break
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

private fun BufferedInputStream.readChunked(): ByteArray {
    val out = ByteArrayOutputStream()
    while (true) {
        val line = readAsciiLine() ?: break
        val size = line.trim().substringBefore(';').trim().toIntOrNull(16) ?: break
        if (size == 0) {
            // 吃掉 trailer 直到空行
            while (true) {
                val trailer = readAsciiLine() ?: break
                if (trailer.isEmpty()) break
            }
            break
        }
        out.write(readExactly(size))
        readAsciiLine() // 每个 chunk 后面的 CRLF
    }
    return out.toByteArray()
}
