package com.songguomusic.app.data.repository

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CreateAndCollectOperationTest {
    @Test fun changingAccountBeforeSubmitDoesNotCreateOrAdd() = runBlocking {
        val writes = mutableListOf<String>()
        val operation = CreateAndCollectOperation<String>(
            expectedOwner = "first", account = { "second" },
            create = { _, owner, confirmed -> writes += owner; confirmed("list-7") },
            add = { _, owner -> writes += owner },
        )
        operation.submit("new")
        assertTrue(operation.state.value.accountChanged)
        assertTrue(writes.isEmpty())
    }

    @Test fun accountSwitchAfterCreationStopsTheAddAndRetry() = runBlocking {
        var active = "first"
        val writes = mutableListOf<String>()
        val operation = CreateAndCollectOperation<String>(
            expectedOwner = active, account = { active },
            create = { _, owner, confirmed -> writes += owner; confirmed("list-7"); active = "second" },
            add = { _, owner -> writes += owner },
        )
        operation.submit("new")
        assertTrue(operation.state.value.created)
        assertTrue(operation.state.value.accountChanged)
        active = "first"
        operation.submit("again")
        assertEquals(listOf("first"), writes)
        assertFalse(operation.state.value.complete)
    }

    @Test fun interruptedAddRetriesOnlyTheConfirmedTargetOfTheSameOwner() = runBlocking {
        val creations = mutableListOf<Pair<String, String>>()
        val additions = mutableListOf<Pair<Long, String>>()
        val operation = CreateAndCollectOperation<Long>(
            expectedOwner = "first", account = { "first" },
            create = { name, owner, confirmed -> creations += name to owner; confirmed(7L) },
            add = { target, owner ->
                additions += target to owner
                if (additions.size == 1) error("add unavailable")
            },
        )
        operation.submit("  new  ")
        assertTrue(operation.state.value.created)
        assertFalse(operation.state.value.complete)
        operation.submit("another name")
        operation.submit("new")
        assertEquals(listOf("new" to "first"), creations)
        assertEquals(listOf(7L to "first", 7L to "first"), additions)
        assertEquals("new", operation.state.value.name)
        assertTrue(operation.state.value.complete)
    }

    @Test fun ambiguousCreateAndRestoredSubmissionBothRequireCatalogueReconciliation() = runBlocking {
        var creations = 0
        fun operation(restored: Boolean) = CreateAndCollectOperation<Long>(
            expectedOwner = "owner", account = { "owner" }, restoredSubmission = restored,
            create = { _, _, _ -> creations++; error("response interrupted") },
            add = { _, _ -> throw AssertionError("unknown target") },
        )
        val first = operation(false)
        first.submit("new")
        first.submit("new")
        val restored = operation(true)
        restored.submit("new")
        assertTrue(first.state.value.uncertainCreation)
        assertTrue(restored.state.value.uncertainCreation)
        assertEquals(1, creations)
    }

    @Test fun invalidSongIsRejectedBeforeAnyAccountOrPlaylistRequest() = runBlocking {
        val operation = CreateAndCollectOperation<Long>(
            expectedOwner = "owner", validationError = "缺少有效的网易云歌曲标识",
            account = { throw AssertionError("invalid song") },
            create = { _, _, _ -> throw AssertionError("invalid song") },
            add = { _, _ -> throw AssertionError("invalid song") },
        )
        operation.submit("new")
        assertEquals("缺少有效的网易云歌曲标识", operation.state.value.error)
        assertFalse(operation.state.value.created)
    }

    @Test fun secondSubmitWhileWaitingForConfirmationDoesNotCreateAnotherPlaylist() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val receipt = CompletableDeferred<Long>()
        val written = mutableListOf<Long>()
        var creations = 0
        val operation = CreateAndCollectOperation<Long>(
            expectedOwner = "owner", account = { "owner" },
            create = { _, _, confirmed -> creations++; started.complete(Unit); confirmed(receipt.await()) },
            add = { target, _ -> written += target },
        )
        val first = async { operation.submit("new") }
        started.await()
        operation.submit("new")
        receipt.complete(19L)
        first.await()
        assertEquals(1, creations)
        assertEquals(listOf(19L), written)
    }
}
