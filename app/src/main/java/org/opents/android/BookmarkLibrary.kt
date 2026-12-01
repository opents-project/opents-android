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

internal data class BookmarkLibrary(
    val bookmarks: List<Bookmark> = emptyList(),
    val folders: List<String> = emptyList(),
    val rootOrder: List<String> = emptyList(),
    val collapsedFolders: Set<String> = emptySet(),
) {
    val root: List<BookmarkRow>
        get() {
            val entries = folders.map(BookmarkRow::Folder) +
                bookmarks.filter { it.folder.isBlank() }.map(BookmarkRow::Server)
            val byKey = entries.associateBy { it.key }
            return (rootOrder.mapNotNull(byKey::get) + entries).distinctBy { it.key }
        }

    fun members(folder: String) = bookmarks.filter { it.folder == folder }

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

    fun editDetails(id: String, name: String, folder: String): BookmarkLibrary {
        val existing = bookmarks.firstOrNull { it.id == id } ?: return this
        return save(existing.copy(name = name, folder = folder), id)
    }

    fun removeBookmark(id: String) = copy(bookmarks = bookmarks.filterNot { it.id == id })

    fun toggleFolder(name: String): BookmarkLibrary {
        if (name !in folders) return this
        return copy(collapsedFolders = if (name in collapsedFolders) collapsedFolders - name else collapsedFolders + name)
    }

    fun saveFolder(previous: String?, name: String): BookmarkLibrary {
        if (name.isBlank() || name in folders) return this
        if (previous == null) return copy(folders = folders + name, rootOrder = root.map { it.key })
        if (previous !in folders) return this
        return copy(
            bookmarks = bookmarks.map { if (it.folder == previous) it.copy(folder = name) else it },
            folders = folders.map { if (it == previous) name else it },
            collapsedFolders = if (previous in collapsedFolders) collapsedFolders - previous + name else collapsedFolders,
            rootOrder = root.map { if (it == BookmarkRow.Folder(previous)) BookmarkRow.Folder(name).key else it.key },
        )
    }

    fun removeFolder(name: String): BookmarkLibrary {
        val formerMembers = members(name).map { BookmarkRow.Server(it).key }
        return copy(
            folders = folders - name,
            collapsedFolders = collapsedFolders - name,
            bookmarks = bookmarks.map { if (it.folder == name) it.copy(folder = "") else it },
            rootOrder = root.flatMap { if (it == BookmarkRow.Folder(name)) formerMembers else listOf(it.key) },
        )
    }

    fun moveRoot(key: String, step: Int) = copy(rootOrder = root.map { it.key }.move(key, step))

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
