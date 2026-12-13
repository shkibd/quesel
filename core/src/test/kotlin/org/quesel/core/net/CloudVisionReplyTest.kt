package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudVisionReplyTest {
    private val error = """{"responses":[{"error":{"code":14,"message":"Backend unavailable"}}]}"""
    private val empty = """{"responses":[{}]}"""
    private val emptyPages = """{"responses":[{"fullTextAnnotation":{"pages":[]}}]}"""

    @Test
    fun aPerImageErrorCarriesTheServerMessage() {
        assertEquals(CloudVisionReply.ImageError("Backend unavailable"), CloudVisionReply.check(error))
    }

    @Test
    fun malformedJsonIsRejected() {
        assertTrue(CloudVisionReply.check("""{"responses":[""") is CloudVisionReply.Malformed)
        assertTrue(CloudVisionReply.check("not json") is CloudVisionReply.Malformed)
        assertTrue(CloudVisionReply.check("") is CloudVisionReply.Malformed)
    }

    @Test
    fun aValidEmptyAnswerIsValid() {
        assertEquals(CloudVisionReply.Valid, CloudVisionReply.check(empty))
        assertEquals(CloudVisionReply.Valid, CloudVisionReply.check(emptyPages))
    }

    @Test
    fun missingOrEmptyResponsesIsNotAValidAnswer() {
        assertEquals(CloudVisionReply.Empty, CloudVisionReply.check("{}"))
        assertEquals(CloudVisionReply.Empty, CloudVisionReply.check("""{"responses":[]}"""))
        assertEquals(CloudVisionReply.Empty, CloudVisionReply.check("""{"responses":"none"}"""))
    }

    @Test
    fun aResponseThatIsNotAnObjectIsMalformed() {
        assertTrue(CloudVisionReply.check("""{"responses":["text"]}""") is CloudVisionReply.Malformed)
        assertTrue(CloudVisionReply.check("""{"responses":[null]}""") is CloudVisionReply.Malformed)
        assertTrue(CloudVisionReply.check("""["responses"]""") is CloudVisionReply.Malformed)
    }

    @Test
    fun theShapesTheParserWalksMustBeObjects() {
        val page = """{"responses":[{"fullTextAnnotation":{"pages":["page"]}}]}"""
        assertTrue(CloudVisionReply.check(page) is CloudVisionReply.Malformed)
        val block = """{"responses":[{"fullTextAnnotation":{"pages":[{"blocks":["block"]}]}}]}"""
        assertTrue(CloudVisionReply.check(block) is CloudVisionReply.Malformed)
        val paragraph = """{"responses":[{"fullTextAnnotation":{"pages":[{"blocks":[{"paragraphs":["p"]}]}]}}]}"""
        assertTrue(CloudVisionReply.check(paragraph) is CloudVisionReply.Malformed)
        val word = """{"responses":[{"fullTextAnnotation":{"pages":[{"blocks":[{"paragraphs":[{"words":["w"]}]}]}]}}]}"""
        assertTrue(CloudVisionReply.check(word) is CloudVisionReply.Malformed)
        val symbol = """{"responses":[{"fullTextAnnotation":{"pages":[{"blocks":[{"paragraphs":[{"words":[{"symbols":["s"]}]}]}]}]}}]}"""
        assertTrue(CloudVisionReply.check(symbol) is CloudVisionReply.Malformed)
        val vertex = """{"responses":[{"fullTextAnnotation":{"pages":[{"blocks":[{"paragraphs":[{"words":[{"symbols":[{"text":"a"}],"boundingBox":{"vertices":["v",{}, {}, {}]}}]}]}]}]}}]}"""
        assertTrue(CloudVisionReply.check(vertex) is CloudVisionReply.Malformed)
        // The parser reads a word's box even when the word has no symbols (verifier finding).
        val noSymbols = """{"responses":[{"fullTextAnnotation":{"pages":[{"blocks":[{"paragraphs":[{"words":[{"boundingBox":{"vertices":[null,{}, {}, {}]}}]}]}]}]}}]}"""
        assertTrue(CloudVisionReply.check(noSymbols) is CloudVisionReply.Malformed)
    }

    @Test
    fun fieldsTheParserIgnoresAreNotMalformed() {
        // optJSONArray returns null for a value of another type: the parser skips it, not throws.
        assertEquals(CloudVisionReply.Valid, CloudVisionReply.check("""{"responses":[{"fullTextAnnotation":{"pages":"pages"}}]}"""))
        assertEquals(
            CloudVisionReply.Valid,
            CloudVisionReply.check("""{"responses":[{"fullTextAnnotation":{"pages":[{"blocks":"blocks"}]}}]}"""),
        )
        assertEquals(
            CloudVisionReply.Valid,
            CloudVisionReply.check("""{"responses":[{"fullTextAnnotation":{"pages":[{"blocks":[{"paragraphs":[{"words":[{"symbols":[{"text":"a"}],"boundingBox":{"vertices":"vertices"}}]}]}]}]}}]}"""),
        )
    }

    @Test
    fun aTransientErrorIsNotCachedButTheEmptyRetryIs() {
        // Mirrors Net.cached: the lambda's answer is stored only when the check accepts it, an
        // error answer is thrown and therefore asked for again after the backend recovers.
        val bodies = ArrayDeque(listOf(error, empty))
        var requests = 0
        var cached: CloudVisionReply? = null
        fun fetch(): CloudVisionReply {
            cached?.let { return it }
            requests++
            val answer = CloudVisionReply.check(bodies.removeFirst())
            if (answer == CloudVisionReply.Valid) cached = answer
            return answer
        }
        assertTrue(fetch() is CloudVisionReply.ImageError)
        assertEquals(1, requests)
        assertEquals(CloudVisionReply.Valid, fetch())
        assertEquals(2, requests)
        assertEquals(CloudVisionReply.Valid, fetch())
        assertEquals(2, requests)
    }

    @Test
    fun malformedJsonIsNotCachedEither() {
        val bodies = ArrayDeque(listOf("""{"responses":[""", emptyPages))
        var requests = 0
        var cached: CloudVisionReply? = null
        fun fetch(): CloudVisionReply {
            cached?.let { return it }
            requests++
            val answer = CloudVisionReply.check(bodies.removeFirst())
            if (answer == CloudVisionReply.Valid) cached = answer
            return answer
        }
        assertTrue(fetch() is CloudVisionReply.Malformed)
        assertEquals(CloudVisionReply.Valid, fetch())
        assertEquals(2, requests)
        assertEquals(CloudVisionReply.Valid, fetch())
        assertEquals(2, requests)
    }
}
