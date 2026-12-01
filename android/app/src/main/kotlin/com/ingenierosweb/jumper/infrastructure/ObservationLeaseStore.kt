package com.ingenierosweb.jumper.infrastructure

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import com.ingenierosweb.jumper.application.ObservationWindow

/** Independent durable windows for OBD and energy. Presence duplicates cannot rearm them. */
class ObservationLeaseStore(context: Context, private val lane: String = "obd",
    private val elapsed: () -> Long = SystemClock::elapsedRealtime,
    private val epoch: () -> Long = System::currentTimeMillis,
    private val bootNumber: () -> Int = { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1) }) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("observation-window", Context.MODE_PRIVATE)
    private fun boot() = bootNumber()
    private fun window(): ObservationWindow? = if (!prefs.contains("$lane.wall")) null else ObservationWindow(
        prefs.getLong("$lane.elapsed", 0), prefs.getLong("$lane.wall", 0), prefs.getInt("$lane.boot", -2))
    fun open(): Boolean = synchronized(lock) {
        window()?.open(elapsed(), epoch(), boot()) == true
    }
    fun remainingMs(): Long = synchronized(lock) { window()?.remainingMs(elapsed(), epoch(), boot()) ?: 0L }
    fun rearm() = synchronized(lock) {
        prefs.edit().putLong("$lane.elapsed", elapsed())
            .putLong("$lane.wall", epoch()).putInt("$lane.boot", boot()).commit()
    }
    /** Commit at most twice a minute for real data; never from retries or heartbeats. */
    fun realReading(atElapsedMs: Long = elapsed()) = synchronized(lock) {
        val now = elapsed()
        if (atElapsedMs < 0 || atElapsedMs > now) return@synchronized
        val old = window()
        if (old == null || old.boot != boot() || atElapsedMs - old.elapsedMs >= 30_000) {
            prefs.edit().putLong("$lane.elapsed", atElapsedMs)
                .putLong("$lane.wall", epoch() - (now - atElapsedMs)).putInt("$lane.boot", boot()).commit()
        }
    }
    fun appeared(address: String): Boolean = synchronized(lock) {
        val normalized = address.uppercase(java.util.Locale.ROOT)
        if (prefs.getString("presence", null) == normalized && prefs.getInt("presence.boot", -2) == boot()) return@synchronized false
        if (!prefs.edit().putString("presence", normalized).putInt("presence.boot", boot()).commit()) return@synchronized false
        rearm()
    }
    fun disappeared(address: String) = synchronized(lock) {
        if (prefs.getString("presence", null).equals(address, true)) prefs.edit().remove("presence").commit()
    }
    companion object { private val lock = Any() }
}
