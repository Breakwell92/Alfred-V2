package co.dbdigital.alfred.tools

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolRegistryTest {
    @Test
    fun firstSourceWinsOnClash() = runTest {
        val a = LocalToolSource(setOf(FakeLocalTool("dup", { ToolResult(listOf("A")) })))
        val b = LocalToolSource(setOf(FakeLocalTool("dup", { ToolResult(listOf("B")) })))
        val registry = ToolRegistry(listOf(a, b))
        assertEquals(1, registry.tools().size)
        assertEquals(listOf("A"), registry.call("dup", buildJsonObject { }).content)
    }

    @Test
    fun clashingRemoteToolRenamedAndRouted() = runTest {
        val local = LocalToolSource(setOf(FakeLocalTool("dup", { ToolResult(listOf("local")) })))
        val remote = object : ToolSource {
            override val id = "server"
            val called = mutableListOf<String>()
            override suspend fun listTools() = listOf(
                ToolDefinition("dup", "remote dup", buildJsonObject { }),
                ToolDefinition("ping", "remote ping", buildJsonObject { }),
            )
            override suspend fun callTool(name: String, args: JsonObject): ToolResult {
                called += name
                return ToolResult(listOf("remote:$name"))
            }
        }
        val registry = ToolRegistry(listOf(local, remote))
        assertEquals(listOf("dup", "server_dup", "ping"), registry.tools().map { it.name })
        assertEquals("remote dup", registry.tools().first { it.name == "server_dup" }.description)
        assertEquals(listOf("local"), registry.call("dup", buildJsonObject { }).content)
        assertEquals(listOf("remote:dup"), registry.call("server_dup", buildJsonObject { }).content)
        assertEquals(listOf("remote:ping"), registry.call("ping", buildJsonObject { }).content)
        assertEquals(listOf("dup", "ping"), remote.called)
    }

    @Test
    fun confirmableToolOnlyRunsThroughTheConfirmedPath() = runTest {
        val called = mutableListOf<String>()
        val source = object : ToolSource {
            override val id = "s"
            override suspend fun listTools() =
                listOf(ToolDefinition("send_x", "send", buildJsonObject { }, requiresConfirmation = true))
            override suspend fun callTool(name: String, args: JsonObject): ToolResult {
                called += name
                return ToolResult(listOf("Sent"))
            }
        }
        val registry = ToolRegistry(listOf(source))
        val plain = registry.call("send_x", buildJsonObject { })
        assertTrue(plain.isError)
        assertTrue(called.isEmpty())
        assertEquals(listOf("Sent"), registry.callConfirmed("send_x", buildJsonObject { }).content)
        assertEquals(listOf("send_x"), called)
    }

    @Test
    fun unknownToolIsErrorResult() = runTest {
        val result = registryOf().call("nope", buildJsonObject { })
        assertTrue(result.isError)
        assertEquals(listOf("Unknown tool: nope"), result.content)
    }
}
