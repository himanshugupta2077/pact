package app.pact.outbox

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.pact.PactApp
import app.pact.modules.Module
import app.pact.util.ModuleLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * The Outbox on the phone. Everything it shows lives here, in memory only: no message text,
 * name or token is written to storage or the log. Only the pending count is kept, for the home row.
 */
class OutboxViewModel(private val app: PactApp) : ViewModel() {
    var state by mutableStateOf<OutboxState?>(null)
        private set

    /** Why the last refresh failed, as one line. The last loaded state stays on screen meanwhile. */
    var problem by mutableStateOf<String?>(null)
        private set
    var tab by mutableStateOf(OutboxTab.REVIEW)
        private set
    var tag by mutableStateOf<Tag?>(null)
        private set

    /** The person (a [PersonGroup] id) whose page is open; null shows the list. */
    var selection by mutableStateOf<String?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var notice by mutableStateOf<String?>(null)
        private set

    /** The draft just dropped, for Undo. */
    var undoDrop by mutableStateOf<Draft?>(null)
        private set

    /** (draft id, warning) after the Mac asked to check before sending. */
    var warning by mutableStateOf<Pair<String, String>?>(null)
        private set

    /** The draft the AI on the Mac is redoing or checking. */
    var working by mutableStateOf<String?>(null)
        private set

    /** Editor text per draft, while it differs from what the Mac last sent. */
    val texts = mutableStateMapOf<String, String>()
    val asks = mutableStateMapOf<String, String>()
    val remember = mutableStateMapOf<String, Boolean>()
    val recent = mutableStateMapOf<String, List<ChatLine>>()

    /** Why a redo or check didn't start; [OutboxLive.problems] covers why one failed. */
    val startProblems = mutableStateMapOf<String, String>()

    private val unsaved = mutableMapOf<String, String>()
    private val saveJobs = mutableMapOf<String, Job>()
    private var pollJob: Job? = null
    private var noticeJob: Job? = null
    private var loggedLoad = false

    /** Bumped when an action starts: a state read that began before it is stale and dropped. */
    private var generation = 0
    private var loggedProblem: OutboxProblem.Kind? = null

    val enabled: Boolean get() = app.modules.isOn(Module.OUTBOX)

    val groups: List<PersonGroup> get() = state?.groups(tab, tag).orEmpty()
    val selected: PersonGroup? get() = selection?.let { key -> groups.firstOrNull { it.id == key } }

    fun text(d: Draft): String = texts[d.id] ?: d.text

    // Navigation inside the Outbox

    fun showTab(t: OutboxTab) {
        if (t == tab) return
        tab = t
        selection = null
        clearNotice()
    }

    /** Tap a tag: only drafts with it show. Tap the picked one again, or All, to see everything. */
    fun pick(t: Tag?) {
        tag = if (t != null && tag?.id == t.id) null else t
        selection = null
    }

    fun open(group: PersonGroup) {
        selection = group.id
        if (undoDrop == null) clearNotice()
    }

    fun back() {
        flushSaves()
        selection = null
        if (undoDrop == null) clearNotice()
    }

    fun dismissWarning() {
        warning = null
    }

    // Loading

