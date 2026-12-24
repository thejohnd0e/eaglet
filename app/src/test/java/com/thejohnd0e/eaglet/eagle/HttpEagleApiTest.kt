package com.thejohnd0e.eaglet.eagle

import java.io.PrintWriter
import java.io.StringWriter
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

/** The replies are made up, the server is MockWebServer on loopback. */
class HttpEagleApiTest {
    /** When the protection against repeats breaks, the test hangs: let it fail instead of waiting. */
    @get:Rule
    val limit: Timeout = Timeout.seconds(20)

    private var server = MockWebServer()
    private lateinit var api: EagleApi

    @Before
    fun start() = start(server)

    private fun start(fresh: MockWebServer) {
        server = fresh
        server.start()
        api = HttpEagleApi(server.hostName, server.port, TOKEN) { host, port -> host == server.hostName && port == server.port }
    }

    @After
    fun stop() = server.close()

    private fun fixture(name: String) = javaClass.getResource("/eagle/$name.json")!!.readText()

    private fun reply(body: String, code: Int = 200) = server.enqueue(MockResponse.Builder().code(code).body(body).build())

    private fun <T> call(block: suspend EagleApi.() -> T): T = runBlocking { api.block() }

    private fun failure(block: suspend EagleApi.() -> Unit): EagleException {
        try {
            call(block)
        } catch (e: EagleException) {
            val trace = StringWriter().also { e.printStackTrace(PrintWriter(it)) }.toString()
            assertFalse("the token got into the error", trace.contains(TOKEN))
            return e
        }
        throw AssertionError("an Eagle error was expected")
    }

    @Test
    fun pageAndSingle() {
        reply(fixture("page"))
        reply(fixture("item"))
        val page = call { page(1, 2) }
        assertEquals(5, page.total)
        assertEquals(listOf("A2", "A3"), page.items.map { it.id })
        assertEquals("A1", call { item("A1") }?.id)
    }

    @Test
    fun trashRequestContract() {
        reply(fixture("trash_reply"))
        assertEquals(WriteResult.ACCEPTED, call { setDeleted("A1", true) })
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v2/item/update", request.url.encodedPath)
        assertEquals("""{"id":"A1","isDeleted":true}""", request.body!!.utf8())
    }

    @Test
    fun foldersRequestContract() {
        repeat(2) { reply("""{"status":"success","data":{"id":"A1","folders":["f2","f1"]}}""") }
        reply("""{"status":"success","data":{"id":"A1"}}""")
        assertEquals(WriteResult.ACCEPTED, call { setFolders("A1", listOf("f1", "f2")) })
        val request = server.takeRequest()
        assertEquals("/api/v2/item/update", request.url.encodedPath)
        assertEquals("""{"id":"A1","folders":["f1","f2"]}""", request.body!!.utf8())
        assertEquals(WriteResult.UNKNOWN, call { setFolders("A1", listOf("f1")) })
        assertEquals(WriteResult.UNKNOWN, call { setFolders("A1", listOf("f1")) })
    }

    /** Eagle 4.0.0 does not return an item in the trash even by ID. */
    @Test
    fun trashedItemIsNotReturned() {
        reply(fixture("trashed"))
        assertNull(call { item("A1") })
    }

    /** Success without the item, with another ID or with the former flag confirms nothing. */
    @Test
    fun successWithoutTheChangedItemIsUncertain() {
        reply("""{"status":"success"}""")
        reply(fixture("trash_reply"))
        reply(fixture("trash_reply"))
        assertEquals(WriteResult.UNKNOWN, call { setDeleted("A1", true) })
        assertEquals(WriteResult.UNKNOWN, call { setDeleted("B9", true) })
        assertEquals(WriteResult.UNKNOWN, call { setDeleted("A1", false) })
    }

    @Test
    fun buildContract() {
        reply("""{"status":"success","data":{"version":"4.0.0","prereleaseVersion":null,"buildVersion":"20260401","platform":"win32"}}""")
        assertEquals(EagleBuild("4.0.0", "20260401"), call { build() })
        assertEquals("/api/v2/app/info", server.takeRequest().url.encodedPath)
    }

    @Test
    fun refusedWriteChangedNothing() {
        reply("""{"status":"error","message":"no such item"}""")
        listOf(400, 401, 404, 302).forEach { reply("", it) }
        repeat(5) { assertEquals(WriteResult.REJECTED, call { setDeleted("A1", true) }) }
        assertEquals(5, server.requestCount)
        server.close()
        assertEquals(WriteResult.REJECTED, call { setDeleted("A1", true) })
    }

