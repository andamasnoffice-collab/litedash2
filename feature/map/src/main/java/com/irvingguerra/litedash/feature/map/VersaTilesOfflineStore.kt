package com.irvingguerra.litedash.feature.map

import android.content.Context
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.offline.OfflineRegion
import org.maplibre.android.offline.OfflineRegionStatus
import org.maplibre.android.offline.OfflineTilePyramidRegionDefinition
import org.json.JSONObject

/**
 * Persistent VersaTiles offline-region operations.
 *
 * Regions are stored in MapLibre's offline database and are intentionally not
 * tied to the bounded ambient cache used for ordinary online browsing.
 */
class VersaTilesOfflineStore(context: Context) {
    private val appContext = context.applicationContext
    private val manager: OfflineManager = OfflineManager.getInstance(appContext)

    data class Progress(
        val completedResources: Long,
        val requiredResources: Long,
        val completedBytes: Long,
        val isComplete: Boolean,
    ) {
        val fraction: Float
            get() = if (requiredResources <= 0L) 0f
            else (completedResources.toFloat() / requiredResources).coerceIn(0f, 1f)
    }

    data class RegionInfo(
        val id: Long,
        val name: String,
        val isComplete: Boolean,
        val completedResources: Long,
        val requiredResources: Long,
        val completedBytes: Long,
        val isActive: Boolean,
    )

    fun createRegion(
        name: String,
        north: Double,
        east: Double,
        south: Double,
        west: Double,
        minZoom: Double = 5.0,
        maxZoom: Double = 16.0,
        styleUri: String = VERSATILES_STYLE_URL,
        onCreated: (Long) -> Unit,
        onProgress: (Progress) -> Unit = {},
        onFailure: (String) -> Unit,
    ) {
        require(name.isNotBlank()) { "Nama wilayah wajib diisi." }
        require(north in -85.0..85.0 && south in -85.0..85.0 && north >= south) {
            "Batas lintang wilayah tidak valid."
        }
        require(east in -180.0..180.0 && west in -180.0..180.0 && east >= west) {
            "Batas bujur wilayah tidak valid dan tidak boleh melintasi garis tanggal."
        }
        require(minZoom >= 0.0 && maxZoom >= minZoom) { "Rentang zoom tidak valid." }

        val bounds = LatLngBounds.from(north, east, south, west)
        val definition = OfflineTilePyramidRegionDefinition(
            VERSATILES_STYLE_URL,
            bounds,
            minZoom,
            maxZoom,
            appContext.resources.displayMetrics.density,
        )
        val metadata = JSONObject()
            .put("name", name.trim())
            .put("provider", "versatiles")
            .put("style", styleUri)
            .toString()
            .toByteArray(Charsets.UTF_8)

        manager.createOfflineRegion(definition, metadata, object : OfflineManager.CreateOfflineRegionCallback {
            override fun onCreate(region: OfflineRegion) {
                region.setDeliverInactiveMessages(true)
                region.setObserver(object : OfflineRegion.OfflineRegionObserver {
                    override fun onStatusChanged(status: OfflineRegionStatus) {
                        onProgress(
                            Progress(
                                completedResources = status.completedResourceCount,
                                requiredResources = status.requiredResourceCount,
                                completedBytes = status.completedResourceSize,
                                isComplete = status.isComplete,
                            ),
                        )
                    }

                    override fun onError(error: org.maplibre.android.offline.OfflineRegionError) {
                        onFailure(error.message.ifBlank { "Gagal mengunduh wilayah offline." })
                    }

                    override fun mapboxTileCountLimitExceeded(limit: Long) {
                        onFailure("Batas jumlah tile offline MapLibre tercapai ($limit). Perkecil wilayah atau rentang zoom.")
                    }
                })
                region.setDownloadState(OfflineRegion.STATE_ACTIVE)
                onCreated(region.id)
            }

            override fun onError(error: String) {
                onFailure(error)
            }
        })
    }

    fun listRegions(onResult: (List<RegionInfo>) -> Unit, onFailure: (String) -> Unit) {
        manager.listOfflineRegions(object : OfflineManager.ListOfflineRegionsCallback {
            override fun onList(regions: Array<OfflineRegion>?) {
                val availableRegions = regions.orEmpty().filter(::isVersaTilesRegion)
                if (availableRegions.isEmpty()) {
                    onResult(emptyList())
                    return
                }
                val results = mutableListOf<RegionInfo>()
                var remaining = availableRegions.size
                availableRegions.forEach { region ->
                    val metadata = readMetadata(region).optString("name", "Wilayah ${region.id}")
                    region.getStatus(object : OfflineRegion.OfflineRegionStatusCallback {
                        override fun onStatus(status: OfflineRegionStatus?) {
                            if (status != null) results += RegionInfo(
                                id = region.id,
                                name = metadata,
                                isComplete = status.isComplete,
                                completedResources = status.completedResourceCount,
                                requiredResources = status.requiredResourceCount,
                                completedBytes = status.completedResourceSize,
                                isActive = status.downloadState == OfflineRegion.STATE_ACTIVE,
                            )
                            remaining--
                            if (remaining == 0) onResult(results.sortedBy { it.name.lowercase() })
                        }

                        override fun onError(error: String?) {
                            remaining--
                            if (remaining == 0) onResult(results.sortedBy { it.name.lowercase() })
                        }
                    })
                }
            }

            override fun onError(error: String) {
                onFailure(error)
            }
        })
    }

    fun pause(regionId: Long, onError: (String) -> Unit = {}) =
        updateRegion(regionId, OfflineRegion.STATE_INACTIVE, onError)

    fun resume(regionId: Long, onError: (String) -> Unit = {}) =
        updateRegion(regionId, OfflineRegion.STATE_ACTIVE, onError)

    fun delete(regionId: Long, onDeleted: () -> Unit, onFailure: (String) -> Unit) {
        manager.listOfflineRegions(object : OfflineManager.ListOfflineRegionsCallback {
            override fun onList(regions: Array<OfflineRegion>?) {
                val region = regions.orEmpty().firstOrNull { it.id == regionId && isVersaTilesRegion(it) }
                if (region == null) {
                    onFailure("Wilayah offline tidak ditemukan.")
                    return
                }
                region.setObserver(null)
                region.delete(object : OfflineRegion.OfflineRegionDeleteCallback {
                    override fun onDelete() = onDeleted()
                    override fun onError(error: String) = onFailure(error)
                })
            }

            override fun onError(error: String) = onFailure(error)
        })
    }

    private fun readMetadata(region: OfflineRegion): JSONObject = runCatching {
        JSONObject(String(region.metadata, Charsets.UTF_8))
    }.getOrElse { JSONObject() }

    private fun isVersaTilesRegion(region: OfflineRegion): Boolean =
        readMetadata(region).optString("provider") == "versatiles"

    private fun updateRegion(regionId: Long, state: Int, onFailure: (String) -> Unit) {
        manager.listOfflineRegions(object : OfflineManager.ListOfflineRegionsCallback {
            override fun onList(regions: Array<OfflineRegion>?) {
                val region = regions.orEmpty().firstOrNull { it.id == regionId }
                if (region == null) {
                    onFailure("Wilayah offline tidak ditemukan.")
                    return
                }
                region.setDownloadState(state)
            }

            override fun onError(error: String) = onFailure(error)
        })
    }
}
