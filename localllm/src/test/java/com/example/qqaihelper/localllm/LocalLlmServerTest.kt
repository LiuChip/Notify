package com.example.qqaihelper.localllm

import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class LocalLlmServerTest {
    @Test fun localModelEndpointStartsOnLoopbackWithoutLoadingWeights() {
        val server = LocalLlmServer(0, "fixture") { _, _, _ -> error("Unexpected inference") }
        try {
            server.start(3_000, true)
            assertEquals("127.0.0.1", server.hostname)
            val url = URL("http://127.0.0.1:${server.listeningPort}/v1/models")
            val connection = url.openConnection(Proxy.NO_PROXY) as HttpURLConnection
            try {
                connection.connectTimeout = 3_000
                connection.readTimeout = 3_000
                assertEquals(200, connection.responseCode)
                val response = connection.inputStream.bufferedReader().use { it.readText() }
                assertEquals("fixture", JSONObject(response).getJSONArray("data").getJSONObject(0).getString("id"))
            } finally {
                connection.disconnect()
            }
        } finally {
            server.stop()
        }
    }
}
