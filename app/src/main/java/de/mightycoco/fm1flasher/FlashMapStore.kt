package de.mightycoco.fm1flasher

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Stores the last known map in app-private storage, never on the FM-1 itself. */
internal class FlashMapStore(context: Context) {
    private val file = File(context.filesDir, "flash-map.json")

    fun save(snapshot: FlashMapSnapshot) {
        val json = JSONObject()
            .put("version", 1)
            .put("chipName", snapshot.chipName)
            .put("capacityBytes", snapshot.capacityBytes)
            .put("sectorSizeBytes", snapshot.sectorSizeBytes)
            .put("savedAtMillis", System.currentTimeMillis())
            .put("sectors", JSONArray().apply {
                snapshot.sectors.forEach { sector ->
                    put(JSONObject()
                        .put("index", sector.index)
                        .put("region", sector.region.name)
                        .put("status", sector.status.name))
                }
            })
        val temporary = File(file.parentFile, file.name + ".tmp")
        temporary.writeText(json.toString())
        if (file.exists() && !file.delete()) {
            temporary.delete()
            error("Could not replace the saved flash map.")
        }
        check(temporary.renameTo(file)) { "Could not save the flash map." }
    }

    fun load(): FlashMapSnapshot? = runCatching {
        if (!file.isFile) return null
        val json = JSONObject(file.readText())
        require(json.optInt("version") == 1)
        val sectorsJson = json.getJSONArray("sectors")
        val sectors = (0 until sectorsJson.length()).map { index ->
            val item = sectorsJson.getJSONObject(index)
            FlashSector(
                index = item.getInt("index"),
                region = FlashRegion.valueOf(item.getString("region")),
                status = FlashSectorStatus.valueOf(item.getString("status"))
            )
        }
        FlashMapSnapshot(
            chipName = json.getString("chipName"),
            capacityBytes = json.getLong("capacityBytes"),
            sectorSizeBytes = json.getInt("sectorSizeBytes"),
            sectors = sectors,
            savedAtMillis = json.getLong("savedAtMillis")
        )
    }.getOrNull()

    fun clear() {
        file.delete()
    }
}
