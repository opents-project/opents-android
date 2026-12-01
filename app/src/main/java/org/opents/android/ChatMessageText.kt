package org.opents.android

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import java.net.URI

private val candidates = Regex("""(?i)(?<![a-z0-9+./_?@=%#-])https?://(?:(?![,;]https?://|\[/url])[^\s<>"«»“”‘’〈〉《》「」『』【】（）｛｝，。；、：！？])+""")
private val schemePrefix = Regex("""(?i)^[\[({'"<«“‘]*([a-z][a-z0-9+.-]*):""")
private val brackets = mapOf(')' to '(', ']' to '[', '}' to '{')

internal fun webLinksInMessage(text: String): List<IntRange> = candidates.findAll(text).mapNotNull { match ->
    // A web address embedded in another scheme is part of that address.
    val tokenStart = text.lastIndexOfAny(charArrayOf(' ', '\n', '\t', '\r'), match.range.first - 1) + 1
    val prefix = text.substring(tokenStart, match.range.first)
    val outer = schemePrefix.find(prefix)?.groupValues?.get(1)
    if (outer != null && !outer.equals("http", true) && !outer.equals("https", true)) return@mapNotNull null
    var link = match.value
    while (link.isNotEmpty()) {
        val end = link.last()
        val opening = brackets[end]
        if (end in ".,;!?'" || (opening != null && link.count { it == end } > link.count { it == opening })) {
            link = link.dropLast(1)
        } else break
    }
    val uri = runCatching { URI(link) }.getOrNull() ?: return@mapNotNull null
    if (uri.host.isNullOrEmpty() || uri.rawUserInfo != null || uri.rawAuthority.endsWith(':') ||
        (uri.port != -1 && uri.port !in 1..65535)) return@mapNotNull null
    match.range.first until match.range.first + link.length
}.toList()

@Composable
internal fun ChatMessageText(message: String) {
    val color = MaterialTheme.colorScheme.primary
    val annotated = remember(message, color) {
        buildAnnotatedString {
            append(message)
            val style = TextLinkStyles(style = SpanStyle(color = color, textDecoration = TextDecoration.Underline))
            for (range in webLinksInMessage(message)) {
                addLink(LinkAnnotation.Url(message.substring(range), style), range.first, range.last + 1)
            }
        }
    }
    Text(annotated)
}
