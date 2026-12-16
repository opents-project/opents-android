package org.opents.android

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import uniffi.opents_core.*

class AdminPermissionTest {
    private val member = RuleTarget.Direct(DirectPermissionTarget.Client(8uL))
    private val group = RuleTarget.Group(ListedGroup(GroupKind.SERVER, 7uL, "Staff", 0u))
    private val rule = GroupPermission(42u, null, -1, true, true)

    @Test fun targetsRequirePositiveIdsAndAllowOfflineMembers() {
        assertNull(DirectScope.MEMBER.subject("0", null))
        assertNull(DirectScope.ROOM_MEMBER.subject("8", null))
        assertNull(DirectScope.ROOM_MEMBER.subject("", 4uL))
        assertEquals(member.subject, DirectScope.MEMBER.subject("8", null))
        assertEquals(DirectPermissionTarget.Room(4uL), DirectScope.ROOM.subject("", 4uL))
        assertEquals(DirectPermissionTarget.RoomClient(4uL, 8uL), DirectScope.ROOM_MEMBER.subject("8", 4uL))
    }

    @Test fun validateNumericRangeAndScopeFlags() {
        assertNull(member.rule("0", null, "-1", true, true))
        assertNull(member.rule("42", null, "2147483648", true, true))
        assertEquals(rule, group.rule("42", null, "-1", true, true))
        assertEquals(rule.copy(negated = false), member.rule("42", null, "-1", true, true))
        listOf(RuleTarget.Group(group.group.copy(kind = GroupKind.ROOM)),
            RuleTarget.Direct(DirectPermissionTarget.Room(4uL)),
            RuleTarget.Direct(DirectPermissionTarget.RoomClient(4uL, 8uL))).forEach {
            assertEquals(rule.copy(negated = false, skip = false), it.rule("42", null, "-1", true, true))
        }
    }

    @Test fun tabChangeBeforeAndReconnectDuringRequestDiscardWork() = runBlocking {
        var selected = false
        var generation = 9uL
        var calls = 0
        val session = object : Session(NoHandle) {
            override fun snapshot() = Snapshot("Fixture", "key", false, generation, emptyList(),
                emptyList(), 1uL, emptyList(), "local", null)

            override suspend fun removeDirectPermission(target: DirectPermissionTarget, permissionId: UInt,
                                                         generation: ULong): GroupPermissionResponse {
                assertEquals(member.subject, target)
                assertEquals(42u, permissionId)
                assertEquals(9uL, generation)
                calls++
                return GroupPermissionResponse(emptyList(), emptyList(), emptyList(), null, emptyList(), null)
            }
        }
        val task = AdminTask(ServerAdminTarget(session, generation, "Fixture") { selected }, this)
        suspend fun attempt() {
            try {
                task.request {
                    member.write(this, it, rule, true)
                    generation++
                }
                fail("Stale operation completed")
            } catch (_: CancellationException) { }
        }
        attempt()
        assertEquals(0, calls)
        selected = true
        attempt()
        attempt()
        assertEquals(1, calls)
    }
}
