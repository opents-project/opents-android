package org.opents.android

internal sealed interface BookmarkRow {
    val key: String

    data class Server(val bookmark: Bookmark) : BookmarkRow {
        override val key = "server:${bookmark.id}"
    }

    data class Folder(val name: String) : BookmarkRow {
        override val key = "folder:$name"
    }
}

internal sealed interface BookmarkDropDestination {
    data class RootBefore(val key: String?) : BookmarkDropDestination
    data class GroupBefore(val groupName: String, val bookmarkId: String?) : BookmarkDropDestination
}

internal data class BookmarkLibrary(
    val bookmarks: List<Bookmark> = emptyList(),
    val folders: List<String> = emptyList(),
    val rootOrder: List<String> = emptyList(),
) {
    val root: List<BookmarkRow>
        get() {
            val entries = folders.map(BookmarkRow::Folder) +
                bookmarks.filter { it.folder.isBlank() }.map(BookmarkRow::Server)
            val byKey = entries.associateBy { it.key }
            return (rootOrder.mapNotNull(byKey::get) + entries).distinctBy { it.key }
        }

    fun members(folder: String) = bookmarks.filter { it.folder == folder }

    fun connectionChoices(): BookmarkLibrary {
        val connectable = bookmarks.filter { it.login.address.isNotBlank() }
        val occupiedGroups = connectable.mapTo(hashSetOf()) { it.folder }
        return copy(bookmarks = connectable, folders = folders.filter { it in occupiedGroups })
    }

    fun save(bookmark: Bookmark, existingId: String?): BookmarkLibrary {
        if (existingId != null && bookmarks.none { it.id == existingId }) return this
        val updated = if (existingId == null) bookmarks + bookmark else {
            bookmarks.map { if (it.id == existingId) bookmark.copy(id = existingId) else it }
        }
        return copy(
            bookmarks = updated,
            folders = (folders + listOf(bookmark.folder).filter(String::isNotBlank)).distinct(),
            rootOrder = root.map { it.key },
        )
    }

    fun editBookmark(original: Bookmark, edited: Bookmark): BookmarkLibrary {
        val latest = bookmarks.firstOrNull { it.id == original.id } ?: return this
        fun <T> changed(before: T, after: T, stored: T): T = if (before != after) after else stored
        val before = original.login
        val after = edited.login
        val stored = latest.login
        return save(latest.copy(
            name = changed(original.name, edited.name, latest.name),
            folder = changed(original.folder, edited.folder, latest.folder),
            login = stored.copy(
                address = changed(before.address, after.address, stored.address),
                nickname = changed(before.nickname, after.nickname, stored.nickname),
                password = changed(before.password, after.password, stored.password),
                channel = changed(before.channel, after.channel, stored.channel),
                channelPassword = changed(before.channelPassword, after.channelPassword, stored.channelPassword),
                identityUid = changed(before.identityUid, after.identityUid, stored.identityUid),
            ),
        ), original.id)
    }

    fun duplicateBookmark(id: String, copyName: (String) -> String): BookmarkLibrary {
        val index = bookmarks.indexOfFirst { it.id == id }
        if (index < 0) return this
        val original = bookmarks[index]
        val duplicate = Bookmark(copyName(original.name), original.login, original.folder)
        val updated = bookmarks.toMutableList().apply { add(index + 1, duplicate) }
        if (original.folder.isNotBlank()) return copy(bookmarks = updated)

        val originalKey = BookmarkRow.Server(original).key
        val duplicateKey = BookmarkRow.Server(duplicate).key
        val order = root.flatMap { row ->
            if (row.key == originalKey) listOf(originalKey, duplicateKey) else listOf(row.key)
        }
        return copy(bookmarks = updated, rootOrder = order)
    }

    fun removeBookmark(id: String) = copy(bookmarks = bookmarks.filterNot { it.id == id })

    fun saveFolder(previous: String?, name: String): BookmarkLibrary {
        if (name.isBlank() || name in folders) return this
        if (previous == null) return copy(folders = folders + name, rootOrder = root.map { it.key })
        if (previous !in folders) return this
        return copy(
            bookmarks = bookmarks.map { if (it.folder == previous) it.copy(folder = name) else it },
            folders = folders.map { if (it == previous) name else it },
            rootOrder = root.map { if (it == BookmarkRow.Folder(previous)) BookmarkRow.Folder(name).key else it.key },
        )
    }

    fun removeFolder(name: String): BookmarkLibrary {
        val formerMembers = members(name).map { BookmarkRow.Server(it).key }
        return copy(
            folders = folders - name,
            bookmarks = bookmarks.map { if (it.folder == name) it.copy(folder = "") else it },
            rootOrder = root.flatMap { if (it == BookmarkRow.Folder(name)) formerMembers else listOf(it.key) },
        )
    }

    fun moveRoot(key: String, step: Int) = copy(rootOrder = root.map { it.key }.move(key, step))

    fun moveBookmarkRow(sourceKey: String, destination: BookmarkDropDestination): BookmarkLibrary {
        val rootKeys = root.map { it.key }
        val source = bookmarks.firstOrNull { BookmarkRow.Server(it).key == sourceKey }
        if (source == null && sourceKey !in rootKeys) return this

        return when (destination) {
            is BookmarkDropDestination.RootBefore -> {
                val order = rootKeys.insertBefore(sourceKey, destination.key) ?: return this
                if (order == rootKeys) return this
                copy(
                    bookmarks = if (source == null || source.folder.isBlank()) bookmarks else {
                        bookmarks.map { if (it.id == source.id) it.copy(folder = "") else it }
                    },
                    rootOrder = order,
                )
            }
            is BookmarkDropDestination.GroupBefore -> {
                if (source == null || destination.groupName !in folders) return this
                val group = members(destination.groupName)
                val currentIds = group.map { it.id }
                val orderedIds = currentIds.insertBefore(source.id, destination.bookmarkId) ?: return this
                if (orderedIds == currentIds) return this

                val updated = if (source.folder == destination.groupName) {
                    val byId = group.associateBy { it.id }
                    val ordered = orderedIds.map(byId::getValue).iterator()
                    bookmarks.map { if (it.folder == destination.groupName) ordered.next() else it }
                } else {
                    val remaining = bookmarks.filterNot { it.id == source.id }.toMutableList()
                    val index = if (destination.bookmarkId != null) {
                        remaining.indexOfFirst { it.id == destination.bookmarkId }
                    } else {
                        val lastMember = remaining.indexOfLast { it.folder == destination.groupName }
                        if (lastMember == -1) remaining.size else lastMember + 1
                    }
                    remaining.apply { add(index, source.copy(folder = destination.groupName)) }
                }
                copy(bookmarks = updated, rootOrder = rootKeys - sourceKey)
            }
        }
    }

    private fun List<String>.insertBefore(value: String, anchor: String?): List<String>? {
        if (anchor == value) return if (value in this) this else null
        val order = (this - value).toMutableList()
        val index = if (anchor == null) order.size else order.indexOf(anchor)
        if (index < 0) return null
        order.add(index, value)
        return order
    }

    fun moveMember(folder: String, id: String, step: Int): BookmarkLibrary {
        val ordered = members(folder).move(bookmarks.firstOrNull { it.id == id }, step).iterator()
        return copy(bookmarks = bookmarks.map { if (it.folder == folder) ordered.next() else it })
    }

    private fun <T> List<T>.move(entry: T?, step: Int): List<T> {
        val index = indexOf(entry)
        if (index < 0 || index + step !in indices) return this
        return toMutableList().apply { add(index + step, removeAt(index)) }
    }
}


internal fun currentServerBookmark(serverName: String, connection: Login, actualIdentityUid: String): Bookmark =
    Bookmark(serverName.ifBlank { connection.address },
        connection.copy(identityUid = actualIdentityUid))
