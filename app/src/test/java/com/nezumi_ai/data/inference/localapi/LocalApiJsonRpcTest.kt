package com.nezumi_ai.data.inference.localapi

import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.net.HttpURLConnection
import java.net.URL

@RunWith(RobolectricTestRunner::class)
class LocalApiJsonRpcTest {
    private lateinit var server: LocalApiHttpServer

    @Before
    fun setUp() {
        server = LocalApiHttpServer(RuntimeEnvironment.getApplication(), "127.0.0.1", 0, "test-key")
        server.start()
    }

    @After
    fun tearDown() {
        server.stop()
    }

    @Test
    fun pingWorksOnEachRpcPath() {
        for (path in listOf("/rpc", "/jsonrpc", "/v1/rpc")) {
            val (status, response) = post(path, """{"jsonrpc":"2.0","method":"ping","id":7}""")
            assertEquals(200, status)
            assertEquals("2.0", response.getString("jsonrpc"))
            assertEquals(7, response.getInt("id"))
            assertEquals("ok", response.getJSONObject("result").getString("status"))
            assertEquals(server.port, response.getJSONObject("result").getInt("port"))
        }
    }

    @Test
    fun rpcRequiresConfiguredApiKey() {
        val (status, response) = post("/rpc", """{"jsonrpc":"2.0","method":"ping","id":1}""", false)
        assertEquals(401, status)
        assertEquals("unauthorized", response.getJSONObject("error").getString("type"))
    }

    @Test
    fun modelsListReturnsModelList() {
        val (status, response) = post("/rpc", """{"jsonrpc":"2.0","method":"models.list","id":"models"}""")
        assertEquals(200, status)
        assertEquals("models", response.getString("id"))
        val result = response.getJSONObject("result")
        assertEquals("list", result.getString("object"))
        assertEquals("model", result.getJSONArray("data").getJSONObject(0).getString("object"))
    }

    @Test
    fun invalidRequestsReturnRpcErrors() {
        val cases = listOf(
            "not json" to -32700,
            """{"jsonrpc":"1.0","method":"ping","id":1}""" to -32600,
            """{"jsonrpc":"2.0","method":"ping","id":{}}""" to -32600,
            """{"jsonrpc":"2.0","method":"missing","id":1}""" to -32601,
            """{"jsonrpc":"2.0","method":"ping","params":null,"id":1}""" to -32602,
            """{"jsonrpc":"2.0","method":"generate","params":{},"id":1}""" to -32602,
        )
        for ((request, errorCode) in cases) {
            val (status, response) = post("/rpc", request)
            assertEquals(400, status)
            assertEquals(errorCode, response.getJSONObject("error").getInt("code"))
        }
    }

    @Test
    fun notificationHasNoResponseButNullIdReceivesOne() {
        val (status, body) = postRaw("/rpc", """{"jsonrpc":"2.0","method":"ping"}""")
        assertEquals(204, status)
        assertEquals("", body)
        val (nullIdStatus, response) = post("/rpc", """{"jsonrpc":"2.0","method":"ping","id":null}""")
        assertEquals(200, nullIdStatus)
        assertEquals(true, response.isNull("id"))
    }

    @Test
    fun batchReturnsResponsesOnlyForRequestsAndInvalidEntries() {
        val request = """[{"jsonrpc":"2.0","method":"ping","id":2},{"jsonrpc":"2.0","method":"ping"},1]"""
        val (status, body) = postRaw("/rpc", request)
        assertEquals(200, status)
        val responses = JSONArray(body)
        assertEquals(2, responses.length())
        assertEquals(2, responses.getJSONObject(0).getInt("id"))
        assertEquals(-32600, responses.getJSONObject(1).getJSONObject("error").getInt("code"))
        val (emptyStatus, emptyResponse) = post("/rpc", "[]")
        assertEquals(400, emptyStatus)
        assertEquals(-32600, emptyResponse.getJSONObject("error").getInt("code"))
    }

    private fun post(path: String, body: String, authenticated: Boolean = true): Pair<Int, JSONObject> {
        val (status, response) = postRaw(path, body, authenticated)
        return status to JSONObject(response)
    }

    private fun postRaw(path: String, body: String, authenticated: Boolean = true): Pair<Int, String> {
        val connection = URL("http://127.0.0.1:${server.port}$path").openConnection() as HttpURLConnection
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
