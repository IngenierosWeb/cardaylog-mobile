package com.ingenierosweb.jumper.infrastructure

import com.ingenierosweb.jumper.domain.Vehicle

/** Resolve an original by its full documentary path and, when available, its content hash. */
internal fun resolveHistoryAttachment(vehicle: Vehicle, path: String, sha256: String?,
    remote: List<RemoteVehicleDocument>, local: List<LocalVehicleDocument>): Pair<String, String>? {
    if (path.isBlank() || '\\' in path || path.split('/').any { it == "." || it == ".." }) return null
    if ('/' !in path && sha256 == null) return null
    val matches = remote.filter { document -> document.matches(vehicle) &&
        (document.path == path || document.path.endsWith("/$path")) &&
        (sha256 == null || document.generation == sha256) }
        .distinctBy { it.generation }
    if (matches.size == 1) return matches.single().let { it.key to it.originalName }
    if (matches.size > 1 || sha256 == null) return null
    // A locally imported copy has no dossier directory; only a matching content hash can prove its identity.
    return local.filter { it.sha256 == sha256 }.distinctBy { it.sha256 }.singleOrNull()?.let { it.sha256 to it.originalName }
}
