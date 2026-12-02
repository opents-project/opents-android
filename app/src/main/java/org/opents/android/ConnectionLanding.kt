package org.opents.android

import androidx.activity.compose.BackHandler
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
    formTitle: Int,
    tabs: @Composable () -> Unit,
    newConnection: () -> Unit,
    editFailedConnection: () -> Unit,
    newTab: () -> Unit,
    manageBookmarks: () -> Unit,
    testMicrophone: () -> Unit,
    tools: List<Pair<Int, () -> Unit>>,
    edit: (Bookmark) -> Unit,
    form: @Composable ColumnScope.() -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val editing = model.showConnectionForm
    BackHandler(enabled = editing) { model.showConnectionForm = false }
    Box(Modifier.fillMaxSize()) {
        val wide = split != null
        val hasBookmarks = model.bookmarkLibrary.root.isNotEmpty()
        val colors = MaterialTheme.colorScheme
        Column(Modifier.fillMaxSize().background(colors.surfaceContainerLow)) {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.surfaceContainerLow),
                title = { Text(stringResource(R.string.home_connections)) },
                actions = {
                    if (!wide && hasBookmarks) IconButton(onClick = newConnection) {
                        HomeIcon(R.drawable.ic_home_add, stringResource(R.string.new_connection))
                    }
                    Box {
                        IconButton(onClick = { menu = true }) {
                            HomeIcon(R.drawable.ic_home_more, stringResource(R.string.home_more))
                        }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.manage_bookmarks)) },
                                onClick = { menu = false; manageBookmarks() })
                            tools.forEach { (label, open) ->
                                DropdownMenuItem(text = { Text(stringResource(label)) }, onClick = { menu = false; open() })
                            }
                            HorizontalDivider()
                            DropdownMenuItem(text = { Text(stringResource(R.string.home_new_tab)) },
                                onClick = { menu = false; newTab() })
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
                HomeList(testMicrophone = testMicrophone) {
                    if (hasBookmarks) bookmarkRows(model, edit) else item { EmptyConnections(newConnection) }
                }
            } else {
                Row(Modifier.fillMaxSize()) {
                    Column(Modifier.width(split.sidebarWidth)) {
                        tabs()
                        Row(
                            Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                stringResource(R.string.home_connections),
                                Modifier.weight(1f),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            IconButton(onClick = newConnection) {
                                HomeIcon(R.drawable.ic_home_add, stringResource(R.string.new_connection))
                            }
                        }
                        HomeList {
                            if (!hasBookmarks) item {
                                Text(
                                    stringResource(R.string.empty_bookmarks),
                                    Modifier.padding(horizontal = 8.dp, vertical = 12.dp),
                                    color = colors.onSurfaceVariant,
                                )
                            }
                            if (hasBookmarks) bookmarkRows(model, edit)
                        }
                    }
                    ConnectionSplitHandle(split)
                    Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                        val failure = model.connectionFailure
                        if (failure != null) {
                            Column(Modifier.widthIn(max = 420.dp).verticalScroll(rememberScrollState()).padding(24.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text(stringResource(failure.title), style = MaterialTheme.typography.headlineSmall)
                                FailureDescription(model.connectingAddress, failure, model.connectionFailureCode)
                                if (failure.canRetry) {
                                    Button(onClick = model::retryConnection) { Text(stringResource(R.string.connection_retry)) }
                                    TextButton(onClick = editFailedConnection) { Text(stringResource(R.string.connection_edit)) }
                                } else Button(onClick = editFailedConnection) { Text(stringResource(R.string.connection_edit)) }
                                TextButton(onClick = model::cancelConnectionFailure) { Text(stringResource(R.string.cancel)) }
                            }
                        } else if (editing) {
                            Column(Modifier.widthIn(max = 500.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                                .padding(horizontal = 24.dp, vertical = 16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text(stringResource(formTitle), style = MaterialTheme.typography.headlineMedium)
                                form()
                            }
                        } else {
                            HomeList(testMicrophone = testMicrophone) {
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
                    Text(stringResource(formTitle), style = MaterialTheme.typography.headlineSmall)
                    model.error?.let { Text(it, color = colors.error, style = MaterialTheme.typography.bodyMedium) }
                    form()
                }
            }
        }
        if (!wide) model.connectionFailure?.let { failure ->
            AlertDialog(
                onDismissRequest = model::cancelConnectionFailure,
                title = { Text(stringResource(failure.title)) },
                text = { FailureDescription(model.connectingAddress, failure, model.connectionFailureCode) },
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
private fun HomeList(
    testMicrophone: (() -> Unit)? = null,
    content: LazyListScope.() -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        content()
        if (testMicrophone != null) item {
            ListItem(
                headlineContent = { Text(stringResource(R.string.microphone_test)) },
                leadingContent = { HomeIcon(R.drawable.ic_tree_mic) },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
                modifier = Modifier.padding(top = 12.dp).clip(MaterialTheme.shapes.large).clickable(onClick = testMicrophone),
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

private fun LazyListScope.bookmarkRows(model: ConnectionModel, edit: (Bookmark) -> Unit) {
    item { Text(stringResource(R.string.bookmarks), Modifier.padding(horizontal = 8.dp, vertical = 12.dp),
        style = MaterialTheme.typography.titleMedium) }
    model.bookmarkLibrary.root.forEach { row ->
        when (row) {
            is BookmarkRow.Server -> item(row.key) { ConnectBookmark(model, row.bookmark, edit) }
            is BookmarkRow.Folder -> {
                val open = row.name !in model.bookmarkLibrary.collapsedFolders
                item(row.key) {
                    BookmarkFolderRow(row.name, open, { model.updateBookmarks { it.toggleFolder(row.name) } })
                }
                if (open) {
                    val members = model.bookmarkLibrary.members(row.name)
                    if (members.isEmpty()) item("empty:${row.name}") { EmptyBookmarkFolder() }
                    items(members, key = { it.id }) { ConnectBookmark(model, it, edit, nested = true) }
                }
            }
        }
    }
}

@Composable
private fun ConnectBookmark(model: ConnectionModel, bookmark: Bookmark, edit: (Bookmark) -> Unit, nested: Boolean = false) {
    ListItem(
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
        modifier = Modifier.padding(start = if (nested) 20.dp else 0.dp).clip(MaterialTheme.shapes.large).clickable {
            model.login = bookmark.login
            val nickname = parseServerInvite(bookmark.login.address)?.login?.nickname
            if (bookmark.login.nickname.isBlank() && nickname.isNullOrBlank()) edit(bookmark)
            else model.connect()
        },
        headlineContent = { Text(bookmark.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(bookmark.login.address.substringBefore('?'), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingContent = {
            Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.secondaryContainer) {
                Box(Modifier.size(42.dp), contentAlignment = Alignment.Center) { HomeIcon(R.drawable.ic_home_server) }
            }
        },
    )
}


@Composable
private fun FailureDescription(address: String, failure: ConnectionFailure, serverCode: String?) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (address.isNotBlank()) Text(address, style = MaterialTheme.typography.titleSmall)
        Text(stringResource(failure.advice))
        if (serverCode != null) Text(stringResource(R.string.connection_server_code, serverCode))
    }
}
