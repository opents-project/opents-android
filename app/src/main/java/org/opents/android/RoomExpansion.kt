package org.opents.android

import uniffi.opents_core.Room

internal data class RoomExpansion(
    private val defaultOpen: Boolean,
    private val exceptions: Set<ULong> = emptySet(),
) {
    fun expanded(ids: Set<ULong>): Set<ULong> =
        if (defaultOpen) ids - exceptions else exceptions

    fun setOpen(id: ULong, open: Boolean) =
        copy(exceptions = if (open == defaultOpen) exceptions - id else exceptions + id)

    fun encode(): Set<String> = buildSet {
        if (defaultOpen) add(ALL)
        exceptions.mapTo(this) { it.toString() }
    }

    companion object {
        // Legacy values contain only expanded IDs. An empty set means collapse all.
        private const val ALL = "*"

        fun decode(value: Set<String>?) = RoomExpansion(
            defaultOpen = value == null || ALL in value,
            exceptions = value.orEmpty().mapNotNullTo(mutableSetOf()) { it.toULongOrNull() },
        )
    }
}

internal fun roomPath(byId: Map<ULong, Room>, id: ULong?): Set<ULong> = buildSet {
    var node = byId[id]
    while (node != null && add(node.id)) node = byId[node.parent]
}
