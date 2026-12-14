package app.pact.widget

import app.pact.ship.AllDevices
import app.pact.widget.ScreenRow.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenRowsTest {
    private val day = AllDevices.parse(
        """
        {"day":"2026-12-14","screen_seconds":18000,
         "classes":[{"id":"work","name":"Work","seconds":3600},{"id":"personal","name":"Personal","seconds":4800},
                    {"id":"time-pass","name":"Time-pass","seconds":9600}],
         "devices":[{"id":"p","label":"Phone","seconds":10400},{"id":"m","label":"Mac","seconds":7600}],
         "buckets":[{"id":"work-build","name":"Engineering","class":"work","seconds":2600},
                    {"id":"work-comms","name":"Meetings & chat","class":"work","seconds":800},
                    {"id":"work-docs","name":"Docs & compliance","class":"work","seconds":7},
                    {"id":"work","name":"Work","class":"work","seconds":170},
                    {"id":"communication","name":"People","class":"personal","seconds":1800},
                    {"id":"other","name":"Mixed","class":"personal","seconds":2400},
                    {"id":"life","name":"Life admin","class":"personal","seconds":200},
                    {"id":"tools","name":"Productivity & tools","class":"personal","seconds":170},
                    {"id":"career","name":"Career","class":"personal","seconds":120},
                    {"id":"learning","name":"Learning","class":"personal","seconds":0},
                    {"id":"personal","name":"Personal","class":"personal","seconds":0},
                    {"id":"time-pass","name":"Time-pass","class":"time-pass","seconds":0}]}
        """.trimIndent(),
        0L,
    )

    // Devices 2 x 20 + 10 = 50, classes 3 x 30 = 90, each sub-bucket 20.
    private val heights = RowHeights(device = 20f, divider = 10f, klass = 30f, sub = 20f)

    private fun names(rows: List<ScreenRow>) = rows.filter { it.kind != Kind.DIVIDER }.map { it.name }

    @Test
    fun closedShowsDevicesThenClasses() {
        val rows = screenRows(day, null, 0f, heights)
        assertEquals(
            listOf(Kind.DEVICE, Kind.DEVICE, Kind.DIVIDER, Kind.CLASS, Kind.CLASS, Kind.CLASS),
            rows.map { it.kind },
        )
        assertEquals(listOf("Phone", "Mac", "Work", "Personal", "Time-pass"), names(rows))
        assertTrue(rows.none { it.open })
    }

    @Test
    fun openClassListsItsSubBucketsBiggestFirst() {
        val rows = screenRows(day, "work", 0f, heights)
        // Under a minute is left out; time on the class itself reads "Other".
        assertEquals(listOf("Phone", "Mac", "Work", "Engineering", "Meetings & chat", "Other", "Personal", "Time-pass"), names(rows))
        val work = rows.first { it.id == "work" && it.kind == Kind.CLASS }
        assertTrue(work.open)
        assertEquals(listOf("work", "work", "work"), rows.filter { it.kind == Kind.SUB }.map { it.classId })
    }

    @Test
    fun aClassWithNothingInsideCannotOpen() {
        val rows = screenRows(day, "time-pass", 0f, heights)
        val timePass = rows.first { it.id == "time-pass" }
        assertEquals(false, timePass.canOpen)
        assertEquals(false, timePass.open)
        assertTrue(rows.first { it.id == "personal" }.canOpen)
    }

    @Test
    fun devicesStepAsideWhenTheOpenClassNeedsTheRoom() {
        // 90 for classes + 50 for devices leaves 60: three sub-buckets fit, Personal has five.
        val rows = screenRows(day, "personal", 200f, heights)
        assertTrue(rows.none { it.kind == Kind.DEVICE || it.kind == Kind.DIVIDER })
        assertEquals(listOf("Work", "Personal", "Mixed", "People", "Life admin", "Productivity & tools", "Career", "Time-pass"), names(rows))
        // Work's three fit beside the devices.
        assertEquals(2, screenRows(day, "work", 200f, heights).count { it.kind == Kind.DEVICE })
    }

    @Test
    fun theSmallestFoldIntoOneLineWhenEvenThatIsShort() {
        // 90 for classes leaves 60 without devices: two sub-buckets, then the rest as one line.
        val rows = screenRows(day, "personal", 150f, heights)
        val subs = rows.filter { it.kind == Kind.SUB }
        assertEquals(listOf("Mixed", "People", "3 more"), subs.map { it.name })
        assertEquals(490.0, subs.last().seconds, 0.0)
    }

    @Test
    fun tooSmallForTheClassesShowsOnlyTheTotal() {
        assertEquals(emptyList<ScreenRow>(), screenRows(day, null, 80f, heights))
        // Classes fit, devices do not.
        assertEquals(listOf("Work", "Personal", "Time-pass"), names(screenRows(day, null, 100f, heights)))
    }

    @Test
    fun anOpenClassThatIsGoneIsIgnored() {
        assertEquals(names(screenRows(day, null, 0f, heights)), names(screenRows(day, "old-class", 0f, heights)))
    }
}
