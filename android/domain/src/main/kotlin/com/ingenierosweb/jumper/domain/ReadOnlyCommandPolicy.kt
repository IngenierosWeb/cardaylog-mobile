package com.ingenierosweb.jumper.domain

object ReadOnlyCommandPolicy {
    fun isAllowed(command: String, vinAccess: VinAccess? = null,
        identificationProfile: VehicleProfile? = null, faultTargetHeader: String? = null): Boolean = when {
        faultTargetHeader != null -> vinAccess == null && identificationProfile == null && UdsFaultProtocol.responseEcu(faultTargetHeader) != null &&
            (command.uppercase(java.util.Locale.ROOT).filterNot(Char::isWhitespace) == faultTargetHeader.uppercase(java.util.Locale.ROOT).filterNot(Char::isWhitespace) || UdsFaultProtocol.isAllowed(command) || UdsEcuIdentityProtocol.isAllowed(command))
        vinAccess != null -> VinReadProtocol.isAllowed(command, vinAccess)
        identificationProfile != null -> command.uppercase(java.util.Locale.ROOT).filterNot(Char::isWhitespace) != "ATSP0" &&
            EcuIdentificationProtocol.isAllowed(command, identificationProfile)
        else -> StandardObdProtocol.isAllowed(command) || ObdDataProtocol.isAllowed(command) || UdsFaultProtocol.isAllowed(command)
    }

    fun matches(command: String, response: String, vinAccess: VinAccess? = null,
        identificationProfile: VehicleProfile? = null, faultTargetHeader: String? = null): Boolean =
        if (!isAllowed(command, vinAccess, identificationProfile, faultTargetHeader)) false else when {
            faultTargetHeader != null -> if (UdsFaultProtocol.isAllowed(command)) {
                UdsFaultProtocol.matches(command, response, UdsFaultProtocol.responseEcu(faultTargetHeader))
            } else if (UdsEcuIdentityProtocol.isAllowed(command)) {
                UdsEcuIdentityProtocol.matches(command, response, requireNotNull(UdsFaultProtocol.responseEcu(faultTargetHeader)))
            } else {
                val lines = response.uppercase(java.util.Locale.ROOT).replace('>', '\n').split('\r', '\n').map(String::trim).filter(String::isNotEmpty)
                lines.isNotEmpty() && lines.all { it == "OK" || it.filterNot(Char::isWhitespace) == faultTargetHeader.uppercase(java.util.Locale.ROOT).filterNot(Char::isWhitespace) } && "OK" in lines
            }
            vinAccess != null -> VinReadProtocol.matches(command, response, vinAccess)
            identificationProfile != null -> EcuIdentificationProtocol.matches(command, response, identificationProfile)
            StandardObdProtocol.isAllowed(command) -> StandardObdProtocol.matches(command, response)
            ObdDataProtocol.isAllowed(command) -> ObdDataProtocol.matches(command, response)
            UdsFaultProtocol.isAllowed(command) -> UdsFaultProtocol.matches(command, response)
            else -> false
        }
}
