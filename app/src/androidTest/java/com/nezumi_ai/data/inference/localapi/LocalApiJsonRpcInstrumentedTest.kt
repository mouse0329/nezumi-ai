package com.nezumi_ai.data.inference.localapi

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.net.HttpURLConnection
import java.net.URL

@RunWith(AndroidJUnit4::class)
class LocalApiJsonRpcInstrumentedTest {
    @Test
    fun nativeRpcBackendLoadsOnDevice() {
        System.loadLibrary("ggml-rpc")
    }

    @Test
    fun rpcHandlesRequestsOnDevice() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val server = LocalApiHttpServer(context, "127.0.0.1", 0, "test-key")
        server.start()
        try {
            for (path in listOf("/rpc", "/jsonrpc", "/v1/rpc")) {
                val (status, body) = post(server.port, path, """{"jsonrpc":"2.0","method":"ping","id":7}""")
                val response = JSONObject(body)
                assertEquals(200, status)
                assertEquals(7, response.getInt("id"))
                assertEquals(server.port, response.getJSONObject("result").getInt("port"))
            }

            val (unauthorized, _) = post(server.port, "/rpc", "{}", authenticated = false)
            assertEquals(401, unauthorized)

            val (modelsStatus, modelsBody) =
                post(server.port, "/rpc", """{"jsonrpc":"2.0","method":"models.list","id":2}""")
            assertEquals(200, modelsStatus)
            assertEquals("list", JSONObject(modelsBody).getJSONObject("result").getString("object"))

            val (generateStatus, generateBody) =
                post(server.port, "/rpc", """{"jsonrpc":"2.0","method":"generate","params":{},"id":3}""")
            assertEquals(400, generateStatus)
            assertEquals(-32602, JSONObject(generateBody).getJSONObject("error").getInt("code"))

            val (notificationStatus, notificationBody) =
                post(server.port, "/rpc", """{"jsonrpc":"2.0","method":"ping"}""")
            assertEquals(204, notificationStatus)
            assertEquals("", notificationBody)

            val batch = """[{"jsonrpc":"2.0","method":"health","id":1},{"jsonrpc":"2.0","method":"ping"},1]"""
            val (batchStatus, batchBody) = post(server.port, "/rpc", batch)
            val responses = JSONArray(batchBody)
            assertEquals(200, batchStatus)
            assertEquals(2, responses.length())
            assertEquals(1, responses.getJSONObject(0).getInt("id"))
            assertEquals(-32600, responses.getJSONObject(1).getJSONObject("error").getInt("code"))

            val (invalidStatus, invalidBody) = post(server.port, "/rpc", "not json")
            assertEquals(400, invalidStatus)
            assertEquals(-32700, JSONObject(invalidBody).getJSONObject("error").getInt("code"))
        } finally {
            server.stop()
        }
    }

    private fun post(port: Int, path: String, body: String, authenticated: Boolean = true): Pair<Int, String> {
        val connection = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            if (authenticated) connection.setRequestProperty("Authorization", "Bearer test-key")
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val stream = if (status < 400) connection.inputStream else connection.errorStream
            return status to stream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }
}
