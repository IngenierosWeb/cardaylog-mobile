package com.ingenierosweb.jumper.application

data class MapTile(val bytes: ByteArray)
fun interface MapTileSource { fun load(url: String): MapTile? }
