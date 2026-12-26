package app.pact.helper

/** What Pact and the recorder app agree on. */
object RecorderLink {
    const val PKG = "app.pact.recorder"
    const val SERVICE = "app.pact.recorder.RecorderService"
    const val RUN = "app.pact.recorder.Run"
    const val NAME = "app.pact.recorder.Link"

    /** Takes a command and maybe an open file, answers with text. */
    const val ASK = 1
}
