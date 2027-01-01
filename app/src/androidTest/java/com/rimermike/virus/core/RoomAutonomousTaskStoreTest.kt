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

    @Test fun persistsInFlightApprovalAsUnknownAndKeepsItVisible() {
        val task = task("in-flight", AutonomousTaskStatus.APPROVAL_EXECUTING)
        store.save(task)
        val restored = store.get("in-flight")
        assertNotNull(restored)
        assertEquals(AutonomousTaskStatus.APPROVAL_EXECUTING, restored?.status)
        assertEquals(listOf("in-flight"), store.pending().map { it.id })
    }

    @Test fun persistsInterruptedStepOutcomeAndReplanCount() {
        val interrupted = task("interrupted", AutonomousTaskStatus.FAILED).copy(
            currentStep = 0,
            replanCount = 1,
            steps = listOf(
                AutonomousStep(
                    instruction = "possibly applied operation",
                    status = AutonomousStepStatus.FAILED,
                    attempts = 1,
                    lastResult = "process stopped",
                    outcomeUnknown = true
                )
            )
        )
        store.save(interrupted)
        assertEquals(interrupted, store.get("interrupted"))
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
