package org.opents.android

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ConnectionIdentityTest {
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
    fun changingATabDraftDoesNotChangeOtherTabsOrTheOriginalBookmark() {
        val bookmark = Bookmark("test", Login(address = "test.invalid", identityUid = "identity-A"))
        val firstTab = bookmark.login.copy(identityUid = "identity-B")
        val newTab = Login()
        assertEquals("identity-A", bookmark.login.identityUid)
        assertEquals("identity-B", firstTab.identityUid)
        assertNull(newTab.identityUid)
    }
}
