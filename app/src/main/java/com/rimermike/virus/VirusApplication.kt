package com.rimermike.virus

import android.app.Application
import com.rimermike.virus.core.RoomAutonomousTaskStore
import com.rimermike.virus.core.SharedPreferencesAutonomousTaskStore
import com.rimermike.virus.core.VirusTaskDatabase

class VirusApplication : Application() {
    lateinit var taskStore: RoomAutonomousTaskStore
        private set

    override fun onCreate() {
        super.onCreate()
        val database = VirusTaskDatabase.get(this)
        taskStore = RoomAutonomousTaskStore(database.autonomousTaskDao())

        // Import all legacy task states once. The old preferences are deliberately
        // retained as a recovery source; nothing is deleted during migration.
        taskStore.importLegacy(SharedPreferencesAutonomousTaskStore(this))
    }
}
