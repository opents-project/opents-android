package org.opents.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BookmarkLibraryTest {
    private val login = Login(address = "example.invalid", nickname = "Tester", password = "server secret",
        channel = "Lobby", channelPassword = "channel secret")
    private val first = Bookmark("First", login, id = "first")
    private val second = Bookmark("Second", login, id = "second")

    @Test
    fun rootMovesFolderBetweenServersAndKeepsOrderFromStoredKeys() {
        val library = BookmarkLibrary().save(first, null).save(second, null)
            .saveFolder(null, "Testing")
            .moveRoot(BookmarkRow.Folder("Testing").key, -1)
        assertEquals(listOf("server:first", "folder:Testing", "server:second"), library.root.map { it.key })

        val reloaded = BookmarkLibrary(library.bookmarks, library.folders, library.root.map { it.key })
        assertEquals(library.root, reloaded.root)
        assertEquals(emptyList<Bookmark>(), reloaded.members("Testing"))
    }

    @Test
    fun memberMovesOnlyAffectTheirFolderAndRetainLogin() {
        val one = first.copy(folder = "Testing")
        val two = second.copy(folder = "Testing")
        val unrelated = first.copy(folder = "Other", id = "other")
        val library = BookmarkLibrary().save(one, null).save(unrelated, null).save(two, null)
        val reordered = library.moveMember("Testing", two.id, -1)
        assertEquals(listOf(two, unrelated, one), reordered.bookmarks)
        assertEquals(library.root, reordered.root)
        assertEquals(reordered, reordered.moveMember("Testing", unrelated.id, -1))
        assertEquals(reordered, reordered.moveMember("Testing", two.id, -1))
    }

    @Test
    fun folderRenameKeepsOrderAndRemovalRelocatesMembersWithoutLosingFields() {
        val member = second.copy(folder = "Testing")
        val library = BookmarkLibrary().save(member, null).save(first, null)
        val renamed = library.saveFolder("Testing", "Renamed")
        assertEquals(listOf("folder:Renamed", "server:first"), renamed.root.map { it.key })
        assertEquals(listOf(member.copy(folder = "Renamed")), renamed.members("Renamed"))

        val removed = renamed.removeFolder("Renamed")
        assertTrue(removed.folders.isEmpty())
        assertEquals(listOf(BookmarkRow.Server(second), BookmarkRow.Server(first)), removed.root)
    }

    @Test
    fun editingStableIdDoesNotOverwriteIdenticalBookmarksOrRecreateDeletedBookmark() {
        val duplicate = first.copy(id = "duplicate")
        val library = BookmarkLibrary().save(first, null).save(duplicate, null)
        val edited = library.save(Bookmark("Edited", login), duplicate.id)
        assertEquals(listOf(first, duplicate.copy(name = "Edited")), edited.bookmarks)
        val removed = edited.removeBookmark(duplicate.id)
        assertEquals(removed, removed.save(duplicate, duplicate.id))
    }

    @Test
    fun folderCollapseFollowsRenameAndDoesNotSurviveDeletion() {
        val initial = BookmarkLibrary().saveFolder(null, "Testing").save(first, null)
        val folded = initial.toggleFolder("Testing")
        assertEquals(setOf("Testing"), folded.collapsedFolders)
        assertEquals(initial.root, folded.root)
        assertEquals(initial, folded.toggleFolder("Testing"))

        val renamed = folded.saveFolder("Testing", "Renamed")
        assertEquals(setOf("Renamed"), renamed.collapsedFolders)
        assertEquals(renamed, renamed.toggleFolder("Testing"))
        assertTrue(renamed.removeFolder("Renamed").saveFolder(null, "Renamed").collapsedFolders.isEmpty())
    }

    @Test
    fun currentConnectionBookmarkPinsEffectiveIdentityAndKeepsConnectionOptions() {
        val bookmark = currentServerBookmark("Test server", login, "actual-uid")
        assertEquals("Test server", bookmark.name)
        assertEquals(login.copy(identityUid = "actual-uid"), bookmark.login)
    }

    @Test
    fun editingBookmarkMergesChangedFieldsAndDoesNotRestoreDeletedEntry() {
        val library = BookmarkLibrary().save(first, null)
        val newLogin = first.login.copy(identityUid = "changed-uid", password = "updated")
        val changed = library.save(first.copy(login = newLogin), first.id)

        assertEquals(listOf(first.copy(name = "Renamed", folder = "Other", login = newLogin)),
            changed.editBookmark(first, first.copy(name = "Renamed", folder = "Other")).bookmarks)
        val removed = changed.removeBookmark(first.id)
        assertEquals(removed, removed.editBookmark(first, first.copy(name = "Renamed", folder = "Other")))
    }
}
