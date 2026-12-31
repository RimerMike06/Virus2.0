package com.rimermike.virus.core

import org.junit.Assert.*
import org.junit.Test

class DeletionPermissionStoreTest {
    @Test fun permissionCanBeReusedUntilRevoked() {
        val store = InMemoryDeletionPermissionStore()
        store.grant("files.delete", "content://documents/item-1", 123L)

        assertTrue(store.isGranted("files.delete", "content://documents/item-1"))
        assertTrue(store.isGranted("files.delete", "content://documents/item-1"))
        assertFalse(store.isGranted("files.delete", "content://documents/item-2"))
        assertFalse(store.isGranted("files.move", "content://documents/item-1"))

        store.revoke("files.delete", "content://documents/item-1")
        assertFalse(store.isGranted("files.delete", "content://documents/item-1"))
    }

    @Test fun revokeAllForToolOnlyRemovesThatTool() {
        val store = InMemoryDeletionPermissionStore()
        store.grant("files.delete", "/a")
        store.grant("files.delete", "/b")
        store.grant("apps.delete", "package:example")

        store.revokeAllForTool("files.delete")

        assertFalse(store.isGranted("files.delete", "/a"))
        assertFalse(store.isGranted("files.delete", "/b"))
        assertTrue(store.isGranted("apps.delete", "package:example"))
    }

    @Test fun listReturnsExactGrantedScopes() {
        val store = InMemoryDeletionPermissionStore()
        store.grant("files.delete", "/data/a", 10L)
        store.grant("files.delete", "/data/b", 20L)

        assertEquals(
            listOf(
                DeletionPermission("files.delete", "/data/a", 10L),
                DeletionPermission("files.delete", "/data/b", 20L)
            ),
            store.list().sortedBy { it.targetId }
        )
    }

    @Test fun blankScopeIsRejected() {
        val store = InMemoryDeletionPermissionStore()
        try {
            store.grant("files.delete", " ")
            fail("Blank target must be rejected.")
        } catch (_: IllegalArgumentException) {
            assertTrue(store.list().isEmpty())
        }
    }
}
