package com.ingenierosweb.jumper.infrastructure

import android.os.Process
import com.ingenierosweb.jumper.BuildConfig
import org.json.JSONObject
import java.io.File
import java.time.Instant

/** Last states and last stop/failure are retained, without messages, paths, credentials or a logging loop. */
internal class UploadLifecycleStatus(private val file: File) {
    @Synchronized fun record(component: String, event: String, reason: Int? = null, failureClass: String? = null, jobId: Int? = null) {
        require(component in setOf("foreground", "job", "network", "runtime"))
        require(event.matches(Regex("[a-z_]{1,48}")))
        val previous = runCatching { cloudReadCommitted(file) }.getOrElse { JSONObject() }
        val states = previous.optJSONObject("components") ?: JSONObject()
        val current = states.optJSONObject(component)
        if (previous.optInt("pid") == Process.myPid() && current != null && current.optString("event") == event &&
            current.opt("reason") == (reason ?: JSONObject.NULL) && current.opt("failure_class") == (failureClass ?: JSONObject.NULL)) return
        val row = JSONObject().put("utc", Instant.now().toString()).put("event", event)
            .put("pid", Process.myPid()).put("job_id", jobId ?: JSONObject.NULL)
            .put("reason", reason ?: JSONObject.NULL).put("failure_class", failureClass?.takeIf { it.matches(Regex("[A-Za-z0-9_$]{1,96}")) } ?: JSONObject.NULL)
        states.put(component, row)
        if (event in setOf("cancelled", "timeout", "stopped", "destroyed", "deferred", "failed", "start_rejected"))
            previous.put("last_stop_or_failure", JSONObject(row.toString()).put("component", component))
        cloudWrite(file, previous.put("schema_version", 1).put("utc", row.getString("utc"))
            .put("pid", Process.myPid()).put("version", BuildConfig.VERSION_NAME).put("version_code", BuildConfig.VERSION_CODE)
            .put("components", states))
        // This status is sent with genuine queued work; it does not schedule uploads of itself.
    }
}
