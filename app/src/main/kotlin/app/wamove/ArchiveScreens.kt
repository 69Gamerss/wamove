package app.wamove

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import app.wamove.core.Chat
import app.wamove.core.ChatMessage
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private val DAY: DateTimeFormatter get() = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
private val TIME: DateTimeFormatter get() = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)

@Composable
fun SharedDialog(shared: Shared, onAnswer: (Boolean) -> Unit) {
    val more = shared.files.size - shared.names.size
    Ask(
        stringResource(R.string.shared_title),
        shared.names.joinToString("\n") + (if (more > 0) "\n+$more" else "") + "\n\n" + stringResource(R.string.shared_body),
        stringResource(R.string.add), stringResource(R.string.cancel), { onAnswer(true) }, { onAnswer(false) },
    )
}

@Composable
fun ArchiveScreen(state: Archive, onAdd: () -> Unit, onOpen: (String) -> Unit, onSearch: (String) -> Unit, onBack: () -> Unit) {
    Frame(
        stringResource(R.string.archive), onBack,
        bottom = { MainButton(stringResource(if (state.adding) R.string.adding else R.string.add_exports), enabled = !state.adding, onClick = onAdd) },
    ) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp)) {
            item {
                Body(stringResource(R.string.archive_label))
                Gap()
                if (state.loading || state.adding) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
                if (state.added > 0) DoneLine(stringResource(R.string.added, state.added))
                if (state.full) Problem(stringResource(R.string.archive_full))
                else if (state.refused > 0) Problem(stringResource(R.string.added_not, state.refused))
            }
            if (!state.loading && state.chats.isEmpty()) {
                item {
                    Section(stringResource(R.string.archive_empty))
                    Body(stringResource(R.string.archive_how))
                }
                return@LazyColumn
            }
            if (state.chats.isNotEmpty()) item { SearchField(R.string.search_all, state.query, onSearch) }
            val matches = state.matches
            if (matches == null) {
                items(state.chats, key = { it.name }) { ChatLine(it, onOpen) }
                if (state.chats.isNotEmpty()) item {
                    Gap(20)
                    Body(stringResource(R.string.archive_how))
                }
            } else {
                matchNote(matches)
                items(matches) { match ->
                    Surface({ onOpen(match.chat) }, Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(vertical = 10.dp)) {
                            Text("${match.chat}, ${DAY.format(match.message.time)}", style = MaterialTheme.typography.titleSmall)
                            MessageText(match.message, selectable = false)
                        }
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.matchNote(matches: List<Match>) {
    if (matches.isEmpty()) item { Body(stringResource(R.string.search_nothing)) }
    if (matches.size == Archive.LIMIT) item { Body(stringResource(R.string.search_limit, Archive.LIMIT)) }
}

@Composable
private fun SearchField(label: Int, query: String, onSearch: (String) -> Unit) =
    OutlinedTextField(query, onSearch, Modifier.fillMaxWidth().padding(vertical = 12.dp), label = { Text(stringResource(label)) }, singleLine = true)

@Composable
private fun ChatLine(chat: Chat, onOpen: (String) -> Unit) {
    Surface({ onOpen(chat.name) }, Modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 14.dp)) {
            Text(chat.name, style = MaterialTheme.typography.titleMedium.content())
            val last = chat.messages.lastOrNull()?.time
            if (last != null) {
                Text(
                    stringResource(R.string.messages_count, chat.messages.size, DAY.format(last)),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    HorizontalDivider()
}

/** Chat text follows its own language, not the language of the app. */
private fun TextStyle.content() = copy(textDirection = TextDirection.Content)

private sealed interface Row_ {
    data class Day(val date: LocalDate) : Row_
    data class Message(val message: ChatMessage) : Row_
}

@Composable
fun ChatScreen(chat: Chat, state: Archive, onSearch: (String) -> Unit, onRename: (String) -> Unit, onDelete: () -> Unit, onBack: () -> Unit) {
    var renaming by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    val rows = remember(chat) {
        buildList {
            var day: LocalDate? = null
            for (message in chat.messages) {
                val date = message.time.toLocalDate()
                if (date != day) add(Row_.Day(date))
                day = date
                add(Row_.Message(message))
            }
        }
    }
    // Newest at the end, as people know it.
    val list = rememberLazyListState(rows.size + 1)
    Frame(chat.name, onBack) {
        LazyColumn(Modifier.fillMaxSize(), if (state.matches == null) list else rememberLazyListState(), PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp)) {
            item {
                Body(stringResource(R.string.archive_label))
                if (chat.orderGuessed) Problem(stringResource(R.string.dates_guessed), Modifier.padding(top = 8.dp))
                Row(Modifier.padding(top = 4.dp)) {
                    TextButton({ renaming = true }) { Text(stringResource(R.string.rename)) }
                    TextButton({ deleting = true }) { Text(stringResource(R.string.delete)) }
                }
            }
            stickyHeader { Surface(Modifier.fillMaxWidth()) { SearchField(R.string.search_chat, state.query, onSearch) } }
            val matches = state.matches
            if (matches == null) {
                items(rows) { row ->
                    when (row) {
                        is Row_.Day -> Text(
                            DAY.format(row.date), Modifier.padding(top = 20.dp, bottom = 4.dp).semantics { heading() },
                            style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                        )
                        is Row_.Message -> MessageText(row.message, selectable = true)
                    }
                }
            } else {
                matchNote(matches)
                items(matches) { match ->
                    Text(DAY.format(match.message.time), Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                    MessageText(match.message, selectable = true)
                }
            }
        }
    }
    if (renaming) RenameDialog(chat.name, { renaming = false; onRename(it) }, { renaming = false })
    if (deleting) {
        Ask(
            stringResource(R.string.delete_title), stringResource(R.string.delete_body), stringResource(R.string.delete), stringResource(R.string.cancel),
            { deleting = false; onDelete() }, { deleting = false },
        )
    }
}

@Composable
private fun MessageText(message: ChatMessage, selectable: Boolean) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        val time = TIME.format(message.time)
        Text(
            message.sender?.let { "$it, $time" } ?: time, Modifier.fillMaxWidth(),
            style = MaterialTheme.typography.bodyMedium.content(), fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val text = @Composable { Text(message.text, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyLarge.content()) }
        if (selectable) SelectionContainer { text() } else text()
    }
}

@Composable
private fun RenameDialog(current: String, onSave: (String) -> Unit, onCancel: () -> Unit) {
    var name by rememberSaveable { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.rename)) },
        text = {
            Column {
                Text(stringResource(R.string.rename_body))
                Gap()
                OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.chat_name)) }, singleLine = true)
            }
        },
        confirmButton = { TextButton({ onSave(name) }, enabled = name.isNotBlank()) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onCancel) { Text(stringResource(R.string.cancel)) } },
    )
}