    /** Neither a broken connection nor the server's request to retry leads to a second write. */
    @Test
    fun uncertainWriteIsSentOnce() {
        val replies = listOf(
            MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build(),
            MockResponse.Builder().onRequestBody(SocketEffect.CloseSocket()).build(),
            MockResponse.Builder().code(503).addHeader("Retry-After", "0").build(),
            MockResponse.Builder().code(408).build(),
            MockResponse.Builder().code(500).build(),
            MockResponse.Builder().body("not JSON").build(),
        )
        replies.forEachIndexed { index, response ->
            // The connection opened by a read is already in the pool: a write must not use it.
            reply(fixture("item"))
            server.enqueue(response)
            reply("""{"status":"success"}""")
            call { item("A1") }
            assertEquals("$index", WriteResult.UNKNOWN, call { setDeleted("A1", true) })
            // The server's counter lags behind the break, so wait for the requests: a read, one write and nothing else.
            assertEquals("$index", "/api/v2/item/get", server.takeRequest(3, TimeUnit.SECONDS)?.url?.encodedPath)
            assertEquals("$index", "/api/v2/item/update", server.takeRequest(3, TimeUnit.SECONDS)?.url?.encodedPath)
            assertNull("$index", server.takeRequest(300, TimeUnit.MILLISECONDS))
            stop()
            start(MockWebServer())
        }
    }

    @Test
    fun pageRequestContract() {
        reply(fixture("page"))
        call { page(1, 2) }
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v2/item/get", request.url.encodedPath)
        assertEquals(TOKEN, request.url.queryParameter("token"))
        val body = Json.parseToJsonElement(request.body!!.utf8()).jsonObject
        assertEquals(setOf("offset", "limit", "fields"), body.keys)
        assertEquals(1, body.getValue("offset").jsonPrimitive.int)
        assertEquals(2, body.getValue("limit").jsonPrimitive.int)
        assertEquals(
            "id,name,ext,size,btime,mtime,lastModified,modificationTime,width,height,folders,tags,isDeleted,star,duration,annotation".split(","),
            body.getValue("fields").jsonArray.map { it.jsonPrimitive.content },
        )
    }

    @Test
    fun readsFieldsAndToleratesMissing() {
        reply(fixture("page"))
        val (full, bare) = call { page(1, 2) }.items
        assertEquals(
            Item(
                "A2", "Forêt + 1", "png", 2048, 1700000000000, 1700000000123, 1700000000456, 1700000000789,
                640, 480, listOf("F1", "F2"), listOf("épicéa"), false,
            ),
            full,
        )
        assertEquals(Item("A3", "", "", null, null, null, null, null, null, null, emptyList(), emptyList(), null), bare)
    }

    @Test
    fun emptyPage() {
        reply("""{"status":"success","data":{"data":[],"total":0,"offset":0,"limit":200}}""")
        assertEquals(Page(emptyList(), 0, 0, 200), call { page(0, 200) })
    }

    @Test
    fun foreignIdIsNotTaken() {
        reply(fixture("item"))
        assertNull(call { item("A7") })
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("A7", request.url.queryParameter("id"))
    }

    @Test
    fun ambiguousIdIsRefused() {
        reply("""{"status":"success","data":{"data":[{"id":"A1"},{"id":"A1"}],"total":2}}""")
        assertEquals(EagleFailure.MALFORMED, failure { item("A1") }.failure)
    }

    @Test
    fun libraryTreeAndProtection() {
        reply(fixture("library"))
        val library = call { library() }
        assertEquals("""X:\Demo\demo.library""", library.path)
        assertEquals("demo", library.name)
        val (forest, closed) = library.folders
        assertNull(forest.isProtected)
        assertEquals(false, forest.children.single().isProtected)
        assertEquals(true, closed.isProtected)
        assertFalse(library.toString().contains("demo-secret") || library.toString().contains("demo-hint"))
    }

    @Test
    fun thumbnailPathStaysRaw() {
        reply(fixture("thumbnail"))
        assertEquals("X:/Demo/demo.library/images/A1.info/%D0%97%D0%B0%D1%80%D1%8F_thumbnail.png", call { thumbnail("A1") })
        assertEquals("/api/item/thumbnail", server.takeRequest().url.encodedPath)
        reply(fixture("error"))
        assertNull(call { thumbnail("A1") })
        reply("{}", 401)
        assertEquals(EagleFailure.UNAUTHORIZED, failure { thumbnail("A1") }.failure)
    }

