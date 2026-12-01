package org.opents.android

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ServerDetails(inline: Boolean, title: String, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val pane = Modifier.semantics { paneTitle = title }
    if (inline) {
        Column(pane.fillMaxSize().padding(top = 12.dp), content = content)
    } else {
        ModalBottomSheet(
            onDismissRequest = close,
            modifier = pane,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            content = content,
        )
    }
}
