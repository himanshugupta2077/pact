package app.pact.ui.home

import app.pact.life.Area
import app.pact.life.ImportantDate
import app.pact.life.Repeat
import app.pact.modules.Module
import app.pact.ui.dates.toSave
import app.pact.ui.dates.whenLine
import app.pact.ui.modules.ModuleStatus
import app.pact.ui.modules.Tone
import app.pact.ui.settings.Permissions
import app.pact.ui.settings.modulesLine
import app.pact.ui.settings.permissionsLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class DashboardLinesTest {
    private val today = LocalDate.parse("2027-01-10")
    private val all = Permissions(usage = true, accessibility = true, notificationAccess = true, notices = true)

    @Test
    fun `the gear is red only for something really missing`() {
        assertEquals(GearState.FINE, gearState(permissionsMissing = false, accessibilityMissingOnly = false, killOn = false))
        assertEquals(GearState.MISSING, gearState(permissionsMissing = true, accessibilityMissingOnly = true, killOn = false))
        assertEquals("the payment switch turned accessibility off itself", GearState.PAYMENT, gearState(true, true, killOn = true))
        assertEquals("something else is off too", GearState.MISSING, gearState(true, false, killOn = true))
    }

    @Test
    fun `the permissions row`() {
        assertEquals(ModuleStatus(Tone.GOOD, "All on"), permissionsLine(all, killOn = false, killLeftMs = 0))
        assertEquals(Tone.BAD, permissionsLine(all.copy(accessibility = false), false, 0).tone)
        assertEquals(ModuleStatus(Tone.BAD, "Usage access, Notifications", "are off"), permissionsLine(all.copy(usage = false, notices = false), false, 0))
        assertEquals(ModuleStatus(Tone.WATCH, "Notifications", "is off"), permissionsLine(all.copy(notices = false), false, 0))
        assertEquals(
            ModuleStatus(Tone.ACTIVE, "Accessibility off", "for a payment · 12 min left"),
            permissionsLine(all.copy(accessibility = false), killOn = true, killLeftMs = 12 * 60_000L),
        )
        assertEquals(ModuleStatus(Tone.WATCH, "Notifications", "is off"), permissionsLine(all.copy(accessibility = false, notices = false), true, 60_000L))
    }

    @Test
    fun `the modules row`() {
        val on = Module.entries.associateWith { it != Module.LIMITS && it != Module.CALLS }
        val fine = Module.entries.associateWith { ModuleStatus(Tone.GOOD, "On") }
        assertEquals(ModuleStatus(Tone.GOOD, "${Module.entries.size - 2} on", "· 2 off"), modulesLine(on, fine))
        val helperDown = fine + (Module.HELPER to ModuleStatus(Tone.BAD, "Not paired"))
        assertEquals(ModuleStatus(Tone.BAD, "${Module.entries.size - 2} on", "· Helper needs a look"), modulesLine(on, helperDown))
        assertEquals("a module that is off isn't a fault", Tone.GOOD, modulesLine(on, fine + (Module.CALLS to ModuleStatus(Tone.BAD, "Not ready"))).tone)
    }

    @Test
    fun `a date's line and when it is`() {
        val birthday = ImportantDate("a", "Asha's birthday", LocalDate.parse("2020-01-12"), Area.PERSONAL, Repeat.YEARLY)
        assertEquals("Tue 12 Jan · Personal · every year", dateLine(birthday, birthday.next(today)!!, today))
        assertEquals("next in 2 days, Tue 12 Jan", whenLine(birthday, today))
        val filing = ImportantDate("b", "Tax filing", LocalDate.parse("2027-01-11"), Area.JOB)
        assertEquals("Mon 11 Jan · Job", dateLine(filing, filing.date, today))
        assertEquals("tomorrow", whenLine(filing, today))
        assertEquals("today", whenLine(filing.copy(date = today), today))
        assertEquals("passed", whenLine(filing.copy(date = today.minusDays(3)), today))
    }

    @Test
    fun `nothing is saved without a title, and an emptied title keeps the old one`() {
        val draft = ImportantDate("a", "  ", today)
        assertNull(toSave(draft, saved = null))
        assertEquals("Tax filing", toSave(draft.copy(note = "new note"), saved = draft.copy(title = "Tax filing"))?.title)
        assertEquals("new note", toSave(draft.copy(note = "new note"), saved = draft.copy(title = "Tax filing"))?.note)
        assertEquals("Visa", toSave(draft.copy(title = "Visa"), saved = null)?.title)
    }
}
