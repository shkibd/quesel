package org.quesel.net

import android.graphics.Rect
import android.graphics.RectF
import android.view.ContextThemeWrapper
import android.widget.LinearLayout
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.quesel.AiEndpoint
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.net.Feature
import org.quesel.runSafely
import org.quesel.ui.AiChat
import org.quesel.ui.SelectionAreas
import org.quesel.ui.lens.ResultsRenderer
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AiChatCancellationTest {
    private class Received(val method: String, val path: String, val body: ByteArray)

    /** A loopback-only fake transport: records each request and answers with a scripted reply. */
    private class Transport {
        private val server = ServerSocket(0, 16, InetAddress.getLoopbackAddress())
        private val ready = java.util.concurrent.CountDownLatch(1)
        private val count = AtomicInteger()
        @Volatile private var closed = false
        @Volatile var reply: (Int) -> Pair<Int, String> = { 200 to OK_JSON }
        val requests = ArrayList<Received>()
        @Volatile var failure: Throwable? = null

        val baseUrl: String get() = "http://127.0.0.1:${server.localPort}/v1"

        init {
            App.work.execute {
                ready.countDown()
                while (!closed) {
                    try {
                        val client = server.accept()
                        client.use { sock ->
                            val input = sock.getInputStream()
                            val head = StringBuilder()
                            while (!head.endsWith("\r\n\r\n")) {
                                val b = input.read()
                                if (b < 0) return@use
                                head.append(b.toChar())
                            }
                            val text = head.toString()
                            val length = Regex("(?i)^content-length\\s*:\\s*(\\d+)", RegexOption.MULTILINE)
                                .find(text)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                            val body = ByteArray(length)
                            var off = 0
                            while (off < length) {
                                val n = input.read(body, off, length - off)
                                if (n < 0) break
                                off += n
                            }
                            val first = text.lineSequence().firstOrNull().orEmpty()
                            val rec = Received(first.substringBefore(' '), first.substringAfter(' ').substringBefore(' '), body.copyOf(off))
                            val index = count.getAndIncrement()
                            synchronized(requests) { requests += rec }
                            val (status, response) = reply(index)
                            val bytes = response.toByteArray()
                            val out = sock.getOutputStream()
                            out.write(("HTTP/1.1 $status X\r\nContent-Type: application/json\r\n" +
                                "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray())
                            out.write(bytes)
                            out.flush()
                        }
                    } catch (e: IOException) {
                        if (!closed) failure = e
                    }
                }
            }
            ready.await()
        }

        fun close() {
            closed = true
            runSafely { server.close() }
        }

        fun body(index: Int): String = synchronized(requests) { String(requests[index].body) }

        fun count(): Int = count.get()
    }

    private lateinit var transport: Transport

    @Before
    fun setUp() {
        RuntimeEnvironment.getApplication()
        Prefs.sp.edit().clear().commit()
        Net.clearCache()
        org.quesel.net.AiChat.reasoningModel("o1") // touch the object under the Robolectric runtime
        transport = Transport()
    }

    @org.junit.After
    fun tearDown() {
        transport.close()
    }

    private fun endpoint(id: String = "e1", name: String = "Lab A", model: String = "test-model") =
        AiEndpoint(id, name, transport.baseUrl, model)

    private fun storeEndpoint(e: AiEndpoint) {
        Prefs.put("ai_endpoints", """[{"id":"${e.id}","name":"${e.name}","url":"${e.url}","model":"${e.model}"}]""")
    }

    private class UiHarness(
        val transport: Transport,
        val encode: (Rect) -> ByteArray = { rect -> byteArrayOf(rect.left.toByte()) },
        val areas: () -> List<SelectionAreas.Area> = { emptyList() },
        val whole: () -> Rect? = { null },
    ) {
        var cancelled = false
        var encodes = 0
        val recorded = ArrayList<Triple<String, String, List<Rect>>>()
        var failure: Throwable? = null
        var retry: (() -> Unit)? = null
        lateinit var chat: AiChat

        init {
            chat = AiChat(
                rendererOf(),
                { _, _, _ -> },
                { _ -> },
                { _, task, _, done ->
                    val ticket = Cancellation { cancelled }
                    done(runSafely { task(ticket) })
                },
                { rect -> encodes++; encode(rect) },
                { provider, prompt, rects -> recorded += Triple(provider, prompt, rects) },
                { e, r -> failure = e; retry = r },
                areas,
                whole,
            )
        }

        private fun rendererOf(): ResultsRenderer {
            val theme = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_Quesel)
            val results = LinearLayout(theme)
            val actions = LinearLayout(theme)
            return ResultsRenderer(theme, { results }, { actions }, { _ -> }, { _ -> }, { _ -> }, { _, _ -> }, {}, { _ -> })
        }
    }

    private fun area(left: Int, size: Int = 10): SelectionAreas.Area =
        SelectionAreas.Area(RectF(left.toFloat(), 0f, left.toFloat() + size, size.toFloat()),
            org.quesel.core.settings.AfterSelection.TEXT)

    @Test
    fun aCurrentRequestSendsExactlyOnce() {
        val e = endpoint()
        storeEndpoint(e)
        val h = UiHarness(transport)
        h.chat.open(e, listOf(Rect(1, 0, 2, 1)), "question")

        assertNull(h.failure)
        assertEquals(1, h.encodes)
        assertEquals(1, transport.count())
        assertEquals(1, h.recorded.size)
        assertEquals(listOf("data:image/jpeg;base64,AQ=="), imageUrls(transport.body(0)))
    }

    private fun imageUrls(body: String): List<String> {
        val content = org.json.JSONObject(body).getJSONArray("messages").getJSONObject(0).getJSONArray("content")
        val out = ArrayList<String>()
        for (i in 0 until content.length()) {
            val part = content.getJSONObject(i)
            if (part.optString("type") == "image_url") out += part.getJSONObject("image_url").getString("url")
        }
        return out
    }

    @Test
    fun aStaleRequestEncodesNothing() {
        val e = endpoint()
        storeEndpoint(e)
        val h = UiHarness(transport)
        h.cancelled = true
        h.chat.open(e, listOf(Rect(1, 0, 2, 1), Rect(2, 0, 3, 1)), "question")

        assertTrue(h.failure is java.util.concurrent.CancellationException)
        assertEquals(0, h.encodes)
        assertEquals(0, transport.count())
        assertNotNull(h.retry)
    }

    @Test
    fun cancellationAfterTheFirstAreaEncodesNoSecondArea() {
        val e = endpoint()
        storeEndpoint(e)
        lateinit var h: UiHarness
        h = UiHarness(transport, encode = { rect ->
            if (rect.left == 1) h.cancelled = true
            byteArrayOf(rect.left.toByte())
        })
        h.chat.open(e, listOf(Rect(1, 0, 2, 1), Rect(2, 0, 3, 1)), "question")

        assertTrue(h.failure is java.util.concurrent.CancellationException)
        assertEquals(1, h.encodes)
        assertEquals(0, transport.count())
    }

    @Test
    fun aStaleRequestDoesNotEncodeOrReachTheKeyOrTheTransport() {
        val e = endpoint()
        val checks = AtomicInteger()
        var keyCalls = 0
        runSafely {
            org.quesel.net.AiChat.ask(e, { keyCalls++; null }, "question", listOf(byteArrayOf(1)),
                cancellation = Cancellation { checks.incrementAndGet() >= 2 })
        }
        assertEquals(2, checks.get())
        assertEquals(0, keyCalls)
        assertEquals(0, transport.count())
    }

    @Test
    fun cancellationBeforeKeyLookupStopsBeforeReadingTheKey() {
        val e = endpoint()
        val checks = AtomicInteger()
        var keyCalls = 0
        val r = runSafely {
            org.quesel.net.AiChat.ask(e, { keyCalls++; null }, "question", emptyList(),
                cancellation = Cancellation { checks.incrementAndGet() >= 2 })
        }
        assertTrue(r.isFailure)
        assertTrue(r.exceptionOrNull() is java.util.concurrent.CancellationException)
        assertEquals(2, checks.get())
        assertEquals(0, keyCalls)
        assertEquals(0, transport.count())
    }

    @Test
    fun cancellationAfterKeyLookupStopsBeforeDispatch() {
        val e = endpoint()
        val checks = AtomicInteger()
        var keyCalls = 0
        var cancelled = false
        val r = runSafely {
            org.quesel.net.AiChat.ask(e, { keyCalls++; cancelled = true; null }, "question", emptyList(),
                cancellation = Cancellation { cancelled || checks.incrementAndGet() >= 99 })
        }
        assertTrue(r.isFailure)
        assertTrue(r.exceptionOrNull() is java.util.concurrent.CancellationException)
        assertEquals(1, keyCalls)
        assertEquals(0, transport.count())
    }

    @Test
    fun eachImageEncodeIsCheckedBeforeAndAfter() {
        val e = endpoint()
        // Checks: #1 initial; #2 before image 1; #3 after image 1; #4 before image 2.
        val before = AtomicInteger()
        val r1 = runSafely {
            org.quesel.net.AiChat.ask(e, { null }, "p1", listOf(byteArrayOf(1), byteArrayOf(2)),
                cancellation = Cancellation { before.incrementAndGet() >= 2 })
        }
        assertTrue(r1.exceptionOrNull() is java.util.concurrent.CancellationException)
        assertEquals(2, before.get())

        val after = AtomicInteger()
        val r2 = runSafely {
            org.quesel.net.AiChat.ask(e, { null }, "p2", listOf(byteArrayOf(1), byteArrayOf(2)),
                cancellation = Cancellation { after.incrementAndGet() >= 3 })
        }
        assertTrue(r2.exceptionOrNull() is java.util.concurrent.CancellationException)
        assertEquals(3, after.get())
        assertEquals(0, transport.count())
    }

    @Test
    fun retryRebuildsTheImagesFromEnabledAreasNow() {
        val e = endpoint()
        storeEndpoint(e)
        val a1 = area(1)
        val a2 = area(2)
        val areas = mutableListOf(a1, a2)
        val h = UiHarness(transport, areas = { areas.filter { it.on } })
        transport.reply = { index -> if (index == 0) 500 to "{}" else 200 to OK_JSON }
        h.chat.open(e, listOf(Rect(a1.rect), Rect(a2.rect)), "question", areas, whole = false)
        assertNotNull(h.failure)
        assertNotNull(h.retry)
        assertEquals(listOf("data:image/jpeg;base64,AQ==", "data:image/jpeg;base64,Ag=="), imageUrls(transport.body(0)))

        a1.on = false
        h.retry?.invoke()
        assertEquals(2, transport.count())
        assertEquals(listOf("data:image/jpeg;base64,Ag=="), imageUrls(transport.body(1)))
        assertEquals(listOf(Rect(a2.rect)), h.recorded.last().third)
    }

    @Test
    fun wholeScreenRetryKeepsTheWholeFrame() {
        val e = endpoint()
        storeEndpoint(e)
        val frame = Rect(0, 0, 100, 200)
        val h = UiHarness(transport, areas = { emptyList() }, whole = { frame })
        transport.reply = { index -> if (index == 0) 500 to "{}" else 200 to OK_JSON }
        h.chat.open(e, listOf(frame), "question", emptyList(), whole = true)
        assertNotNull(h.retry)
        h.retry?.invoke()
        assertEquals(2, transport.count())
        assertEquals(listOf(frame), h.recorded.last().third)
    }

    @Test
    fun validateRunsOnTheRawAnswerBeforeTheCutOffNotice() {
        val e = endpoint()
        var seen: String? = null
        transport.reply = { _ -> 200 to """{"choices":[{"message":{"content":"raw answer"},"finish_reason":"length"}]}""" }
        val out = org.quesel.net.AiChat.ask(e, { null }, "p-cut", emptyList(), validate = { seen = it })
        assertEquals("raw answer", seen)
        assertTrue(out.contains("raw answer"))
        assertTrue(out != seen)
    }

    @Test
    fun reasoningDetectionIsExactNameBased() {
        for (m in listOf("o1", "o1-mini", "o3", "o4-mini", "gpt-5", "gpt-5-mini", "openai/o1")) {
            assertTrue(m, org.quesel.net.AiChat.reasoningModel(m))
        }
        for (m in listOf("o1-local", "o3x", "gpt-5-custom", "gpt-5.1-custom", "llama-3.1")) {
            assertFalse(m, org.quesel.net.AiChat.reasoningModel(m))
        }
    }

    companion object {
        private const val OK_JSON = """{"choices":[{"message":{"content":"answer"},"finish_reason":"stop"}]}"""
    }
}
