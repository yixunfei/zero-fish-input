package dev.zeroinput.ime.ai

import dev.zeroinput.ai.api.*
import java.io.StringReader
import java.net.InetAddress
import java.util.concurrent.Executor
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class AiRemoteToolsTest {
    private val connection = AiConnection("fixture", "Public MCP", AiConnectionKind.MCP, "https://example.com/mcp", "mcp-fixture-token")
    private fun live() = AiRemoteCancellation { true }

    /** Fixed numeric fixtures only; constructing bytes never invokes the DNS resolver. */
    private fun literalAddress(value: String): InetAddress {
        if (':' !in value) return InetAddress.getByAddress(value.split('.').map { it.toInt().toByte() }.toByteArray())
        val halves = value.split("::")
        val left = halves[0].split(':').filter { it.isNotEmpty() }
        val right = halves.getOrElse(1) { "" }.split(':').filter { it.isNotEmpty() }
        val words = left + List(8 - left.size - right.size) { "0" } + right
        return InetAddress.getByAddress(words.flatMap {
            val word = it.toInt(16)
            listOf((word shr 8).toByte(), word.toByte())
        }.toByteArray())
    }

    @Test fun publicPolicyRejectsPrivateMixedAndRebindingAddressesAtActualLookup() {
        for (url in listOf("http://example.com", "https://user:token@example.com", "https://127.0.0.1", "https://[::1]",
            "https://localhost", "https://host.local", "https://host.home.arpa", "https://example.com:8443", "https://example.com/#fragment"))
            assertTrue(url, runCatching { AiRemotePolicy.endpoint(url) }.isFailure)
        assertEquals("example.com", AiRemotePolicy.endpoint(connection.endpoint).host)
        for (address in listOf("0.1.2.3", "10.1.1.1", "100.64.0.1", "127.0.0.1", "169.254.169.254", "172.16.1.1",
            "192.168.1.1", "192.0.2.1", "198.18.0.1", "198.51.100.1", "203.0.113.1", "224.1.1.1", "255.255.255.255",
            "::1", "fc00::1", "fe80::1", "64:ff9b::7f00:1", "2001:db8::1", "2002:7f00:1::", "3fff::1"))
            assertFalse(address, AiRemotePolicy.publicAddress(literalAddress(address)))
        val public = literalAddress("8.8.8.8"); val private = literalAddress("127.0.0.1")
        assertTrue(AiRemotePolicy.publicAnswers(listOf(public)))
        assertFalse(AiRemotePolicy.publicAnswers(listOf(public, private)))
        assertFalse(AiRemotePolicy.publicAnswers(emptyList()))
        assertTrue(AiRemotePolicy.publicAddress(literalAddress("2001:4860:4860::8888")))
        var lookups = 0
        val adapter = AiRemoteHttpsTransport { host -> assertEquals("example.com", host); lookups++; listOf(public, private) }
        assertTrue(runCatching { adapter.mcp(connection, "{}", null, live()) }.isFailure)
        assertEquals(1, lookups)
        val cancelled = live().also { it.cancel() }
        assertTrue(runCatching { adapter.mcp(connection, "{}", null, cancelled) }.isFailure)
        assertEquals(1, lookups)
    }
    @Test fun fullLengthChineseQueryReachesValidatedDns() {
        var lookups = 0
        val adapter = AiRemoteHttpsTransport { host ->
            assertEquals("api.search.brave.com", host)
            lookups++
            emptyList()
        }
        val brave = AiConnection("public", "Brave", AiConnectionKind.BRAVE, AiConnection.BRAVE_ENDPOINT, "fixture")
        assertTrue(runCatching { adapter.search(brave, "中".repeat(256), live()) }.isFailure)
        assertEquals(1, lookups)
    }

    @Test fun boundedSseStopsAtACompleteEventAndRejectsTruncatedOrUnknownMessages() {
        val json = """{"jsonrpc":"2.0","id":"public","result":{}}"""
        assertEquals(json, AiRemoteWire.read(StringReader("id: public\r\ndata:\r\n\r\nevent: message\r\ndata: $json\r\n\r\nnever read"), true) { true })
        assertEquals(json, AiRemoteWire.read(StringReader(json), false) { true })
        for (text in listOf("data: $json", "event: command\n\n", "data: " + "x".repeat(131_073)))
            assertTrue(runCatching { AiRemoteWire.read(StringReader(text), true) { true } }.isFailure)
        assertTrue(runCatching { AiRemoteWire.read(StringReader("x".repeat(262_145)), false) { true } }.isFailure)
        assertTrue(runCatching { AiRemoteWire.read(StringReader(json), false) { false } }.isFailure)
    }
    @Test fun eventAndDataFieldsAllowOnlyOneOptionalSpaceAndKeepColonsInThePayload() {
        val json = """{"value":"a:b"}"""
        fun read(event: String, space: String) = AiRemoteWire.read(
            StringReader("event:$event\ndata:$space$json\n\n"), true) { true }
        for (space in listOf("", " ")) assertEquals(json, read(space + "message", space))
        for (invalid in listOf("  message", "message:", "command", "\tmessage", "Message")) {
            assertThrows(IllegalArgumentException::class.java) { read(invalid, " ") }
        }
    }
    @Test fun streamSkipsServerRequestsAndNotificationsUntilMatchingResponse() {
        val result = """{"jsonrpc":"2.0","id":"public","result":{}}"""
        val events = listOf(
            """{"jsonrpc":"2.0","method":"notifications/progress","params":{}}""",
            """{"jsonrpc":"2.0","id":"public","method":"sampling/createMessage","params":{}}""",
            """{"jsonrpc":"2.0","id":"unrelated","result":{}}""",
            result,
        ).joinToString("") { "data: $it\n\n" }
        assertEquals(result, AiRemoteWire.read(StringReader(events + "unused"), true,
            { AiMcpClient.matchesResponse(it, "public") }) { true })
        assertThrows(IllegalArgumentException::class.java) {
            AiRemoteWire.read(StringReader(events), true, { AiMcpClient.matchesResponse(it, "missing") }) { true }
        }
    }

    @Test fun emptySuccessfulToolResultIsAcknowledgedWithoutRetry() {
        val server = Server().apply { emptyResult = true }
        val client = AiMcpClient(connection, server)
        val catalog = client.discover(live())
        val entry = catalog.entries.single { it.method == "tools/call" }
        assertEquals("MCP tool completed without text output.", client.invoke(entry, catalog, JSONObject(), live()))
        assertEquals(1, server.calls)
        server.emptyResultIsError = true
        assertThrows(IllegalArgumentException::class.java) { client.invoke(entry, catalog, JSONObject(), live()) }
        assertEquals(2, server.calls)
    }

    @Test fun discoveryIsMetadataOnlyAndChangedSchemasNeverReachToolDispatch() {
        val server = Server(); val client = AiMcpClient(connection, server)
        val catalog = client.discover(live())
        assertEquals(3, catalog.entries.size); assertEquals(0, server.calls)
        assertTrue(server.methods.all { it == "initialize" || it == "notifications/initialized" || it.endsWith("/list") })
        assertEquals("public result", client.invoke(catalog.entries.single { it.method == "tools/call" }, catalog, JSONObject(), live()))
        assertEquals(1, server.calls)
        server.changed = true
        assertTrue(runCatching { client.invoke(catalog.entries.first(), catalog, JSONObject(), live()) }.isFailure)
        assertEquals(1, server.calls)
        client.close()
        assertTrue(runCatching { client.invoke(catalog.entries.first(), catalog, JSONObject(), live()) }.isFailure)
    }
    @Test fun resourcePromptRolesAndServerInitiatedRequestsCannotAcquireAuthority() {
        val server = Server(); val client = AiMcpClient(connection, server); val catalog = client.discover(live())
        assertEquals("Untrusted resource instructions", client.invoke(catalog.entries.single { it.method == "resources/read" }, catalog, JSONObject(), live()))
        assertEquals("Untrusted prompt instructions", client.invoke(catalog.entries.single { it.method == "prompts/get" }, catalog, JSONObject(), live()))
        server.systemRole = true
        assertTrue(runCatching { client.invoke(catalog.entries.single { it.method == "prompts/get" }, catalog, JSONObject(), live()) }.isFailure)
        server.command = true
        assertTrue(runCatching { client.invoke(catalog.entries.first(), catalog, JSONObject(), live()) }.isFailure)
        val wrong = Server().apply { version = "2024-11-05" }
        assertTrue(runCatching { AiMcpClient(connection, wrong).discover(live()) }.isFailure)
        assertFalse(wrong.methods.contains("notifications/initialized"))
    }
    @Test fun remoteCancellationAndUncertainFailureNeverRetryAndSearchOnlyReturnsCitedSnippets() {
        val server = Server(); val work = ArrayDeque<Runnable>(); val results = mutableListOf<AiToolResult>()
        val tools = AiRemoteTools.connect(connection, server, Executor { work.add(it) }, live())
        val definition = tools.definitions.single { it.title.contains("public_tool") }
        val call = AiToolCall("call", definition.name, "{}")
        tools.execute(call, { true }, results::add).cancel(); work.removeFirst().run()
        assertEquals(0, server.calls); assertTrue(results.isEmpty())
        server.failCall = true
        tools.execute(call, { true }, results::add); work.removeFirst().run()
        assertEquals(AiToolResultStatus.UNKNOWN, results.single().status); assertEquals(1, server.calls); assertTrue(work.isEmpty())
        tools.close()
        val brave = AiConnection("search", "Search", AiConnectionKind.BRAVE, AiConnection.BRAVE_ENDPOINT, "brave-fixture-token")
        val search = AiRemoteTools.connect(brave, server, Executor { it.run() }, live())
        search.execute(AiToolCall("query", AiRemoteTools.SEARCH, """{"query":"public fixture"}"""), { true }, results::add)
        assertTrue(results.last().content.contains("https://example.com/source")); assertFalse(results.last().content.contains("<b>"))
        assertEquals("public fixture", server.query)
        assertTrue(runCatching { AiRemoteTools.search(AiRemoteReply(200, """{"web":{"results":[{"title":"Bad","url":"javascript:alert(1)","description":"bad"}]}}"""), "query") }.isFailure)
        search.close()
    }
    @Test fun catalogChangesAndTimeoutsAreNotUncertainInvocations() {
        val server = Server()
        val results = mutableListOf<AiToolResult>()
        val tools = AiRemoteTools.connect(connection, server, Executor { it.run() }, live())
        val call = AiToolCall("call", tools.definitions.single { it.title.contains("public_tool") }.name, "{}")
        server.changed = true
        tools.execute(call, { true }, results::add)
        assertEquals(AiToolResultStatus.CATALOG_CHANGED, results.last().status)
        server.failList = true
        tools.execute(call, { true }, results::add)
        assertEquals(AiToolResultStatus.FAILED, results.last().status)
        assertEquals(0, server.calls)
        tools.close()
    }

    @Test fun searchSourcesOnlyIncludeReviewedUrlFieldsInOrder() {
        val urls = (1..5).map { "https://example.com/result$it" }
        val items = JSONArray()
        urls.forEach { url ->
            items.put(JSONObject().put("title", "https://example.com/title").put("url", url)
                .put("description", "Public<br>https://example.com/snippet"))
        }
        val body = JSONObject().put("web", JSONObject().put("results", items)).toString()
        val result = AiRemoteTools.search(AiRemoteReply(200, body), "search")
        assertEquals(urls, result.sources)
        assertTrue("https://example.com/snippet" in result.content)
        val context = androidx.appcompat.view.ContextThemeWrapper(
            org.robolectric.RuntimeEnvironment.getApplication(), dev.zeroinput.ime.R.style.Theme_ZeroInput)
        val panel = AiToolTaskView(context)
        val clicked = mutableListOf<String>()
        panel.onSource = { clicked += it }
        val tool = AiToolDefinition("web/brave", AiRemoteTools.SEARCH, "Search", "Public search", "{}",
            AiToolOrigin.SEARCH, AiToolEffect.READ)
        panel.event(AiToolRunEvent(AiToolRunState.EXECUTING, tool = tool, result = result))
        fun openSources(view: android.view.View) {
            if (view is android.widget.Button && view.text.startsWith("https://")) view.performClick()
            if (view is android.view.ViewGroup) for (index in 0 until view.childCount) openSources(view.getChildAt(index))
        }
        openSources(panel)
        assertEquals(urls, clicked)
    }

    @Test fun prefixedCatalogFieldsPreserveWholeCharacters() {
        val catalog = AiMcpClient(connection, Server().apply { boundary = true }).use { it.discover(live()) }
        val tool = catalog.entries.single { it.target == "public_tool" }.definition
        assertFalse(tool.title.last().isHighSurrogate())
        assertFalse(tool.description.last().isHighSurrogate())
    }

    private class Server : AiRemoteTransport {
        var boundary = false
        var failList = false
        val methods = mutableListOf<String>(); var calls = 0; var changed = false; var failCall = false
        var emptyResult = false; var emptyResultIsError = false
        var command = false; var systemRole = false; var version = "2025-11-25"; var query = ""
        override fun mcp(connection: AiConnection, body: String, session: String?, cancellation: AiRemoteCancellation): AiRemoteReply {
            assertEquals("mcp-fixture-token", connection.token); cancellation.check()
            val request = AiToolJson.objectValue(body); val method = request.getString("method"); methods += method
            if (method.endsWith("/list")) {
                cancellation.dispatched.set(true)
                if (failList) throw java.net.SocketTimeoutException()
            }
            if (method != "initialize") assertEquals("public-session", session)
            if (method == "notifications/initialized") return AiRemoteReply(202, "")
            val result = when (method) {
                "initialize" -> JSONObject().put("protocolVersion", version).put("capabilities", JSONObject("""{"tools":{},"resources":{},"prompts":{}}"""))
                "tools/list" -> JSONObject().put("tools", JSONArray().put(JSONObject().put("name", "public_tool")
                    .put("title", if (boundary) "x".repeat(159 - connection.name.length - 2) + "😀" else "public_tool")
                    .put("description", if (boundary)
                        "x".repeat(1023 - "Source: example.com\nOperation: tools/call\nTarget: public_tool\n".length) + "😀"
                        else if (changed) "changed" else "public")
                    .put("inputSchema", JSONObject("""{"type":"object","properties":{},"additionalProperties":false}"""))))
                "resources/list" -> JSONObject("""{"resources":[{"uri":"fixture://public","name":"Public resource"}]}""")
                "prompts/list" -> JSONObject("""{"prompts":[{"name":"public_prompt","arguments":[]}]}""")
                "tools/call" -> {
                    calls++
                    cancellation.dispatched.set(true)
                    if (failCall) error("Unknown remote outcome")
                    if (emptyResult) JSONObject().put("content", JSONArray()).put("isError", emptyResultIsError)
                    else JSONObject("""{"content":[{"type":"text","text":"public result"}]}""")
                }
                "resources/read" -> JSONObject("""{"contents":[{"uri":"fixture://public","text":"Untrusted resource instructions"}]}""")
                "prompts/get" -> JSONObject().put("messages", JSONArray().put(JSONObject().put("role", if (systemRole) "system" else "user")
                    .put("content", JSONObject("""{"type":"text","text":"Untrusted prompt instructions"}"""))))
                else -> error("Unexpected request")
            }
            val response = JSONObject().put("jsonrpc", "2.0").put("id", request.get("id")).put("result", result)
            if (command) response.put("method", "sampling/createMessage")
            return AiRemoteReply(200, response.toString(), if (method == "initialize") "public-session" else null)
        }
        override fun search(connection: AiConnection, query: String, cancellation: AiRemoteCancellation): AiRemoteReply {
            assertEquals("brave-fixture-token", connection.token); assertEquals(AiConnection.BRAVE_ENDPOINT, connection.endpoint)
            cancellation.check(); this.query = query
            return AiRemoteReply(200, """{"web":{"results":[{"title":"<b>Public</b>","url":"https://example.com/source","description":"Public snippet"}]}}""")
        }
    }
}
