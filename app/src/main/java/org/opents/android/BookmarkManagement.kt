package org.opents.android

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BookmarkManagement(
    model: ConnectionModel,
    close: () -> Unit,
    add: (() -> Unit)? = null,
    edit: ((Bookmark) -> Unit)? = null,
) {
    val library = model.bookmarkLibrary
    val reorder = rememberBookmarkReorderState()
    val source = reorder.source
    val target = reorder.target
    val visibleLibrary = if (source != null && target != null) {
        library.moveBookmarkRow(source, target.position)
    } else library
    val root = visibleLibrary.root
    val listState = rememberLazyListState()
    val move: (String, BookmarkDropDestination) -> Unit = { key, destination ->
        model.updateBookmarks { it.moveBookmarkRow(key, destination) }
    }
    val dragGesture = bookmarkReorderGesture(reorder, listState, visibleLibrary, move)
    fun highlighted(key: String) = key == source || key == target?.highlightKey
    var moving by remember { mutableStateOf<Bookmark?>(null) }
    var renaming by rememberSaveable { mutableStateOf<String?>(null) }
    var folderName by rememberSaveable { mutableStateOf("") }
    var editingFolder by rememberSaveable { mutableStateOf(false) }
    var removing by remember { mutableStateOf<BookmarkRow?>(null) }
    var editor by remember { mutableStateOf<Bookmark?>(null) }
    var isNew by remember { mutableStateOf(false) }
    val openBookmark: (Bookmark) -> Unit = edit ?: { bookmark ->
        isNew = false
        editor = bookmark
    }

    fun folderEditor(name: String?) {
        renaming = name
        folderName = name.orEmpty()
        editingFolder = true
    }

    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(R.string.manage_bookmarks)) },
                    navigationIcon = {
                        IconButton(onClick = close) {
                            HomeIcon(R.drawable.ic_mail_back, stringResource(R.string.bookmarks_back))
                        }
                    },
                )
            },
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = add ?: {
                        isNew = true
                        editor = Bookmark("", model.newLogin())
                    }) { Text(stringResource(R.string.save_new_bookmark)) }
                    TextButton(onClick = { folderEditor(null) }) { Text(stringResource(R.string.bookmark_new_group)) }
                }
                model.error?.let { Text(it, Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.error) }
                LazyColumn(state = listState, modifier = dragGesture,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp)) {
                    if (root.isEmpty()) item {
                        Text(stringResource(R.string.empty_bookmarks), Modifier.padding(12.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    root.forEachIndexed { index, row ->
                        val order = buildList {
                            if (index > 0) add(BookmarkAction(R.string.bookmark_move_up) {
                                model.updateBookmarks { it.moveRoot(row.key, -1) }
                            })
                            if (index < root.lastIndex) add(BookmarkAction(R.string.bookmark_move_down) {
                                model.updateBookmarks { it.moveRoot(row.key, 1) }
                            })
                        }
                        when (row) {
                            is BookmarkRow.Server -> item(row.key) {
                                ManagedBookmark(row.bookmark, Modifier.animateItem(), false, openBookmark, order,
                                    highlighted = highlighted(row.key),
                                    duplicate = { model.duplicateBookmark(row.bookmark.id) },
                                    move = if (library.folders.isNotEmpty()) ({ moving = row.bookmark }) else null,
                                    handle = { BookmarkDragHandle(row.key, reorder) },
                                ) { removing = row }
                            }
                            is BookmarkRow.Folder -> {
                                item(row.key) {
                                    BookmarkGroupHeader(row.name, Modifier.animateItem(), highlighted(row.key)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            BookmarkOptions(
                                                R.string.bookmark_group_options,
                                                order + listOf(
                                                    BookmarkAction(R.string.bookmark_rename_group) { folderEditor(row.name) },
                                                    BookmarkAction(R.string.remove) { removing = row },
                                                ),
                                            )
                                            BookmarkDragHandle(row.key, reorder)
                                        }
                                    }
                                }
                                val members = visibleLibrary.members(row.name)
                                if (members.isEmpty()) {
                                    val emptyKey = "empty:${row.name}"
                                    item(emptyKey) {
                                        EmptyBookmarkGroup(
                                            Modifier.animateItem().bookmarkDropHighlight(highlighted(emptyKey)),
                                        )
                                    }
                                }
                                members.forEachIndexed { memberIndex, member ->
                                    val memberRow = BookmarkRow.Server(member)
                                    item(memberRow.key) {
                                        val memberOrder = buildList {
                                            if (memberIndex > 0) add(BookmarkAction(R.string.bookmark_move_up) {
                                                model.updateBookmarks { it.moveMember(row.name, member.id, -1) }
                                            })
                                            if (memberIndex < members.lastIndex) add(BookmarkAction(R.string.bookmark_move_down) {
                                                model.updateBookmarks { it.moveMember(row.name, member.id, 1) }
                                            })
                                        }
                                        ManagedBookmark(member, Modifier.animateItem(), true, openBookmark, memberOrder,
                                            highlighted = highlighted(memberRow.key),
                                            duplicate = { model.duplicateBookmark(member.id) },
                                            move = { moving = member },
                                            handle = { BookmarkDragHandle(memberRow.key, reorder) },
                                        ) { removing = memberRow }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        editor?.let { original ->
            BookmarkEditor(model, original, close = { editor = null }) { edited ->
                val create = isNew
                model.updateBookmarks { library ->
                    if (create) library.save(edited, null) else library.editBookmark(original, edited)
                }
                editor = null
            }
        }

        if (editingFolder) {
            val trimmed = folderName.trim()
            val duplicate = trimmed != renaming && trimmed in library.folders
            val title = if (renaming == null) R.string.bookmark_new_group else R.string.bookmark_rename_group
            AlertDialog(
                onDismissRequest = { editingFolder = false },
                title = { Text(stringResource(title)) },
                text = {
                    Column {
                        Field(stringResource(R.string.name), folderName) { folderName = it }
                        if (duplicate) Text(stringResource(R.string.bookmark_duplicate_group),
                            color = MaterialTheme.colorScheme.error)
                    }
                },
                confirmButton = {
                    TextButton(enabled = trimmed.isNotEmpty() && !duplicate, onClick = {
                        val previous = renaming
                        model.updateBookmarks { it.saveFolder(previous, trimmed) }
                        editingFolder = false
                    }) { Text(stringResource(R.string.save)) }
                },
                dismissButton = {
                    TextButton(onClick = { editingFolder = false }) { Text(stringResource(R.string.cancel)) }
                },
            )
        }

        moving?.let { bookmark ->
            AlertDialog(
                onDismissRequest = { moving = null },
                title = { Text(stringResource(R.string.bookmark_move_to_group)) },
                text = {
                    LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        val key = BookmarkRow.Server(bookmark).key
                        if (bookmark.folder.isNotBlank()) item {
                            DropdownMenuItem(text = { Text(stringResource(R.string.bookmark_ungrouped)) }, onClick = {
                                move(key, BookmarkDropDestination.RootBefore(null))
                                moving = null
                            })
                        }
                        library.root.filterIsInstance<BookmarkRow.Folder>().forEach { group ->
                            if (group.name != bookmark.folder) item(group.key) {
                                DropdownMenuItem(text = { Text(group.name) }, onClick = {
                                    move(key, BookmarkDropDestination.GroupBefore(group.name, null))
                                    moving = null
                                })
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { moving = null }) { Text(stringResource(R.string.cancel)) }
                },
            )
        }

        removing?.let { row ->
            val isFolder = row is BookmarkRow.Folder
            val title = if (isFolder) R.string.bookmark_remove_group else R.string.home_remove_bookmark
            AlertDialog(
                onDismissRequest = { removing = null },
                title = { Text(stringResource(title)) },
                text = {
                    val message = when (row) {
                        is BookmarkRow.Server -> row.bookmark.name
                        is BookmarkRow.Folder -> stringResource(R.string.bookmark_remove_group_message, row.name)
                    }
                    Text(message)
                },
                confirmButton = {
                    TextButton(onClick = {
                        model.updateBookmarks {
                            when (row) {
                                is BookmarkRow.Server -> it.removeBookmark(row.bookmark.id)
                                is BookmarkRow.Folder -> it.removeFolder(row.name)
                            }
                        }
                        removing = null
                    }) { Text(stringResource(R.string.remove)) }
                },
                dismissButton = {
                    TextButton(onClick = { removing = null }) { Text(stringResource(R.string.cancel)) }
                },
            )
        }
    }
}

@Composable
internal fun BookmarkGroupHeader(
    name: String,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    options: (@Composable () -> Unit)? = null,
) {
    ListItem(
        modifier = modifier,
        colors = bookmarkRowColors(highlighted),
        headlineContent = {
            Text(name, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        trailingContent = options,
    )
}

@Composable
internal fun EmptyBookmarkGroup(modifier: Modifier = Modifier) {
    Text(stringResource(R.string.bookmark_empty_group), modifier.fillMaxWidth()
        .padding(start = 36.dp, top = 8.dp, bottom = 8.dp),
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ManagedBookmark(
    bookmark: Bookmark,
    modifier: Modifier,
    nested: Boolean,
    edit: (Bookmark) -> Unit,
    order: List<BookmarkAction>,
    highlighted: Boolean,
    duplicate: () -> Unit,
    move: (() -> Unit)?,
    handle: @Composable () -> Unit,
    remove: () -> Unit,
) {
    val open = { edit(bookmark) }
    ListItem(
        modifier = modifier.clickable(onClick = open),
        colors = bookmarkRowColors(highlighted),
        headlineContent = { Text(bookmark.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(bookmark.login.address.substringBefore('?'), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingContent = {
            androidx.compose.foundation.layout.Box(Modifier.padding(start = if (nested) 20.dp else 0.dp)) {
                HomeIcon(R.drawable.ic_home_server)
            }
        },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BookmarkOptions(R.string.home_bookmark_options, order + buildList {
                    add(BookmarkAction(R.string.edit_bookmark, open))
                    add(BookmarkAction(R.string.bookmark_copy, duplicate))
                    if (move != null) add(BookmarkAction(R.string.bookmark_move_to_group, move))
                    add(BookmarkAction(R.string.remove, remove))
                })
                handle()
            }
        },
    )
}

@Composable
private fun bookmarkRowColors(highlighted: Boolean): ListItemColors =
    if (highlighted) ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
    else ListItemDefaults.colors()

@Composable
private fun Modifier.bookmarkDropHighlight(highlighted: Boolean): Modifier =
    if (highlighted) background(MaterialTheme.colorScheme.secondaryContainer) else this

private data class BookmarkAction(@StringRes val label: Int, val perform: () -> Unit)

@Composable
private fun BookmarkOptions(@StringRes label: Int, actions: List<BookmarkAction>) {
    var open by remember { mutableStateOf(false) }
    androidx.compose.foundation.layout.Box {
        IconButton(onClick = { open = true }) {
            HomeIcon(R.drawable.ic_home_more, stringResource(label))
        }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            actions.forEach { action ->
                DropdownMenuItem(text = { Text(stringResource(action.label)) }, onClick = {
                    open = false
                    action.perform()
                })
            }
        }
    }
}

@Composable
internal fun BookmarkDetailsDialog(
    name: String,
    folder: String,
    nameChanged: (String) -> Unit,
    folderChanged: (String) -> Unit,
    close: () -> Unit,
    save: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.bookmark)) },
        text = {
            Column {
                Field(stringResource(R.string.name), name, edit = nameChanged)
                Field(stringResource(R.string.bookmark_group), folder, edit = folderChanged)
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank(), onClick = save) { Text(stringResource(R.string.save)) }
        },
        dismissButton = {
            TextButton(onClick = close) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
internal fun BookmarkEditor(
    model: ConnectionModel,
    bookmark: Bookmark,
    close: () -> Unit,
    save: (Bookmark) -> Unit,
) {
    var draft by remember(bookmark.id) { mutableStateOf(bookmark) }
    val login = draft.login
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.bookmark)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(stringResource(R.string.name), draft.name) { draft = draft.copy(name = it) }
                Field(stringResource(R.string.bookmark_group), draft.folder) { draft = draft.copy(folder = it) }
                Field(stringResource(R.string.address), login.address) { draft = draft.copy(login = login.copy(address = it)) }
                Field(stringResource(R.string.nickname), login.nickname) { draft = draft.copy(login = login.copy(nickname = it)) }
                IdentityPicker(model, login.identityUid) { draft = draft.copy(login = login.copy(identityUid = it)) }
                Field(stringResource(R.string.server_password), login.password, secret = true) {
                    draft = draft.copy(login = login.copy(password = it))
                }
                Field(stringResource(R.string.default_channel), login.channel) { draft = draft.copy(login = login.copy(channel = it)) }
                Field(stringResource(R.string.channel_password), login.channelPassword, secret = true) {
                    draft = draft.copy(login = login.copy(channelPassword = it))
                }
            }
        },
        confirmButton = {
            TextButton(enabled = draft.name.isNotBlank() && login.address.isNotBlank(), onClick = {
                save(draft.copy(name = draft.name.trim(), folder = draft.folder.trim()))
            }) { Text(stringResource(R.string.save)) }
        },
        dismissButton = {
            TextButton(onClick = close) { Text(stringResource(R.string.cancel)) }
        },
    )
}
