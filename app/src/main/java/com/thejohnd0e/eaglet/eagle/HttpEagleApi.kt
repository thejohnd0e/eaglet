package com.thejohnd0e.eaglet.eagle

import com.thejohnd0e.eaglet.connection.EndpointPolicy
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink

class HttpEagleApi internal constructor(
    private val host: String,
    private val port: Int,
    private val token: String,
    /** Replaced only in tests, where the server listens on loopback. */
    private val isAllowed: (String, Int) -> Boolean,
) : EagleApi {

    constructor(host: String, port: Int, token: String) : this(host, port, token, EndpointPolicy::isAllowed)

    private val client = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    /**
     * For writing: OkHttp may silently repeat a request on a stale connection that broke, so retries are
     * off and the connection is always new.
     */
    private val writeClient = client.newBuilder()
        .retryOnConnectionFailure(false)
        .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
        .build()

    override suspend fun library(): LibraryInfo {
        val dto = decode<LibraryDto>(get("api/v2/library/info"))
        return LibraryInfo(dto.path, dto.name.orEmpty(), dto.folders.orEmpty().map(FolderDto::toModel))
    }

    override suspend fun page(offset: Int, limit: Int): Page = page(offset, limit, ITEM_FIELDS)

    override suspend fun ids(offset: Int, limit: Int): Page = page(offset, limit, listOf("id", "isDeleted"))

    private suspend fun page(offset: Int, limit: Int, fields: List<String>): Page {
        val body = json.encodeToString(PageRequestDto(offset, limit, fields)).toRequestBody(JSON)
        return toPage(send(url("api/v2/item/get")) { post(body) }, offset, limit)
    }

    override suspend fun item(id: String): Item? {
        val matches = toPage(get("api/v2/item/get", "id" to id), 0, 1).items.filter { it.id == id }
        if (matches.size > 1) throw EagleException(EagleFailure.MALFORMED)
        return matches.firstOrNull()
    }

    override suspend fun thumbnail(id: String): String? {
        val data = try {
            get("api/item/thumbnail", "id" to id)
        } catch (e: EagleException) {
            if (e.failure == EagleFailure.REJECTED) return null
            throw e
        }
        return (data as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
    }

    override suspend fun itemOrTrashed(id: String): Item? {
        val data = try {
            get("api/item/info", "id" to id)
        } catch (e: EagleException) {
            if (e.failure == EagleFailure.REJECTED || e.isMissing) return null
            throw e
        }
        return decode<ItemDto>(data).toModel().also { if (it.id != id) throw EagleException(EagleFailure.MALFORMED) }
    }

    override suspend fun recentLibraries(): List<String> = decode(get("api/library/history"))

    override suspend fun switchLibrary(path: String): WriteResult = write {
        send(url("api/v2/library/switch"), writeClient) { post(oneShot(SwitchRequestDto(path))) }
        true
    }

    override suspend fun build(): EagleBuild {
        val dto = decode<BuildDto>(get("api/v2/app/info"))
        return EagleBuild(dto.version.orEmpty(), dto.buildVersion.orEmpty())
    }

    override suspend fun setDeleted(id: String, deleted: Boolean): WriteResult = write {
        val changed = decode<ItemDto>(send(url("api/v2/item/update"), writeClient) { post(oneShot(DeletedRequestDto(id, deleted))) })
        changed.id == id && changed.isDeleted == deleted
    }

    override suspend fun setFolders(id: String, folders: List<String>): WriteResult = write {
        val changed = decode<ItemDto>(send(url("api/v2/item/update"), writeClient) { post(oneShot(FoldersRequestDto(id, folders))) })
        changed.id == id && changed.folders?.toSet() == folders.toSet()
    }

    private inline fun <reified T> oneShot(request: T): RequestBody = OneShotBody(json.encodeToString(request).toRequestBody(JSON))

    /** [isConfirmed] sends the request and tells whether the reply confirms the change. */
    private inline fun write(isConfirmed: () -> Boolean): WriteResult = try {
        if (isConfirmed()) WriteResult.ACCEPTED else WriteResult.UNKNOWN
    } catch (e: EagleException) {
        val isRefusal = e.failure in refusals || e.failure == EagleFailure.HTTP && e.httpCode in 400..499 && e.httpCode != 408
        if (isRefusal) WriteResult.REJECTED else WriteResult.UNKNOWN
    }

    private fun toPage(data: JsonElement, offset: Int, limit: Int): Page {
        val dto = decode<PageDto>(data)
        return Page(dto.data.map(ItemDto::toModel), dto.total, dto.offset ?: offset, dto.limit ?: limit)
    }

    private inline fun <reified T> decode(data: JsonElement): T = try {
        json.decodeFromJsonElement<T>(data)
    } catch (_: IllegalArgumentException) {
        throw EagleException(EagleFailure.MALFORMED)
    }

    private fun url(path: String, vararg query: Pair<String, String>): HttpUrl {
        if (!isAllowed(host, port)) throw EagleException(EagleFailure.FORBIDDEN_ADDRESS)
        return HttpUrl.Builder().scheme("http").host(host).port(port).addPathSegments(path)
            .apply { query.forEach { (name, value) -> addQueryParameter(name, value) } }
            .addQueryParameter("token", token)
            .build()
    }

    private suspend fun get(path: String, vararg query: Pair<String, String>): JsonElement = send(url(path, *query)) { get() }

    /** Returns the `data` of a successful reply. */
    private suspend fun send(url: HttpUrl, by: OkHttpClient = client, method: Request.Builder.() -> Request.Builder): JsonElement {
        val text = by.newCall(Request.Builder().url(url).method().build()).await()
        return withContext(Dispatchers.Default) {
            val envelope = try {
                json.decodeFromString<EnvelopeDto>(text)
            } catch (_: IllegalArgumentException) {
                throw EagleException(EagleFailure.MALFORMED)
            }
            if (envelope.status != "success") throw EagleException(EagleFailure.REJECTED)
            envelope.data ?: JsonNull
        }
    }

    private suspend fun Call.await(): String = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(failure(e))

            override fun onResponse(call: Call, response: Response) {
                val result = runCatching { response.use(::readBody) }
                result.fold(continuation::resume) {
                    continuation.resumeWithException(if (it is IOException) failure(it) else it)
                }
            }
        })
    }

    private fun readBody(response: Response): String {
        val code = response.code
        when {
            code == 401 || code == 403 -> throw EagleException(EagleFailure.UNAUTHORIZED, code)
            code in 300..399 -> throw EagleException(EagleFailure.REDIRECT, code)
            // This is how Eagle 4.0.0 answers about an ID that left only an empty folder on the disk.
            code == 500 && MISSING_TEXT in response.peekBody(1024).string() -> throw EagleException(EagleFailure.HTTP, code, isMissing = true)
            code !in 200..299 -> throw EagleException(EagleFailure.HTTP, code)
        }
        val source = response.body.source()
        if (source.request(MAX_BODY_BYTES + 1)) throw EagleException(EagleFailure.MALFORMED)
        return source.readUtf8()
    }

    private fun failure(e: IOException) =
        EagleException(
            when (e) {
                is InterruptedIOException -> EagleFailure.TIMEOUT
                is NoRouteToHostException -> EagleFailure.UNREACHABLE
                is ConnectException -> if (isRefused(e)) EagleFailure.REFUSED else EagleFailure.UNREACHABLE
                else -> EagleFailure.UNREACHABLE
            },
        )

    private fun isRefused(e: Throwable) =
        generateSequence(e) { it.cause }.take(8).any { it.message.orEmpty().contains("refused", ignoreCase = true) }

    /** OkHttp does not send such a body twice even when the server asks for it. */
    private class OneShotBody(private val body: RequestBody) : RequestBody() {
        override fun contentType() = body.contentType()
        override fun contentLength() = body.contentLength()
        override fun writeTo(sink: BufferedSink) = body.writeTo(sink)
        override fun isOneShot() = true
    }

    private companion object {
        const val MISSING_TEXT = "File does not exist"
        val refusals = setOf(
            EagleFailure.FORBIDDEN_ADDRESS, EagleFailure.REFUSED, EagleFailure.UNAUTHORIZED,
            EagleFailure.REDIRECT, EagleFailure.REJECTED,
        )
        val JSON = "application/json".toMediaType()
        val json = Json { ignoreUnknownKeys = true }
        const val MAX_BODY_BYTES = 64L * 1024 * 1024
        val ITEM_FIELDS = listOf(
            "id", "name", "ext", "size", "btime", "mtime", "lastModified", "modificationTime",
            "width", "height", "folders", "tags", "isDeleted",
            "star", "duration", "annotation",
        )
    }
}
