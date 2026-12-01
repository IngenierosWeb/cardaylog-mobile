package com.ingenierosweb.jumper

import android.app.Application
import com.ingenierosweb.jumper.application.ConfigureTank
import com.ingenierosweb.jumper.application.HeaterLog
import com.ingenierosweb.jumper.infrastructure.HeaterStore
import com.ingenierosweb.jumper.application.Refueling
import com.ingenierosweb.jumper.application.ObserveParkedFuel
import com.ingenierosweb.jumper.infrastructure.ParkedFuelPersistence
import com.ingenierosweb.jumper.infrastructure.AppRepository
import com.ingenierosweb.jumper.infrastructure.DiagnosticStore
import com.ingenierosweb.jumper.infrastructure.RefuelStore
import com.ingenierosweb.jumper.infrastructure.TankSettingsPersistence

class JumperApplication : Application() {
    lateinit var repository: AppRepository
        private set
    lateinit var energy: com.ingenierosweb.jumper.infrastructure.EnergyCoordinator
        private set
    val cloud get() = com.ingenierosweb.jumper.infrastructure.CloudArchiveRuntime.get(this)
    val remote by lazy { com.ingenierosweb.jumper.infrastructure.RemoteControlRuntime(this, repository) }
    val work by lazy { com.ingenierosweb.jumper.infrastructure.AppWorkLifecycle(this) }
    val historyImports by lazy { com.ingenierosweb.jumper.infrastructure.VictronHistoryImporter(
        { id -> repository.vehicles.get(id)?.let { repository.vehicles.storageContext(id) } },
        { id -> energy.runtime(id).refreshHistory(); cloud.sendNow() }) }
    override fun onCreate() {
        super.onCreate()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            com.ingenierosweb.jumper.infrastructure.AppDebugLog.record(this, "uncaught_exception", thread.name, error)
            if (::repository.isInitialized) runCatching { repository.store.recordCrash(thread.name, error) }
            previous?.uncaughtException(thread, error)
        }
        repository = AppRepository.create(this)
        energy = com.ingenierosweb.jumper.infrastructure.EnergyCoordinator(this, repository)
        cloud.start()
        work.start()
    }
}
