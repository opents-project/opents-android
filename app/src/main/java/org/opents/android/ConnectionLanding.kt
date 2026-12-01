package org.opents.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
    formTitle: Int,
    tabs: @Composable () -> Unit,
    newConnection: () -> Unit,
    editFailedConnection: () -> Unit,
    newTab: () -> Unit,
    tools: List<Pair<Int, () -> Unit>>,
    edit: (Bookmark) -> Unit,
    form: @Composable ColumnScope.() -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val editing = model.showConnectionForm
    BackHandler(enabled = editing) { model.showConnectionForm = false }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 740.dp
        val colors = MaterialTheme.colorScheme
        Column(Modifier.fillMaxSize().background(colors.surfaceContainerLow)) {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.surfaceContainerLow),
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Image(painterResource(R.drawable.opents_mark), null, Modifier.size(32.dp).clip(RoundedCornerShape(9.dp)))
                        Text(stringResource(R.string.home_connections), style = MaterialTheme.typography.headlineSmall)
                    }
                },
                actions = {
                    if (!wide && model.bookmarks.isNotEmpty()) IconButton(onClick = newConnection) {
                        HomeIcon(R.drawable.ic_home_add, stringResource(R.string.new_connection))
                    }
                    Box {
                        IconButton(onClick = { menu = true }) {
                            HomeIcon(R.drawable.ic_home_more, stringResource(R.string.home_more))
                        }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.home_new_tab)) },
                                onClick = { menu = false; newTab() })
                            HorizontalDivider()
                            tools.forEach { (label, open) ->
                                DropdownMenuItem(text = { Text(stringResource(label)) }, onClick = { menu = false; open() })
                            }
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
            Row(Modifier.fillMaxSize()) {
                if (wide || model.bookmarks.isNotEmpty()) {
                    Column(if (wide) Modifier.fillMaxWidth(0.37f) else Modifier.fillMaxWidth()) {
                        if (wide) tabs()
                        Text(stringResource(R.string.bookmarks), Modifier.padding(start = 24.dp, top = 18.dp, bottom = 12.dp),
                            style = MaterialTheme.typography.titleMedium)
                        if (model.bookmarks.isEmpty()) Text(stringResource(R.string.empty_bookmarks),
                            Modifier.padding(horizontal = 24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        BookmarkList(model, edit)
                    }
                    if (wide) VerticalDivider()
                }
                if (wide || model.bookmarks.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        val failure = model.connectionFailure
                        if (wide && failure != null) {
                            Column(Modifier.widthIn(max = 420.dp).verticalScroll(rememberScrollState()).padding(24.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text(stringResource(failure.title), style = MaterialTheme.typography.headlineSmall)
                                FailureDescription(model.connectingAddress, failure)
                                if (failure.canRetry) Button(onClick = model::retryConnection) { Text(stringResource(R.string.connection_retry)) }
                                TextButton(onClick = editFailedConnection) { Text(stringResource(R.string.connection_edit)) }
                                TextButton(onClick = model::cancelConnectionFailure) { Text(stringResource(R.string.cancel)) }
                            }
                        } else if (wide && editing) {
                            Column(Modifier.widthIn(max = 500.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                                .padding(horizontal = 24.dp, vertical = 16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text(stringResource(formTitle), style = MaterialTheme.typography.headlineMedium)
                                form()
                            }
                        } else {
                            Column(Modifier.widthIn(max = 420.dp).verticalScroll(rememberScrollState()).padding(32.dp),
                                horizontalAlignment = Alignment.CenterHorizontally) {
                                Surface(shape = MaterialTheme.shapes.extraLarge, color = colors.secondaryContainer) {
                                    Box(Modifier.size(72.dp), contentAlignment = Alignment.Center) {
                                        Icon(painterResource(R.drawable.ic_home_server), null, Modifier.size(36.dp))
                                    }
                                }
                                Spacer(Modifier.height(22.dp))
                                Text(stringResource(if (model.bookmarks.isEmpty()) R.string.home_empty else R.string.connect_to_server),
                                    textAlign = TextAlign.Center, style = MaterialTheme.typography.headlineSmall)
                                Spacer(Modifier.height(8.dp))
                                Text(stringResource(R.string.home_empty_hint), textAlign = TextAlign.Center,
                                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Spacer(Modifier.height(24.dp))
                                Button(onClick = newConnection, modifier = Modifier.heightIn(min = 48.dp)) {
                                    HomeIcon(R.drawable.ic_home_add)
                                    Spacer(Modifier.width(8.dp))
                                    Text(stringResource(R.string.new_connection))
                                }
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
                text = { FailureDescription(model.connectingAddress, failure) },
                confirmButton = {
                    if (failure.canRetry) {
                        Button(onClick = model::retryConnection) { Text(stringResource(R.string.connection_retry)) }
                    }
                },
                dismissButton = {
                    TextButton(onClick = model::cancelConnectionFailure) { Text(stringResource(R.string.cancel)) }
                    TextButton(onClick = editFailedConnection) { Text(stringResource(R.string.connection_edit)) }
                },
            )
        }
    }
}

@Composable
private fun BookmarkList(model: ConnectionModel, edit: (Bookmark) -> Unit) {
    var removal by remember { mutableStateOf<Bookmark?>(null) }
    LazyColumn(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        model.bookmarks.groupBy { it.folder }.toSortedMap().forEach { (folder, entries) ->
            if (folder.isNotEmpty()) item {
                Text(folder, Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(entries) { bookmark ->
                var menu by remember(bookmark) { mutableStateOf(false) }
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
                    modifier = Modifier.clip(MaterialTheme.shapes.large).clickable {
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
                    trailingContent = {
                        Box {
                            IconButton(onClick = { menu = true }) {
                                HomeIcon(R.drawable.ic_home_more, stringResource(R.string.home_bookmark_options))
                            }
                            DropdownMenu(menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(text = { Text(stringResource(R.string.edit_bookmark)) },
                                    onClick = { menu = false; edit(bookmark) })
                                DropdownMenuItem(text = { Text(stringResource(R.string.remove)) },
                                    onClick = { menu = false; removal = bookmark })
                            }
                        }
                    },
                )
            }
        }
    }
    removal?.let { bookmark ->
        AlertDialog(onDismissRequest = { removal = null }, title = { Text(stringResource(R.string.home_remove_bookmark)) },
            text = { Text(bookmark.name) }, confirmButton = {
                TextButton(onClick = { model.saveBookmarks(model.bookmarks.toMutableList().apply { remove(bookmark) }); removal = null }) {
                    Text(stringResource(R.string.remove))
                }
            }, dismissButton = { TextButton(onClick = { removal = null }) { Text(stringResource(R.string.cancel)) } })
    }
}


@Composable
private fun FailureDescription(address: String, failure: ConnectionFailure) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (address.isNotBlank()) Text(address, style = MaterialTheme.typography.titleSmall)
        Text(stringResource(failure.advice))
    }
}