    /** Polls while the screen is in front: every 3 s while the AI works on a draft, else every 10 s. */
    fun resume() {
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            while (isActive) {
                refresh()
                delay(if (working != null) 3_000 else 10_000)
            }
        }
    }

    fun pause() {
        pollJob?.cancel()
        pollJob = null
        flushSaves()
    }

    suspend fun refresh() {
        if (!enabled) return
        val gen = generation
        try {
            val s = OutboxClient.state(app)
            if (gen != generation) return
            apply(s)
            problem = null
            loggedProblem = null
            if (!loggedLoad) {
                loggedLoad = true
                ModuleLog.log(app, OutboxClient.MODULE, "loaded")
            }
        } catch (e: OutboxProblem) {
            problem = e.message
            if (loggedProblem != e.kind) {
                loggedProblem = e.kind
                ModuleLog.log(app, OutboxClient.MODULE, "state: ${e.kind.name.lowercase()}")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            problem = "The Mac's answer couldn't be read."
        }
    }

    private fun apply(s: OutboxState) {
        val was = working
        val end = workEnded(was, s.live)
        state = s
        working = s.live.working
        keepCount(s)
        if (was != null && end != null) ended(was, end)
        // Stay on the person while they still have drafts in this tab, else back to the list.
        if (selection != null && selected == null) selection = null
    }

    private fun keepCount(s: OutboxState) {
        val n = s.pending.size
        val (last, at) = OutboxClient.lastCount(app)
        if (at == 0L || last != n || System.currentTimeMillis() - at > 60_000) OutboxClient.saveCount(app, n)
    }

    /** The AI finished with a draft: show the trouble, the answer, or the rewritten draft. */
    private fun ended(id: String, end: WorkEnd) {
        when (end) {
            is WorkEnd.Problem -> Unit
            is WorkEnd.Answer -> asks.remove(id)
            WorkEnd.Redone -> {
                texts.remove(id)
                asks.remove(id)
                remember.remove(id)
                show("Redone.")
                follow(id)
            }
        }
    }

    /** After a redo or undo the draft may belong to another person: open it where it now lives. */
    private fun follow(id: String) {
        val d = state?.items?.firstOrNull { it.id == id } ?: return
        if (!d.pending) return
        tab = OutboxTab.REVIEW
        if (tag?.matches(d) == false) tag = null
        selection = d.personKey
    }

    fun loadRecent(d: Draft) {
        if (!d.pending || !d.canSend) return
        viewModelScope.launch {
            runCatching { OutboxClient.preview(app, d.id) }.onSuccess { recent[d.id] = it }
        }
    }

    // Editing: always saved, a second after typing stops.

    fun edit(d: Draft, value: String) {
        texts[d.id] = value
        unsaved[d.id] = value
        saveJobs.remove(d.id)?.cancel()
        saveJobs[d.id] = viewModelScope.launch {
            delay(1_000)
            saveNow(d.id)
        }
    }

    /** Saves what is still waiting, at once. Runs on the app's scope so leaving the screen doesn't cancel it. */
    fun flushSaves() {
        for (id in unsaved.keys.toList()) {
            saveJobs.remove(id)?.cancel()
            saveNow(id)
        }
    }

    private fun saveNow(id: String) {
        val text = unsaved.remove(id) ?: return
        saveJobs.remove(id)
        app.scope.launch {
            val reply = runCatching { OutboxClient.act(app, JSONObject().put("id", id).put("action", "save").put("text", text)) }
            withContext(Dispatchers.Main) {
                val r = reply.getOrNull()
                when {
                    r != null && r.ok -> replaceItem(r.json)
                    r != null -> show("Not saved: ${r.error}")
                    else -> show("Not saved: ${reply.exceptionOrNull()?.message}")
                }
            }
        }
    }

    /** An action replaces whatever save was still waiting for this draft. */
    private fun dropSave(id: String) {
        saveJobs.remove(id)?.cancel()
        unsaved.remove(id)
    }

    private fun replaceItem(json: JSONObject): Draft? {
        val item = json.optJSONObject("item")?.let(OutboxState::draft) ?: return null
        state = state?.let { s -> s.copy(items = s.items.map { if (it.id == item.id) item else it }) }
        return item
    }

    // Actions

    /**
     * Only after the phone's lock screen check. Saves the editor text, checks the Mac kept exactly
     * that, then sends it with the hash of what was saved, so nothing unsaved ever goes out.
     */
    fun send(d: Draft, force: Boolean = false) {
        if (busy) return
        warning = null
        viewModelScope.launch {
            busy = true
            try {
                sendNow(d, force)
            } catch (e: OutboxProblem) {
                show("Not sent: ${e.message}")
            } finally {
                busy = false
            }
        }
    }

    private suspend fun sendNow(d: Draft, force: Boolean) {
        generation++
        dropSave(d.id)
        val text = text(d)
        if (text.isBlank()) return show("Not sent: there's no text.")
        val saved = OutboxClient.act(app, JSONObject().put("id", d.id).put("action", "save").put("text", text))
        if (!saved.ok) return show("Not sent: ${saved.error}")
        val item = replaceItem(saved.json)
        val final = savedForSend(item, text)
            ?: return show("Not sent: the Mac saved different text. Check it, then send again.")
        val body = JSONObject().put("id", d.id).put("action", "send").put("sha", sha256Hex(final))
        if (force) body.put("force", true)
        val r = OutboxClient.act(app, body)
        when {
            r.ok -> {
                ModuleLog.log(app, OutboxClient.MODULE, "send ok")
                texts.remove(d.id)
                show("Sent to ${d.who}.")
                refresh()
            }
            r.code == 409 -> {
                ModuleLog.log(app, OutboxClient.MODULE, "http 409")
                warning = d.id to r.json.optString("warning").ifBlank { "Check before sending." }
            }
            else -> {
                ModuleLog.log(app, OutboxClient.MODULE, "http ${r.code}")
                show("Not sent: ${r.error}")
                refresh()
            }
        }
    }

    /** Copies the text marked sensitive, so the keyboard's clipboard history doesn't show it, then saves it. */
    fun copy(d: Draft) {
        val text = text(d)
        val clip = ClipData.newPlainText("Draft", text)
        clip.description.extras = PersistableBundle().apply {
            putBoolean(if (Build.VERSION.SDK_INT >= 33) ClipDescription.EXTRA_IS_SENSITIVE else "android.content.extra.IS_SENSITIVE", true)
        }
        app.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
        unsaved[d.id] = text
        saveNow(d.id)
        show("Copied. Send it, then press Mark sent.")
    }

    fun markSent(d: Draft) = act(d, "sent", "Saved as sent.", withText = true)

    fun dismiss(d: Draft) = act(d, "dismiss", "Dropped ${d.who} · ${d.channelName}.") {
        undoDrop = d
        show("Dropped ${d.who} · ${d.channelName}.")
    }

    fun restore(d: Draft) {
        undoDrop = null
        act(d, "restore", "Back in To review.")
    }

    fun undo(d: Draft) = act(d, "undo", "Back to before.") { r ->
        r.json.optString("summary").takeIf { it.isNotBlank() }?.let { show(it) }
        follow(d.id)
    }

    private fun act(d: Draft, action: String, done: String, withText: Boolean = false, after: (HubReply) -> Unit = {}) {
        if (busy) return
        viewModelScope.launch {
            busy = true
            try {
                generation++
                dropSave(d.id)
                val body = JSONObject().put("id", d.id).put("action", action)
                if (withText) body.put("text", text(d))
                val r = OutboxClient.act(app, body)
                if (r.ok) {
                    texts.remove(d.id)
                    show(done)
                    refresh()
                    after(r)
                } else {
                    ModuleLog.log(app, OutboxClient.MODULE, "$action: http ${r.code}")
                    show("Not done: ${r.error}")
                    refresh()
                }
            } catch (e: OutboxProblem) {
                show("Not done: ${e.message}")
            } finally {
                busy = false
            }
        }
    }

    /** He tells the AI what to change. It rewrites the draft on the Mac; nothing is sent. */
    fun redo(d: Draft) {
        val say = asks[d.id].orEmpty().trim()
        if (say.isEmpty()) return
        start(d, JSONObject().put("action", "redo").put("say", say.take(1500)).put("text", text(d)).put("remember", remember[d.id] == true))
    }

    /** Is this still needed? The Mac reads what happened since; it changes and sends nothing. */
    fun check(d: Draft) = start(d, JSONObject().put("action", "check"))

    private fun start(d: Draft, body: JSONObject) {
        if (busy || working != null) return
        viewModelScope.launch {
            busy = true
            startProblems.remove(d.id)
            try {
                generation++
                dropSave(d.id)
                val r = OutboxClient.act(app, body.put("id", d.id))
                if (r.ok) {
                    working = d.id
                    refresh()
                } else {
                    ModuleLog.log(app, OutboxClient.MODULE, "${body.optString("action")}: http ${r.code}")
                    startProblems[d.id] = r.error
                }
            } catch (e: OutboxProblem) {
                startProblems[d.id] = e.message.orEmpty()
            } finally {
                busy = false
            }
        }
    }

    // Notices

    fun show(text: String) {
        notice = text
        noticeJob?.cancel()
        noticeJob = viewModelScope.launch {
            delay(if (undoDrop != null) 15_000 else 8_000)
            notice = null
            undoDrop = null
        }
    }

    private fun clearNotice() {
        noticeJob?.cancel()
        notice = null
        undoDrop = null
    }

    override fun onCleared() {
        flushSaves()
        super.onCleared()
    }

    companion object {
        fun factory(app: PactApp) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = OutboxViewModel(app) as T
        }
    }
}
