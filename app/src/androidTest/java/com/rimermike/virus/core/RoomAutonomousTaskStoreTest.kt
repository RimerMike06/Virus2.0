package com.rimermike.virus.core

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomAutonomousTaskStoreTest {
    private lateinit var database: VirusTaskDatabase
    private lateinit var store: RoomAutonomousTaskStore

    @Before fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            VirusTaskDatabase::class.java
        ).build()
        store = RoomAutonomousTaskStore(database.autonomousTaskDao())
    }

    @After fun tearDown() { database.close() }

    private fun task(id: String, status: AutonomousTaskStatus) = AutonomousTask(
        id = id,
        goal = "restore",
        successCriteria = "step succeeds",
        steps = listOf(AutonomousStep(instruction = "safe step")),
        status = status,
        createdAtMillis = 10L,
        updatedAtMillis = 20L
    )

    @Test fun savesAndLoadsFullTask() {
        val expected = task("one", AutonomousTaskStatus.RUNNING)
        store.save(expected)
        assertEquals(expected, store.get("one"))
    }

    @Test fun pendingIncludesApprovalButExcludesTerminalTasks() {
        store.save(task("running", AutonomousTaskStatus.RUNNING))
        store.save(task("approval", AutonomousTaskStatus.WAITING_FOR_APPROVAL))
        store.save(task("done", AutonomousTaskStatus.COMPLETED))
        assertEquals(
            listOf("approval", "running"),
            store.pending().map { it.id }.sorted()
        )
    }
}
