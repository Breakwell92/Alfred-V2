package co.dbdigital.alfred.assistant.overlay

import org.junit.Assert.assertEquals
import org.junit.Test

class LevelTest {
    @Test
    fun quietIsZero() = assertEquals(0f, levelFromRms(-2f), 0f)

    @Test
    fun belowQuietClampsToZero() = assertEquals(0f, levelFromRms(-10f), 0f)

    @Test
    fun midwayIsHalf() = assertEquals(0.5f, levelFromRms(4f), 0.0001f)

    @Test
    fun loudIsOne() = assertEquals(1f, levelFromRms(10f), 0f)

    @Test
    fun aboveLoudClampsToOne() = assertEquals(1f, levelFromRms(30f), 0f)
}
