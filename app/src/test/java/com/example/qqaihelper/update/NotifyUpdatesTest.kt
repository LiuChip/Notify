package com.example.qqaihelper.update

import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NotifyUpdatesTest {
    private fun lookup(json: String?, current: String = "1.1.10", status: Int = 200): NotifyUpdate {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("https://api.github.com/repos/LiuChip/Notify/releases/latest", request.url.toString())
            assertEquals("GET", request.method)
            assertNull(request.header("Authorization"))
            assertNull(request.body)
            if (json == null) throw IOException("Offline")
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status)
                .message("fixture").body(json.toResponseBody()).build()
        }.build()
        return runBlocking { NotifyUpdates.check(current, client) }
    }

    @Test fun comparesNumericBatchesAndBuildsOnlyRepositoryLinks() {
        val json = """{"tag_name":"v1.1.10","html_url":"https://example.test/other"}"""
        assertEquals(NotifyUpdate.Available("1.1.10", "${NotifyUpdates.RELEASES}/tag/v1.1.10"),
            lookup(json, "1.1.9"))
        assertEquals(NotifyUpdate.Current, lookup(json))
        assertEquals(NotifyUpdate.Current, lookup("""{"tag_name":"1.1.9"}"""))
        assertEquals(NotifyUpdate.Current, lookup("""{"tag_name":"v1.0.0"}""", "1.0"))
        assertEquals(NotifyUpdate.Available("1.2", "${NotifyUpdates.RELEASES}/tag/1.2"),
            lookup("""{"tag_name":"1.2"}"""))
    }

    @Test fun absentOrUnpublishedReleaseIsNotAnUpdate() {
        assertEquals(NotifyUpdate.Empty, lookup("{}", status = 404))
        assertEquals(NotifyUpdate.Empty, lookup("""{"tag_name":"v2.0","draft":true}"""))
        assertEquals(NotifyUpdate.Empty, lookup("""{"tag_name":"v2.0","prerelease":true}"""))
    }

    @Test fun quotaFallbackAcceptsOnlyStableTagsOnTheOriginalRepository() {
        fun limited(code: Int, location: String): NotifyUpdate {
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val req = chain.request()
                val response = Response.Builder().request(req).protocol(Protocol.HTTP_1_1)
                    .message("fixture").body("".toResponseBody())
                if (req.url.host == "api.github.com") {
                    response.code(code).header("X-RateLimit-Remaining", "0")
                } else {
                    assertEquals("${NotifyUpdates.RELEASES}/latest", req.url.toString())
                    response.code(302).header("Location", location)
                }
                response.build()
            }.build()
            return runBlocking { NotifyUpdates.check("1.1.10", client) }
        }
        val prefix = "${NotifyUpdates.RELEASES}/tag/"
        assertEquals(NotifyUpdate.Current, limited(403, prefix + "v1.0.0"))
        assertEquals(NotifyUpdate.Available("1.1.11", prefix + "v1.1.11"), limited(429, prefix + "v1.1.11"))
        assertEquals(NotifyUpdate.Failure, limited(403, prefix + "v1.2.0-alpha"))
        assertEquals(NotifyUpdate.Failure, limited(403, "https://example.test/releases/tag/v2.0"))
    }

    @Test fun rejectsInvalidTagsTruncatedMetadataAndNetworkErrors() {
        for (tag in listOf("v2.0-beta", "v2.0/other", "1.2.3.4", "1234567890123.0", "")) {
            assertEquals(NotifyUpdate.Failure, lookup("""{"tag_name":"$tag"}"""))
        }
        assertEquals(NotifyUpdate.Failure, lookup("""{"tag_name":"v2.0"}""" + " ".repeat(256 * 1024)))
        assertEquals(NotifyUpdate.Failure, lookup("not JSON"))
        assertEquals(NotifyUpdate.Failure, lookup("{}"))
        assertEquals(NotifyUpdate.Failure, lookup(null))
        for (status in listOf(301, 403, 500)) {
            assertEquals(NotifyUpdate.Failure, lookup("""{"tag_name":"v2.0"}""", status = status))
        }
    }
}
