package com.ingenierosweb.jumper.infrastructure

import android.content.Context
import android.net.Uri
import com.ingenierosweb.jumper.application.MapTile
import com.ingenierosweb.jumper.application.MapTileSource

class CachedMapTileSource(context: Context) : MapTileSource {
    private val cache = MapTileCache(context)
    override fun load(url: String): MapTile? {
        val response = cache.response(Uri.parse(url))
        return response.data?.use { stream -> if (response.statusCode == 200) MapTile(stream.readBytes()) else null }
    }
}
