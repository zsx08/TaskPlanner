package dev.local.taskplanner.sync

import android.content.Context
import dev.local.taskplanner.entry.EntryStore
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.MediaType.Companion.toMediaType
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader
import java.net.URI
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit

internal class SyncProblem(val detail: String) : Exception(detail)

internal class Nutstore(private val context: Context) {
    private val prefs = context.getSharedPreferences("planner-sync", 0)
    val user get() = prefs.getString("dav-owner", null)

    fun connect(address: String, token: String) {
        val email = address.trim().lowercase()
        if (email.count { it == '@' } != 1 || ':' in email || email.any { it.isWhitespace() } || token.isBlank())
            throw SyncProblem("请填写坚果云邮箱和专用应用密码")
        val uid = MessageDigest.getInstance("SHA-256").digest(email.toByteArray()).encoded()
        val owner = EntryStore(context).use { it.syncValue("owner") }
        if (owner != null && owner != uid) throw SyncProblem("本机数据已绑定其他账号，请使用原坚果云邮箱")
        val auth = Credentials.basic(email, token.trim(), Charsets.UTF_8)
        NutstoreFiles(auth).checkAccount()
        val writer = prefs.getString("dav-device", null) ?: UUID.randomUUID().toString().replace("-", "")
        check(prefs.edit().putString("dav-owner", uid).putString("dav-device", writer)
            .putString("dav-auth", DataKey.wrapLogin(auth)).commit())
    }

    fun disconnect() {
        check(prefs.edit().remove("dav-owner").remove("dav-auth").putBoolean("auto", false).commit())
    }

    fun session(key: DataKey): ReplicaStore {
        val auth = prefs.getString("dav-auth", null) ?: throw SyncProblem("请重新连接坚果云")
        return ReplicaStore(NutstoreFiles(DataKey.unwrapLogin(auth)), key,
            requireNotNull(prefs.getString("dav-device", null)), requireNotNull(user)) { device,time->
                prefs.edit().putLong("published-$device",time).apply()
            }
    }
}

private const val folder = "TaskPlanner-v1"
private val root = "https://dav.jianguoyun.com/dav/".toHttpUrl().newBuilder()
    .addPathSegment("我的坚果云").addPathSegment("").build()
private val directory = root.newBuilder().addPathSegment(folder).addPathSegment("").build()
private val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
    .callTimeout(35, TimeUnit.SECONDS).retryOnConnectionFailure(false).build()
private val properties = """<D:propfind xmlns:D="DAV:"><D:prop><D:resourcetype/></D:prop></D:propfind>"""
    .toRequestBody("application/xml; charset=utf-8".toMediaType())

// Only leaf names in our dedicated directory are accepted. Never follow a server-supplied URL.
internal fun parseDirectory(xml: String): Set<String> {
    if (xml.contains("<!DOCTYPE", ignoreCase = true)) throw SyncProblem("目录响应无效")
    val parser = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }.newPullParser()
    parser.setInput(StringReader(xml))
    val names = mutableSetOf<String>()
    var responses = 0
    var self = false
    var inResponse = false
    while (parser.next() != XmlPullParser.END_DOCUMENT) {
        if (parser.namespace != "DAV:") continue
        if (parser.eventType == XmlPullParser.END_TAG && parser.name == "response") inResponse = false
        if (parser.eventType != XmlPullParser.START_TAG) continue
        when (parser.name) {
            "response" -> { responses++; inResponse = true }
            "href" -> if (inResponse) {
                val path = URI(parser.nextText().trim().replace(" ", "%20")).path.trimEnd('/')
                if (path.endsWith("/$folder")) self = true
                else if (path.substringBeforeLast('/').endsWith("/$folder")) {
                    val name = path.substringAfterLast('/')
                    if (name.startsWith("tp1-") && name.endsWith(".bin")) names.add(name)
                }
            }
        }
    }
    if (!self || responses >= 750) throw SyncProblem("同步目录不完整或文件过多，请检查坚果云目录")
    return names
}

internal class NutstoreFiles(private val auth: String, private val client: OkHttpClient = http) : ReplicaFiles {
    private fun request(method: String, name: String? = null, payload: String? = null,
                        account: Boolean = false, missing: Boolean = false): Response {
        val url = when {
            account -> root
            name == null -> directory
            else -> {
                require(versionPattern.matches(name))
                directory.newBuilder().addPathSegment(name).build()
            }
        }
        val body = if (method == "PROPFIND") properties else payload?.toRequestBody("application/octet-stream".toMediaType())
        val builder = Request.Builder().url(url).header("Authorization", auth)
            .header("Cache-Control", "no-store, no-cache").method(method, body)
        if (method == "PROPFIND") builder.header("Depth", if (account) "0" else "1")
        val response = client.newCall(builder.build()).execute()
        val code = response.code
        if (code == 404 && missing) return response
        if (when (method) {
            "PROPFIND" -> code == 207
            "MKCOL" -> code == 201 || code == 405
            "PUT" -> code == 201 || code == 200 || code == 204
            "DELETE" -> code == 204 || code == 200
            else -> code == 200
        }) return response
        response.close()
        throw SyncProblem(when (code) {
            401 -> "验证失败，请检查坚果云邮箱和应用密码。如已更换密码，请断开后重新连接"
            403 -> "坚果云拒绝访问，请检查授权或稍后重试"
            404 -> if (account) "未找到默认目录「我的坚果云」，请先在坚果云确认" else "云端版本缺失，请稍后重新同步"
            429, 503 -> "坚果云暂时限流或繁忙，请稍后重试"
            507 -> "坚果云空间或流量不足，请检查配额"
            else -> "坚果云请求失败（HTTP $code），已保留本机数据"
        })
    }

    private fun Response.text(limit: Int): String {
        val source = requireNotNull(body).source()
        if (source.request(limit + 1L)) throw SyncProblem("云端文件过大，已暂停同步")
        return source.readUtf8()
    }
    fun checkAccount() { request("PROPFIND", account = true).close() }
    override fun list(): Set<String>? = request("PROPFIND", missing = true).use {
        if (it.code == 404) null else parseDirectory(it.text(2 * 1024 * 1024))
    }
    override fun create() { request("MKCOL").close() }
    // Version filenames are immutable and unique. Only cache ciphertext after a successful GET.
    override fun read(name: String): String {
        val cacheKey = auth.hashCode().toString() + "/" + name
        if (client === http) encryptedCache.get(cacheKey)?.let { return it }
        val value = request("GET", name).use { it.text(maxCipherLength) }
        if (client === http && value.length < 512 * 1024) encryptedCache.put(cacheKey,value)
        return value
    }
    companion object {
        private val encryptedCache by lazy { android.util.LruCache<String,String>(12) }
    }
    override fun put(name: String, data: String) { request("PUT", name, data).close() }
    override fun remove(name: String) { request("DELETE", name, missing = true).close() }
}
