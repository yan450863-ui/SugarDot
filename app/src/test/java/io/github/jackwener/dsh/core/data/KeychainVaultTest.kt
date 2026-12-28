package io.github.jackwener.dsh.core.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class KeychainVaultTest {
    private fun uuid() = UUID.randomUUID().toString()

    @Test fun `index omits secret and edit with blank secret preserves existing value`() {
        val id = uuid()
        val first = KeychainStore.Vault(1, uuid(), listOf(
            KeychainStore.Record(id, false, "example.org", "alice", "sensitive-test-fixture")
        )).checked()
        assertFalse(first.index().toString().contains("sensitive-test-fixture"))
        assertEquals("sensitive-test-fixture", first.change(first.revision, id, false, "Example.org", "alice", "").entries.single().secret)
    }

    @Test fun `compare and swap prevents stale edits and deletion`() {
        val first = KeychainStore.Vault(1, uuid(), emptyList()).checked()
        val saved = first.change(first.revision, null, true, "GitHub CLI", "alice", "token")
        assertNotEquals(first.revision, saved.revision)
        assertThrows(IllegalStateException::class.java) {
            saved.change(first.revision, null, true, "GitHub CLI", "alice", "replacement")
        }
        assertThrows(IllegalStateException::class.java) { saved.without(first.revision, saved.entries.single().id) }
        assertTrue(saved.without(saved.revision, saved.entries.single().id).entries.isEmpty())
    }

    @Test fun `vault rejects duplicate IDs and unsafe or oversized fields`() {
        val id = uuid()
        val row = KeychainStore.Record(id, true, "tool", "", "token")
        assertThrows(IllegalArgumentException::class.java) {
            KeychainStore.Vault(1, uuid(), listOf(row, row)).checked()
        }
        assertThrows(IllegalArgumentException::class.java) {
            KeychainStore.Vault(1, uuid(), listOf(KeychainStore.Record(id, true, "tool", "", "x\ny"))).checked()
        }
        assertThrows(IllegalArgumentException::class.java) {
            KeychainStore.Vault(1, uuid(), listOf(KeychainStore.Record(id, true, " ", "", "token"))).checked()
        }
    }

    @Test fun `same site supports independent accounts and token size is bounded`() {
        val empty = KeychainStore.Vault(1, uuid(), emptyList())
        val first = empty.change(empty.revision, null, false, "example.org", "a", "first")
        val both = first.change(first.revision, null, false, "example.org", "b", "second")
        assertEquals(2, both.index().items.size)
        val kept = both.without(both.revision, first.entries.single().id)
        assertEquals("second", kept.entries.single().secret)
        assertThrows(IllegalArgumentException::class.java) {
            kept.change(kept.revision, null, true, "cli", "", "x".repeat(8193))
        }
        assertEquals(8192, kept.change(kept.revision, null, true, "cli", "", "x".repeat(8192)).entries.last().secret.length)
    }
}
