package org.opents.android

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatMessageTextTest {
    @Test fun detectsOnlyExplicitWebLinksAndKeepsBalancedParentheses() {
        val message = "看（https://example.com/a_(b)），[URL]https://example.org/p[/URL]、https://[::1]:443/q."
        assertEquals(listOf("https://example.com/a_(b)", "https://example.org/p", "https://[::1]:443/q"),
            webLinksInMessage(message).map(message::substring))
    }

    @Test fun leavesUnsupportedOrMalformedAddressesAsPlainText() {
        val message = "file:https://example.org https://u@example.org https://example.org:99999 test://host/https://example.org https://example.org/%no"
        assertEquals(emptyList<IntRange>(), webLinksInMessage(message))
    }
}
