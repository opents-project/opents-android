package org.opents.android

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import uniffi.opents_core.*

class GroupEditTest {
    private val source = ListedGroup(GroupKind.ROOM, 7uL, "Guest", 0u)
    private val result = GroupPermissionResponse(emptyList(), emptyList(), emptyList(), null, emptyList(), null)

    @Test fun copyAndDeleteUseCapturedGroupAndGeneration() = runBlocking {
        val calls = mutableListOf<String>()
        val session = object : Session(NoHandle) {
            override suspend fun copyGroup(kind: GroupKind, group: ULong, name: String, generation: ULong): GroupPermissionResponse {
                calls += "copy:$kind:$group:$name:$generation"
                return result
            }
            override suspend fun deleteGroup(kind: GroupKind, group: ULong, generation: ULong): GroupPermissionResponse {
                calls += "delete:$kind:$group:$generation"
                return result
            }
            override suspend fun setGroupPermission(kind: GroupKind, group: ULong, permission: GroupPermission,
                                                    generation: ULong): GroupPermissionResponse {
                calls += "set:$kind:$group:${permission.id}:$generation"
                return result
            }
        }
        assertTrue(runCatching { GroupEdit.Delete(source).submit(session, 9uL, "", 7uL) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { GroupEdit.Copy(source).submit(session, 9uL, " ", null) }.exceptionOrNull() is IllegalArgumentException)
        GroupEdit.Copy(source).submit(session, 9uL, " New ", 7uL)
        RuleTarget.Group(source).write(session, 9uL, GroupPermission(42u, null, 1, false, false), false)
        GroupEdit.Delete(source).submit(session, 9uL, "", 6uL)
        assertEquals(listOf("copy:ROOM:7:New:9", "set:ROOM:7:42:9", "delete:ROOM:7:9"), calls)
    }
}
