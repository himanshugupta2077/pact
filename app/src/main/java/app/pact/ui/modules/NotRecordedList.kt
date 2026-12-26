package app.pact.ui.modules

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract.CommonDataKinds.Phone
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import app.pact.calls.NotRecorded
import app.pact.ui.theme.pactFieldColors

/** The people and groups whose calls are left alone. */
@Composable
internal fun NotRecordedList() {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    var people by remember { mutableStateOf(NotRecorded.all(context)) }
    var typed by remember { mutableStateOf("") }
    // Android hands over just the contact that was picked, so this needs no contacts permission.
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data?.takeIf { result.resultCode == Activity.RESULT_OK } ?: return@rememberLauncherForActivityResult
        contact(context, uri)?.let { (name, number) -> NotRecorded.add(context, name, listOf(number)) }
        people = NotRecorded.all(context)
    }
    fun add() {
        if (typed.isBlank()) return
        NotRecorded.add(context, typed)
        typed = ""
        people = NotRecorded.all(context)
    }
    for (person in people) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(person.name, style = MaterialTheme.typography.bodyLarge, color = scheme.onSurface, modifier = Modifier.weight(1f))
            TextButton(onClick = {
                NotRecorded.remove(context, person)
                people = NotRecorded.all(context)
            }) { Text("Record again") }
        }
    }
    OutlinedTextField(
        value = typed, onValueChange = { typed = it }, singleLine = true,
        placeholder = { Text("A name, or a WhatsApp group's name") },
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { add() }),
        shape = RoundedCornerShape(14.dp), colors = pactFieldColors(), modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = ::add, enabled = typed.isNotBlank()) { Text("Add this name") }
        TextButton(onClick = { runCatching { pick.launch(Intent(Intent.ACTION_PICK, Phone.CONTENT_URI)) } }) { Text("Pick from contacts") }
    }
}

private fun contact(context: Context, uri: Uri): Pair<String, String>? = runCatching {
    context.contentResolver.query(uri, arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER), null, null, null)?.use {
        if (it.moveToFirst()) Pair(it.getString(0).orEmpty(), it.getString(1).orEmpty()) else null
    }
}.getOrNull()
