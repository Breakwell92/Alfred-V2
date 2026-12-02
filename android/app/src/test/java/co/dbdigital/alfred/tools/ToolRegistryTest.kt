package co.dbdigital.alfred.tools

import kotlinx.coroutines.test.runTest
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
    fun unknownToolIsErrorResult() = runTest {
        val result = registryOf().call("nope", buildJsonObject { })
        assertTrue(result.isError)
        assertEquals(listOf("Unknown tool: nope"), result.content)
    }
}
