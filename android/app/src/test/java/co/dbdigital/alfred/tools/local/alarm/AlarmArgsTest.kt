package co.dbdigital.alfred.tools.local.alarm

import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek

class AlarmArgsTest {
    @Test fun parsesHourMinute() {
        val r = parseAlarmArgs(buildJsonObject { put("hour", 6); put("minute", 30) })
        assertEquals(AlarmRequest(6, 30, null, emptyList()), r.getOrThrow())
    }

    @Test fun parsesDaysAndLabel() {
        val r = parseAlarmArgs(buildJsonObject {
            put("hour", 7); put("minute", 0); put("label", "gym")
            put("days", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("mon")); add(kotlinx.serialization.json.JsonPrimitive("fri")) })
        }).getOrThrow()
        assertEquals(listOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY), r.days)
        assertEquals("gym", r.label)
    }

    @Test fun rejectsMissingHour() {
        assertTrue(parseAlarmArgs(buildJsonObject { put("minute", 0) }).isFailure)
    }

    @Test fun rejectsMinute75() {
        assertTrue(parseAlarmArgs(buildJsonObject { put("hour", 6); put("minute", 75) }).isFailure)
    }

    @Test fun rejectsUnknownDay() {
        val r = parseAlarmArgs(buildJsonObject {
            put("hour", 6); put("minute", 0)
            put("days", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("someday")) })
        })
        assertTrue(r.isFailure)
    }
}
