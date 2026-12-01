package com.ingenierosweb.jumper.application

data class PresenceRegistration(val address: String, val registered: Boolean, val detail: String? = null)

data class BackgroundEnvironment(
    val autoEnabled: Boolean,
    val paused: Boolean,
    val adapterLinked: Boolean,
    val associated: Boolean,
    val bluetoothPermission: Boolean,
    val bluetoothEnabled: Boolean,
    val fineLocation: Boolean,
    val backgroundLocation: Boolean,
    val locationEnabled: Boolean,
    val notificationsEnabled: Boolean,
    val batteryUnrestricted: Boolean,
    val presenceRegistered: Boolean = false,
    val presenceIssue: String? = null,
)

enum class BackgroundRequirement {
    AUTO_ENABLE, RESUME, PAIR, OBSERVATION, BLUETOOTH, LOCATION_PERMISSION,
    BACKGROUND_LOCATION, LOCATION_SERVICE, NOTIFICATIONS, BATTERY,
}

enum class BackgroundStatus { BLOCKED, WARNING, READY }

data class BackgroundCheck(
    val requirement: BackgroundRequirement,
    val label: String,
    val detail: String,
    val status: BackgroundStatus,
    val action: BackgroundRequirement? = null,
)

data class BackgroundReadinessReport(val checks: List<BackgroundCheck>) {
    val canObserveInBackground: Boolean get() = checks.none { it.status == BackgroundStatus.BLOCKED }
}

object BackgroundReadiness {
    fun evaluate(environment: BackgroundEnvironment): BackgroundReadinessReport = with(environment) {
        BackgroundReadinessReport(listOf(
            check(BackgroundRequirement.AUTO_ENABLE, "Inicio automático", autoEnabled,
                "Activado para observar al detectar el adaptador.",
                "Actívalo para observar sin abrir la aplicación."),
            check(BackgroundRequirement.RESUME, "Observación", !paused,
                "La observación no está pausada.",
                "Pausa voluntaria: no se reintentará hasta que reanudes."),
            check(BackgroundRequirement.PAIR, "Asociación del adaptador", adapterLinked && associated,
                "Asociado; esto no despierta una radio apagada.",
                if (!adapterLinked) "Vincula el adaptador que utilizarás."
                else "El adaptador guardado necesita asociación con Android para detectar su presencia."),
            check(BackgroundRequirement.OBSERVATION, "Detección de presencia", adapterLinked && associated && presenceRegistered,
                "Android ha aceptado detectar este adaptador; su radio debe estar disponible.",
                when {
                    !adapterLinked || !associated -> "Primero vincula el adaptador para poder detectar su presencia."
                    !presenceIssue.isNullOrBlank() -> presenceIssue
                    else -> "La detección de este adaptador todavía no está registrada en Android."
                }),
            check(BackgroundRequirement.BLUETOOTH, "Bluetooth", bluetoothPermission && bluetoothEnabled,
                "Permisos concedidos y Bluetooth encendido.",
                if (!bluetoothPermission) "Faltan permisos de conexión o búsqueda Bluetooth."
                else "Bluetooth está apagado. Enciéndelo para encontrar el adaptador."),
            check(BackgroundRequirement.LOCATION_PERMISSION, "Ubicación precisa", fineLocation,
                "Permiso preciso concedido para guardar el recorrido.",
                "Concede ubicación precisa para registrar el recorrido GPS."),
            check(BackgroundRequirement.BACKGROUND_LOCATION, "Ubicación siempre", backgroundLocation,
                "Permitida cuando la aplicación está oculta.",
                "Para iniciar con la aplicación oculta, concede primero ubicación precisa y después «Permitir siempre» en ajustes."),
            check(BackgroundRequirement.LOCATION_SERVICE, "GPS del móvil", locationEnabled,
                "Ubicación y proveedor GPS habilitados; todavía se necesita una posición válida.",
                "Activa la ubicación y el GPS del móvil para guardar el recorrido."),
            check(BackgroundRequirement.NOTIFICATIONS, "Notificaciones", notificationsEnabled,
                "Permitidas para mostrar el estado del servicio.",
                "Permítelas para ver el estado. Android puede mantener el servicio sin mostrarlas en el panel de notificaciones.",
                blocking = false),
            check(BackgroundRequirement.BATTERY, "Ahorro de batería", batteryUnrestricted,
                "Exenta de optimización de Android; el fabricante aún puede limitar el servicio.",
                "Se recomienda quitar la optimización de batería. El fabricante aún puede limitar el servicio.",
                blocking = false),
        ))
    }

    private fun check(requirement: BackgroundRequirement, label: String, satisfied: Boolean,
                      readyDetail: String, missingDetail: String, blocking: Boolean = true) = BackgroundCheck(
        requirement, label, if (satisfied) readyDetail else missingDetail,
        when {
            satisfied -> BackgroundStatus.READY
            blocking -> BackgroundStatus.BLOCKED
            else -> BackgroundStatus.WARNING
        },
        if (satisfied) null else requirement,
    )
}
