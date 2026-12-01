package com.ingenierosweb.jumper.presentation

import androidx.compose.runtime.staticCompositionLocalOf
import com.ingenierosweb.jumper.application.MapTileSource

internal val LocalMapTileSource = staticCompositionLocalOf<MapTileSource> { MapTileSource { null } }
