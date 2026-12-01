package com.ingenierosweb.jumper.infrastructure

import com.ingenierosweb.jumper.domain.TripPhase
import com.ingenierosweb.jumper.domain.TripTimingSnapshot
import org.json.JSONObject

internal object TripTimingJson {
    fun encode(timing: TripTimingSnapshot): JSONObject = JSONObject()
        .put("moving_seconds", timing.movingSeconds).put("idle_seconds", timing.idleSeconds)
        .put("stopped_seconds", timing.stoppedSeconds).put("unknown_seconds", timing.unknownSeconds)
        .put("phase", timing.phase.name)

    fun decode(json: JSONObject?): TripTimingSnapshot? {
        if (json == null) return null
        fun seconds(key: String) = json.optDouble(key, 0.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
        return TripTimingSnapshot(seconds("moving_seconds"), seconds("idle_seconds"), seconds("stopped_seconds"),
            seconds("unknown_seconds"), runCatching { TripPhase.valueOf(json.optString("phase")) }.getOrDefault(TripPhase.UNKNOWN))
    }
}
