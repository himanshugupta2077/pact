package app.pact.macalert

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import app.pact.PactApp
import app.pact.modules.Module

/** Every text message as it arrives. Only the system can send this (BROADCAST_SMS in the manifest). */
class CodeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val app = context.applicationContext as? PactApp ?: return
        if (!app.modules.isOn(Module.CODE_TO_MAC)) return
        // A long text comes in parts, in order.
        val parts = runCatching { Telephony.Sms.Intents.getMessagesFromIntent(intent) }.getOrNull()?.filterNotNull().orEmpty()
        if (parts.isEmpty()) return
        CodeToMac.forward(app, parts.first().displayOriginatingAddress.orEmpty(), parts.joinToString("") { it.displayMessageBody.orEmpty() })
    }
}
