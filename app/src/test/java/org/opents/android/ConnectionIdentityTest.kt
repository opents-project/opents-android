package org.opents.android

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import uniffi.opents_core.Snapshot

class ConnectionIdentityTest {
    @Test
    fun identityDialogReadsOnlyTheCurrentConnectedSnapshot() {
        val first = Snapshot("First", "first", false, 1uL, emptyList(), emptyList(), 1uL,
            emptyList(), "public-uid-A", null)
        val second = first.copy(server = "Second", serverKey = "second", identityUid = "public-uid-B")

        assertEquals("public-uid-A", first.publicIdentityUid())
        assertEquals("public-uid-B", second.publicIdentityUid())
        assertNull(second.copy(reconnecting = true).publicIdentityUid())
        assertNull(second.copy(currentRoom = null).publicIdentityUid())
        assertNull(second.copy(identityUid = "").publicIdentityUid())
    }

    @Test
    fun legacyBookmarksAndExplicitDefaultSelectTheGeneratedIdentity() {
        val legacy = JSONObject("""{"address":"test.invalid","nickname":"example"}""")
        assertNull(legacy.bookmarkIdentityUid())
        assertNull(legacy.put("identityUid", JSONObject.NULL).bookmarkIdentityUid())
        val credential = connectionCredential(
            legacy.bookmarkIdentityUid(),
            defaultCredential = { "app-default" },
            savedCredential = { error("Should only load the default") },
            credentialUid = { error("There is no bound UID to verify") },
        )
        assertEquals("app-default", credential)
    }

    @Test
    fun anExplicitBookmarkUsesOnlyTheExactSavedCredential() {
        val bound = JSONObject("""{"identityUid":"identity-A"}""").bookmarkIdentityUid()
        assertEquals("identity-A", bound)
        val credential = connectionCredential(
            bound,
            defaultCredential = { error("Do not fall back for a bound connection") },
            savedCredential = { uid -> if (uid == "identity-A") "saved-A" else null },
            credentialUid = { value -> if (value == "saved-A") "identity-A" else null },
        )
        assertEquals("saved-A", credential)
    }

    @Test
    fun missingAndMismatchedBoundIdentitiesBlockConnection() {
        for (saved in listOf(null, "saved-B")) {
            assertThrows(UnavailableIdentityException::class.java) {
                connectionCredential(
                    "identity-A",
                    defaultCredential = { error("Do not fall back for a bound connection") },
                    savedCredential = { saved },
                    credentialUid = { "identity-B" },
                )
            }
        }
    }

    @Test
    fun migrationPinsOnlyUnmarkedLegacyBookmarksAndKeepsOtherFields() {
        val legacy = JSONObject().put("channelPassword", "encrypted fixture")
        val dynamicDefault = JSONObject().put("identityUid", JSONObject.NULL)
        val explicit = JSONObject().put("identityUid", "explicit")
        val entries = JSONArray().put(legacy).put(dynamicDefault).put(explicit)
        migrateBookmarkIdentityBindings(entries, "old-active")
        migrateBookmarkIdentityBindings(entries, "later-active")
        assertEquals("old-active", legacy.bookmarkIdentityUid())
        assertEquals("encrypted fixture", legacy.getString("channelPassword"))
        assertNull(dynamicDefault.bookmarkIdentityUid())
        assertEquals("explicit", explicit.bookmarkIdentityUid())
    }

    @Test
    fun migrationHandlesNoLegacySelectionAndEmptyEntriesAndRejectsMalformedEntries() {
        val legacy = JSONObject()
        migrateBookmarkIdentityBindings(JSONArray().put(legacy), "")
        assertEquals(JSONObject.NULL, legacy.get("identityUid"))

        val empty = JSONArray()
        migrateBookmarkIdentityBindings(empty, "old-active")
        assertEquals(0, empty.length())
        assertThrows(JSONException::class.java) {
            migrateBookmarkIdentityBindings(JSONArray().put("bad entry"), "old-active")
        }
    }

    @Test
    fun changingATabDraftDoesNotChangeOtherTabsOrTheOriginalBookmark() {
        val bookmark = Bookmark("test", Login(address = "test.invalid", identityUid = "identity-A"))
        val firstTab = bookmark.login.copy(identityUid = "identity-B")
        val newTab = Login()
        assertEquals("identity-A", bookmark.login.identityUid)
        assertEquals("identity-B", firstTab.identityUid)
        assertNull(newTab.identityUid)
    }
}
