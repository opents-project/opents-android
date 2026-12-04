package org.opents.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun HomeIcon(icon: Int, description: String? = null) {
    Icon(painterResource(icon), description)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ConnectionLanding(
    model: ConnectionModel,
    split: ConnectionSplit?,
    tabs: @Composable () -> Unit,
    compactTitle: (@Composable () -> Unit)?,
    multipleConnections: Boolean,
    newConnection: () -> Unit,
    editFailedConnection: () -> Unit,
    manageBookmarks: () -> Unit,
    openAudioSettings: () -> Unit,
    settings: () -> Unit,
    identities: () -> Unit,
    contacts: () -> Unit,
    diagnostics: () -> Unit,
    connectBookmark: (Bookmark) -> Unit,
    form: @Composable ColumnScope.() -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val editing = model.showConnectionForm
    BackHandler(enabled = editing) { model.showConnectionForm = false }
    Box(Modifier.fillMaxSize()) {
        val wide = split != null
        val choices = model.bookmarkLibrary.connectionChoices()
        val hasBookmarks = choices.root.isNotEmpty()
        val colors = MaterialTheme.colorScheme
        Column(Modifier.fillMaxSize().background(colors.surfaceContainerLow)) {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.surfaceContainerLow),
                title = compactTitle ?: { Text(stringResource(R.string.home_connections)) },
                actions = {
                    if (wide || (compactTitle == null && hasBookmarks)) {
                        IconButton(onClick = newConnection) {
                            HomeIcon(R.drawable.ic_home_add, stringResource(R.string.new_connection))
                        }
                    }
                    Box {
                        IconButton(onClick = { menu = true }) {
                            HomeIcon(R.drawable.ic_home_more, stringResource(R.string.home_more))
                        }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            LandingMenuItem(R.string.app_settings, R.drawable.ic_menu_settings) { menu = false; settings() }
                            LandingMenuItem(R.string.home_bookmark_management, R.drawable.ic_menu_bookmark) { menu = false; manageBookmarks() }
                            LandingMenuItem(R.string.home_identity_management, R.drawable.ic_menu_key) { menu = false; identities() }
                            LandingMenuItem(R.string.home_local_contacts, R.drawable.ic_menu_contacts) { menu = false; contacts() }
                            LandingMenuItem(R.string.client_diagnostics, R.drawable.ic_menu_diagnostics) { menu = false; diagnostics() }
                        }
                    }
                },
            )
            model.error?.takeUnless { editing && !wide }?.let { error ->
                Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp).fillMaxWidth()) {
                    Text(error, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (split == null) {
                val failure = model.connectionFailure
                if (multipleConnections && failure != null) {
                    ConnectionFailureContent(model, failure, editFailedConnection)
                } else HomeList(openAudioSettings = openAudioSettings) {
                    if (hasBookmarks) bookmarkRows(model, choices, connectBookmark) else item { EmptyConnections(newConnection) }
                }
            } else {
                Row(Modifier.fillMaxSize()) {
                    Column(Modifier.width(split.sidebarWidth)) {
                        if (multipleConnections) {
                            Column(Modifier.fillMaxWidth().heightIn(max = 200.dp)
                                .verticalScroll(rememberScrollState())) { tabs() }
                        }
                        HomeList {
                            if (!hasBookmarks) item {
                                Text(
                                    stringResource(R.string.empty_bookmarks),
                                    Modifier.padding(horizontal = 8.dp, vertical = 12.dp),
                                    color = colors.onSurfaceVariant,
                                )
                            }
                            if (hasBookmarks) bookmarkRows(model, choices, connectBookmark)
                        }
                    }
                    ConnectionSplitHandle(split)
                    Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                        val failure = model.connectionFailure
                        if (failure != null) {
                            ConnectionFailureContent(model, failure, editFailedConnection)
                        } else if (editing) {
                            Column(Modifier.widthIn(max = 500.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                                .padding(horizontal = 24.dp, vertical = 16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text(stringResource(R.string.new_connection), style = MaterialTheme.typography.headlineMedium)
                                form()
                            }
                        } else {
                            HomeList(openAudioSettings = openAudioSettings) {
                                item { EmptyConnections(newConnection) }
                            }
                        }
                    }
                }
            }
        }
        if (editing && !wide) {
            ModalBottomSheet(
                onDismissRequest = { model.showConnectionForm = false },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                containerColor = colors.surface,
            ) {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.new_connection), style = MaterialTheme.typography.headlineSmall)
                    model.error?.let { Text(it, color = colors.error, style = MaterialTheme.typography.bodyMedium) }
                    form()
                }
            }
        }
        if (!wide && !multipleConnections) model.connectionFailure?.let { failure ->
            AlertDialog(
                onDismissRequest = model::cancelConnectionFailure,
                title = { Text(stringResource(failure.title)) },
                text = { FailureDescription(model.connectingAddress, failure, model.connectionFailureCode, model.connectionFailureMessage) },
                confirmButton = {
                    if (failure.canRetry) {
                        Button(onClick = model::retryConnection) { Text(stringResource(R.string.connection_retry)) }
                    } else Button(onClick = editFailedConnection) { Text(stringResource(R.string.connection_edit)) }
                },
                dismissButton = {
                    TextButton(onClick = model::cancelConnectionFailure) { Text(stringResource(R.string.cancel)) }
                    if (failure.canRetry) TextButton(onClick = editFailedConnection) { Text(stringResource(R.string.connection_edit)) }
                },
            )
        }
    }
}

