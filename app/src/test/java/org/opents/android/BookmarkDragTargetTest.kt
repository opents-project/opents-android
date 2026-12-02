package org.opents.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BookmarkDragTargetTest {
    private val first = Bookmark("First", Login(address = "first.invalid"), id = "first")
    private val member = Bookmark("Member", Login(address = "member.invalid"), folder = "Group", id = "member")
    private val last = Bookmark("Last", Login(address = "last.invalid"), id = "last")
    private val library = BookmarkLibrary(listOf(first, member, last), listOf("Group", "Empty"),
        listOf("server:first", "folder:Group", "folder:Empty", "server:last"))

    @Test
    fun rootAndGroupDropZonesStayDistinct() {
        assertEquals(BookmarkDropDestination.RootBefore("folder:Group"),
            bookmarkDragTarget(library, "server:first", "folder:Group", 0.1f)?.position)
        assertEquals(BookmarkDropDestination.GroupBefore("Group", "member"),
            bookmarkDragTarget(library, "server:first", "folder:Group", 0.5f)?.position)
        assertEquals(BookmarkDropDestination.GroupBefore("Group", null),
            bookmarkDragTarget(library, "server:first", "server:member", 0.6f)?.position)
        assertEquals(BookmarkDropDestination.RootBefore("folder:Empty"),
            bookmarkDragTarget(library, "server:member", "folder:Empty", 0.1f)?.position)
        assertEquals(BookmarkDropDestination.RootBefore("server:last"),
            bookmarkDragTarget(library, "server:first", "folder:Empty", 0.9f)?.position)
    }

    @Test
    fun emptyGroupsAcceptBookmarksAndWholeGroupsMoveAsRootRows() {
        assertEquals(BookmarkDropDestination.GroupBefore("Empty", null),
            bookmarkDragTarget(library, "server:member", "empty:Empty", 0.5f)?.position)
        assertEquals(BookmarkDropDestination.RootBefore("server:last"),
            bookmarkDragTarget(library, "folder:Empty", "server:member", 0.8f)?.position)
        assertNull(bookmarkDragTarget(library, "folder:Group", "server:member", 0.2f))
        assertNull(bookmarkDragTarget(library, "server:first", "server:first", 0.5f))
    }
}