    @Test
    fun failuresAreDistinct() {
        reply("$TOKEN", 401)
        assertEquals(EagleFailure.UNAUTHORIZED, failure { library() }.failure)
        reply(fixture("error"))
        assertEquals(EagleFailure.REJECTED, failure { library() }.failure)
        reply("", 500)
        assertEquals(500, failure { library() }.httpCode)
        reply("<html>$TOKEN</html>")
        assertEquals(EagleFailure.MALFORMED, failure { library() }.failure)
        reply("""{"status":"success","data":[{"id":"$TOKEN"}]}""")
        assertEquals(EagleFailure.MALFORMED, failure { page(0, 1) }.failure)
        reply("""{"status":"success"}""")
        assertEquals(EagleFailure.MALFORMED, failure { page(0, 1) }.failure)
    }

    @Test
    fun redirectIsNotFollowed() {
        MockWebServer().use { other ->
            other.start()
            server.enqueue(MockResponse.Builder().code(302).addHeader("Location", other.url("/api/v2/library/info")).build())
            assertEquals(EagleFailure.REDIRECT, failure { library() }.failure)
            assertEquals(0, other.requestCount)
        }
    }

    @Test
    fun closedPortIsRefused() {
        server.close()
        assertEquals(EagleFailure.REFUSED, failure { library() }.failure)
    }

    @Test
    fun publicAddressGetsNoRequest() {
        api = HttpEagleApi(server.hostName, server.port, TOKEN)
        assertEquals(EagleFailure.FORBIDDEN_ADDRESS, failure { library() }.failure)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun tokenIsEncodedAsOneParameter() {
        val odd = "a&id=B9#+ %"
        api = HttpEagleApi(server.hostName, server.port, odd) { _, _ -> true }
        reply(fixture("item"))
        call { item("A1") }
        val url = server.takeRequest().url
        assertEquals(odd, url.queryParameter("token"))
        assertEquals(listOf("A1"), url.queryParameterValues("id"))
        assertTrue(url.fragment == null)
    }

    private companion object {
        const val TOKEN = "demo-token"
    }

    /** The old call returns an item in the trash too, though the new one hides it. */
    @Test
    fun trashedItemById() {
        reply("""{"status":"success","data":{"id":"A1","name":"Dawn","ext":"jpg","size":10,"folders":["F1"],"isDeleted":true}}""")
        val item = call { itemOrTrashed("A1") }!!
        assertEquals(true, item.isDeleted)
        assertEquals(listOf("F1"), item.folders)
        assertEquals("/api/item/info", server.takeRequest().url.encodedPath)
        reply("""{"status":"error"}""")
        assertNull(call { itemOrTrashed("A1") })
    }

    /** An item left only an empty folder: that is not a failure. Other 500 errors remain errors. */
    @Test
    fun leftoverFolderIsNotAFailure() {
        server.enqueue(MockResponse.Builder().code(500).body("""{"status":"error","data":"File does not exist."}""").build())
        assertNull(call { itemOrTrashed("A1") })
        server.enqueue(MockResponse.Builder().code(500).body("""{"status":"error","data":"Oops"}""").build())
        val failure = runCatching { call { itemOrTrashed("A1") } }.exceptionOrNull()
        assertEquals(EagleFailure.HTTP, (failure as EagleException).failure)
    }

    @Test
    fun libraryHistoryAndSwitchContract() {
        reply("""{"status":"success","data":["D:/Demo/one.library","D:/Demo/two.library"]}""")
        assertEquals(listOf("D:/Demo/one.library", "D:/Demo/two.library"), call { recentLibraries() })
        assertEquals("/api/library/history", server.takeRequest().url.encodedPath)
        reply("""{"status":"success","data":true}""")
        assertEquals(WriteResult.ACCEPTED, call { switchLibrary("""D:\Demo\two.library""") })
        val request = server.takeRequest()
        assertEquals("/api/v2/library/switch", request.url.encodedPath)
        assertEquals("""{"libraryPath":"D:\\Demo\\two.library"}""", request.body!!.utf8())
    }

    @Test
    fun switchIsSentOnce() {
        server.enqueue(MockResponse.Builder().code(503).addHeader("Retry-After", "0").build())
        reply("""{"status":"success","data":true}""")
        assertEquals(WriteResult.UNKNOWN, call { switchLibrary("D:/Demo/two.library") })
        assertEquals("/api/v2/library/switch", server.takeRequest(3, TimeUnit.SECONDS)?.url?.encodedPath)
        assertNull(server.takeRequest(300, TimeUnit.MILLISECONDS))
    }
}