@Composable
internal fun ConnectionFailureContent(
    model: ConnectionModel,
    failure: ConnectionFailure,
    edit: () -> Unit,
    cancel: () -> Unit = model::cancelConnectionFailure,
) {
    Column(Modifier.widthIn(max = 420.dp).verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(failure.title), style = MaterialTheme.typography.headlineSmall)
        FailureDescription(model.connectingAddress, failure, model.connectionFailureCode, model.connectionFailureMessage)
        if (failure.canRetry) {
            Button(onClick = model::retryConnection) { Text(stringResource(R.string.connection_retry)) }
            TextButton(onClick = edit) { Text(stringResource(R.string.connection_edit)) }
        } else Button(onClick = edit) { Text(stringResource(R.string.connection_edit)) }
        TextButton(onClick = cancel) { Text(stringResource(R.string.cancel)) }
    }
}

@Composable
private fun HomeList(
    openAudioSettings: (() -> Unit)? = null,
    content: LazyListScope.() -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        content()
        if (openAudioSettings != null) item {
            ListItem(
                headlineContent = { Text(stringResource(R.string.audio_settings)) },
                leadingContent = { HomeIcon(R.drawable.ic_voice_settings) },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
                modifier = Modifier.padding(top = 12.dp).clip(MaterialTheme.shapes.large).clickable(onClick = openAudioSettings),
            )
        }
    }
}

@Composable
private fun EmptyConnections(newConnection: () -> Unit) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 420.dp).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.secondaryContainer) {
                Box(Modifier.size(72.dp), contentAlignment = Alignment.Center) {
                    Icon(painterResource(R.drawable.ic_home_server), null, Modifier.size(36.dp))
                }
            }
            Spacer(Modifier.height(16.dp))
            Text(
                stringResource(R.string.home_empty),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.headlineSmall,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.home_empty_hint),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(20.dp))
            Button(onClick = newConnection, modifier = Modifier.heightIn(min = 48.dp)) {
                HomeIcon(R.drawable.ic_home_add)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.new_connection))
            }
        }
    }
}

private fun LazyListScope.bookmarkRows(
    model: ConnectionModel, library: BookmarkLibrary, connect: (Bookmark) -> Unit,
) {
    item { Text(stringResource(R.string.bookmarks), Modifier.padding(horizontal = 8.dp, vertical = 12.dp),
        style = MaterialTheme.typography.titleMedium) }
    library.root.forEach { row ->
        when (row) {
            is BookmarkRow.Server -> item(row.key) { ConnectBookmark(model, row.bookmark, connect) }
            is BookmarkRow.Folder -> {
                item(row.key) { BookmarkGroupHeader(row.name) }
                items(library.members(row.name), key = { it.id }) { ConnectBookmark(model, it, connect) }
            }
        }
    }
}

@Composable
private fun ConnectBookmark(
    model: ConnectionModel, bookmark: Bookmark, connect: (Bookmark) -> Unit,
) {
    var menu by remember(bookmark.id) { mutableStateOf(false) }
    var editing by remember(bookmark.id) { mutableStateOf<Bookmark?>(null) }
    var removing by remember(bookmark.id) { mutableStateOf(false) }
    Box {
        ListItem(
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
            modifier = Modifier.clip(MaterialTheme.shapes.large).combinedClickable(
                onClick = { connect(bookmark) },
                onLongClick = { menu = true },
            ),
            headlineContent = { Text(bookmark.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            supportingContent = { Text(bookmark.login.address.substringBefore('?'), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingContent = {
                Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.secondaryContainer) {
                    Box(Modifier.size(42.dp), contentAlignment = Alignment.Center) { HomeIcon(R.drawable.ic_home_server) }
                }
            },
        )
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            LandingMenuItem(R.string.edit_bookmark, R.drawable.ic_mail_compose) {
                menu = false
                editing = bookmark
            }
            LandingMenuItem(R.string.bookmark_copy, R.drawable.ic_bookmark_copy) {
                menu = false
                model.duplicateBookmark(bookmark.id)
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.home_delete_bookmark), color = MaterialTheme.colorScheme.error) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_mail_delete), null, tint = MaterialTheme.colorScheme.error) },
                onClick = { menu = false; removing = true },
            )
        }
    }
    editing?.let { original ->
        BookmarkEditor(model, original, close = { editing = null }) { edited ->
            model.updateBookmarks { it.editBookmark(original, edited) }
            editing = null
        }
    }
    if (removing) {
        AlertDialog(
            onDismissRequest = { removing = false },
            title = { Text(stringResource(R.string.home_remove_bookmark)) },
            text = { Text(bookmark.name) },
            confirmButton = {
                TextButton(onClick = {
                    removing = false
                    model.updateBookmarks { it.removeBookmark(bookmark.id) }
                }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { removing = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}


@Composable
private fun LandingMenuItem(label: Int, icon: Int, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(stringResource(label)) },
        leadingIcon = { HomeIcon(icon) },
        onClick = onClick,
    )
}

@Composable
private fun FailureDescription(address: String, failure: ConnectionFailure, serverCode: String?, message: String?) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (address.isNotBlank()) Text(address, style = MaterialTheme.typography.titleSmall)
        Text(stringResource(failure.advice))
        if (message != null) Text(message, Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState()))
        if (serverCode != null) Text(stringResource(R.string.connection_server_code, serverCode))
    }
}
