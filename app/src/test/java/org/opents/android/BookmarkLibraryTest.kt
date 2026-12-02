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
    fun dropReordersRootAndMovesBookmarkAcrossGroupsWithoutLosingIdentityOrLogin() {
        val member = second.copy(folder = "Testing")
        val initial = BookmarkLibrary(listOf(first, member), listOf("Testing", "Empty"))
        val reordered = initial.moveBookmarkRow("folder:Testing", BookmarkDropDestination.RootBefore(null))
        val ungrouped = reordered.moveBookmarkRow("server:second", BookmarkDropDestination.RootBefore("server:first"))
        assertEquals(listOf("folder:Empty", "server:second", "server:first", "folder:Testing"), ungrouped.rootOrder)
        assertEquals(second, ungrouped.bookmarks.single { it.id == second.id })
        assertTrue(ungrouped.members("Testing").isEmpty())

        val grouped = ungrouped.moveBookmarkRow("server:second", BookmarkDropDestination.GroupBefore("Empty", null))
            .moveBookmarkRow("server:first", BookmarkDropDestination.GroupBefore("Empty", "second"))
            .moveBookmarkRow("server:second", BookmarkDropDestination.GroupBefore("Testing", null))
        assertEquals(listOf(first.copy(folder = "Empty")), grouped.members("Empty"))
        assertEquals(listOf(member), grouped.members("Testing"))
        val reloaded = BookmarkLibrary(grouped.bookmarks, grouped.folders, grouped.rootOrder)
        assertEquals(listOf("folder:Empty", "folder:Testing"), reloaded.root.map { it.key })
        assertEquals(grouped.members("Testing"), reloaded.members("Testing"))
    }

    @Test
    fun dropReordersMembersAndIgnoresUnavailableAnchorsOrFolderNesting() {
        val one = first.copy(folder = "Testing")
        val two = second.copy(folder = "Testing")
        val unrelated = first.copy(folder = "Other", id = "other")
        val initial = BookmarkLibrary(listOf(one, unrelated, two), listOf("Testing", "Other"))
        val reordered = initial.moveBookmarkRow("server:first", BookmarkDropDestination.GroupBefore("Testing", null))
        assertEquals(listOf(two, unrelated, one), reordered.bookmarks)
        assertEquals(initial.root, reordered.root)

        val invalidMoves = listOf(
            "server:missing" to BookmarkDropDestination.RootBefore(null),
            "server:first" to BookmarkDropDestination.RootBefore("server:second"),
            "server:first" to BookmarkDropDestination.GroupBefore("Testing", "other"),
            "server:first" to BookmarkDropDestination.GroupBefore("Missing", null),
            "folder:Other" to BookmarkDropDestination.GroupBefore("Testing", null),
            "server:first" to BookmarkDropDestination.GroupBefore("Testing", "first"),
        )
        invalidMoves.forEach { (key, destination) ->
            assertEquals(reordered, reordered.moveBookmarkRow(key, destination))
        }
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
    fun duplicateRootBookmarkUsesLatestFullLoginAndFollowsOriginalInCustomOrder() {
        val original = first.copy(login = login.copy(identityUid = "saved-uid"))
        val library = BookmarkLibrary().save(original, null).save(second, null)
            .saveFolder(null, "Testing").moveRoot(BookmarkRow.Server(original).key, 1)
        val duplicated = library.duplicateBookmark(original.id) { "$it copy" }
        val copy = duplicated.bookmarks.single { it.id != first.id && it.id != second.id }

        assertEquals(original.copy(id = copy.id, name = "First copy"), copy)
        assertEquals(listOf(BookmarkRow.Server(second), BookmarkRow.Server(original),
            BookmarkRow.Server(copy), BookmarkRow.Folder("Testing")), duplicated.root)
        assertEquals(duplicated.root, BookmarkLibrary(duplicated.bookmarks, duplicated.folders,
            duplicated.root.map { it.key }).root)
        assertEquals(duplicated, duplicated.duplicateBookmark("missing") { "$it copy" })
    }

    @Test
    fun duplicateNestedBookmarkStaysInFolderAndCanBeEditedOrRemovedIndependently() {
        val firstMember = first.copy(folder = "Testing")
        val secondMember = second.copy(folder = "Testing")
        val library = BookmarkLibrary().save(firstMember, null).save(secondMember, null)
        val duplicated = library.duplicateBookmark(firstMember.id) { "$it 副本" }
        val copy = duplicated.members("Testing")[1]

        assertEquals(firstMember.copy(id = copy.id, name = "First 副本"), copy)
        assertEquals(listOf(firstMember, copy, secondMember), duplicated.members("Testing"))
        assertEquals(library.root, duplicated.root)
        val edited = duplicated.editBookmark(copy, copy.copy(login = copy.login.copy(password = "changed")))
        assertEquals(firstMember, edited.bookmarks.first())
        assertEquals(library.bookmarks, edited.removeBookmark(copy.id).bookmarks)
    }

    @Test
    fun connectionChoicesKeepOrderedSelectableEntriesWithoutChangingManagementData() {
        val rootDraft = first.copy(login = Login(address = " "), id = "root-draft")
        val groupDraft = rootDraft.copy(folder = "Drafts", id = "group-draft")
        val incompleteMember = rootDraft.copy(folder = "Testing", id = "incomplete-member")
        val member = second.copy(folder = "Testing")
        val management = BookmarkLibrary(listOf(first, rootDraft, groupDraft, incompleteMember, member),
            listOf("Empty", "Drafts", "Testing"),
            listOf("folder:Empty", "folder:Testing", "server:first", "folder:Drafts", "server:root-draft"))

        val choices = management.connectionChoices()
        assertEquals(listOf(BookmarkRow.Folder("Testing"), BookmarkRow.Server(first)), choices.root)
        assertEquals(listOf(member), choices.members("Testing"))
        assertEquals(listOf(incompleteMember, member), management.members("Testing"))
        assertEquals(listOf("Empty", "Drafts", "Testing"), management.folders)
        assertTrue(BookmarkLibrary(listOf(groupDraft), listOf("Empty", "Drafts")).connectionChoices().root.isEmpty())
    }

    @Test
    fun emptyGroupRetainsItsLegacyRootPositionAfterRemovingItsLastBookmark() {
        val member = second.copy(folder = "Testing")
        val initial = BookmarkLibrary(listOf(first, member), listOf("Testing"),
            listOf("server:first", "folder:Testing"))
        val updated = initial.removeBookmark(member.id)

        assertEquals(initial.root, updated.root)
        assertTrue(updated.members("Testing").isEmpty())
        val renamed = updated.saveFolder("Testing", "New name")
        assertEquals(listOf("server:first", "folder:New name"), renamed.root.map { it.key })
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
