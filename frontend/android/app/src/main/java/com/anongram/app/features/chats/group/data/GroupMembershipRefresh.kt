package com.anongram.app.features.chats.group.data

import com.anongram.app.features.chats.group.domain.GroupDetailsUi

internal data class GroupMembershipRefresh(
    val upserts: List<GroupDetailsUi>,
    val removals: Set<String>
) {
    companion object {
        fun reconcile(
            before: Map<String, GroupDetailsUi>,
            current: Map<String, GroupDetailsUi>,
            server: List<GroupDetailsUi>,
            pendingCreates: Set<String>
        ): GroupMembershipRefresh {
            val serverIds = server.mapTo(hashSetOf()) { it.groupId }
            // A live update that arrived after the HTTP request wins over that response.
            fun unchanged(id: String): Boolean = before[id] === current[id]

            return GroupMembershipRefresh(
                upserts = server.filter { unchanged(it.groupId) },
                removals = before.keys.filterTo(linkedSetOf()) { id ->
                    id !in serverIds && id !in pendingCreates && unchanged(id)
                }
            )
        }
    }
}
