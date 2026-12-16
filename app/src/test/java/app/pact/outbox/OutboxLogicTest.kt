package app.pact.outbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OutboxLogicTest {
    @Test
    fun sha256KnownVectors() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", sha256Hex(""))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", sha256Hex("abc"))
        // UTF-8 bytes, not UTF-16: "é" is c3 a9.
        assertEquals("4a99557e4033c3539de2eb65472017cad5f9557f7a0625a09f1c3f6e2ba69c4c", sha256Hex("é"))
        assertEquals(64, sha256Hex("Hi Ana, “done”").length)
    }

    @Test
    fun workStillRunningOrNeverWatched() {
        assertNull(workEnded(null, OutboxLive()))
        assertNull(workEnded("a", OutboxLive(working = "a")))
    }

    @Test
    fun workEndsWithProblemAnswerOrRedo() {
        assertEquals(WorkEnd.Problem("timed out"), workEnded("a", OutboxLive(problems = mapOf("a" to "timed out"), answers = mapOf("a" to "x"))))
        assertEquals(WorkEnd.Answer("Still needed."), workEnded("a", OutboxLive(answers = mapOf("a" to "Still needed."))))
        assertEquals(WorkEnd.Redone, workEnded("a", OutboxLive(answers = mapOf("b" to "other"))))
        assertEquals(WorkEnd.Redone, workEnded("a", OutboxLive(working = "b", problems = mapOf("a" to " "))))
    }

    @Test
    fun sendsOnlyWhatTheMacSaved() {
        val saved = Draft(id = "a", draft = "AI text", final = "Hi Ana")
        assertEquals("Hi Ana", savedForSend(saved, "Hi Ana"))
        assertEquals("Hi Ana", savedForSend(saved, "  Hi Ana\n"))
        assertNull(savedForSend(saved, "Hi Ana!"))
        assertNull(savedForSend(saved.copy(final = null), "Hi Ana"))
        assertNull(savedForSend(saved.copy(final = ""), ""))
        assertNull(savedForSend(null, "Hi Ana"))
    }

    @Test
    fun tokenProblems() {
        assertEquals(OutboxProblem.Kind.REFUSED, tokenProblem(401))
        assertEquals(OutboxProblem.Kind.FORBIDDEN, tokenProblem(403))
        assertEquals(OutboxProblem.Kind.LOCKED, tokenProblem(429))
        assertNull(tokenProblem(400))
        assertNull(tokenProblem(409))
        assertEquals("Tailscale is off on this phone.", problemText(OutboxProblem.Kind.NO_VPN))
    }

    @Test
    fun replies() {
        assertEquals("bad id", HubReply(400, parseJson("""{"error":"bad id"}""")).error)
        assertEquals("the Mac answered http 500", HubReply(500, parseJson("<html>")).error)
    }
}
