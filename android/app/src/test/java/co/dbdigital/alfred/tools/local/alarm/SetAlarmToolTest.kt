package co.dbdigital.alfred.tools.local.alarm

import android.content.Intent
import co.dbdigital.alfred.assistant.ActivityStarter
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SetAlarmToolTest {
    private class FakeStarter(val result: Boolean) : ActivityStarter {
        var calls = 0
        override fun start(intent: Intent): Boolean { calls++; return result }
    }

    private fun tool(s: FakeStarter) = SetAlarmTool(s) { Intent() }

    @Test fun invalidArgsReturnErrorResult() = runBlocking {
        val s = FakeStarter(true)
        val r = tool(s).call(buildJsonObject { put("minute", 75) })
        assertTrue(r.isError)
        assertEquals(0, s.calls)
    }

    @Test fun starterFailureIsError() = runBlocking {
        val r = tool(FakeStarter(false)).call(buildJsonObject { put("hour", 6); put("minute", 30) })
        assertTrue(r.isError)
        assertEquals(listOf("Couldn't open the clock app."), r.content)
    }

    @Test fun successText() = runBlocking {
        val r = tool(FakeStarter(true)).call(buildJsonObject {
            put("hour", 6); put("minute", 5); put("label", "gym")
            put("days", buildJsonArray { add(JsonPrimitive("fri")); add(JsonPrimitive("mon")) })
        })
        assertFalse(r.isError)
        assertEquals(listOf("Alarm set for 06:05 (gym) on Mon, Fri"), r.content)
    }
}
