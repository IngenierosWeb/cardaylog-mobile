package com.ingenierosweb.jumper.infrastructure

import java.util.Locale

// Android's Bluetooth address validation requires uppercase hexadecimal letters.
internal fun normalizeBluetoothAddress(address: String): String = address.trim().uppercase(Locale.ROOT)
