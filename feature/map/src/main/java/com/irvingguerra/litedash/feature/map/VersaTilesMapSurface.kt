package com.irvingguerra.litedash.feature.map

import android.content.Context
import android.graphics.Bitmap
import android.os.Bundle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.layers.PropertyFactory.circleColor
import org.maplibre.android.style.layers.PropertyFactory.circleRadius
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeColor
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeWidth
import org.maplibre.android.style.layers.PropertyFactory.lineColor
import org.maplibre.android.style.layers.PropertyFactory.lineWidth
import org.maplibre.android.style.layers.PropertyFactory.iconAllowOverlap
import org.maplibre.android.style.layers.PropertyFactory.iconIgnorePlacement
import org.maplibre.android.style.layers.PropertyFactory.iconImage
import org.maplibre.android.style.layers.PropertyFactory.iconRotate
import org.maplibre.android.style.layers.PropertyFactory.iconSize
import org.maplibre.android.style.sources.GeoJsonSource
import org.json.JSONArray
import org.json.JSONObject

private const val ROUTE_SOURCE = "litedash-route-source"
private const val ROUTE_LAYER = "litedash-route-line"
private const val POSITION_SOURCE = "litedash-position-source"
private const val POSITION_LAYER = "litedash-position-dot"\nprivate const val VEHICLE_SOURCE = "litedash-vehicle-source"\nprivate const val VEHICLE_LAYER = "litedash-vehicle-icon"\nprivate const val VEHICLE_IMAGE = "litedash-vehicle-image"\nprivate const val DESTINATION_SOURCE = "litedash-destination-source"\nprivate const val DESTINATION_LAYER = "litedash-destination-pin"

/**
 * Native VersaTiles surface. All map graphics in this branch are rendered by MapLibre:
 * route and live position are GeoJSON sources owned by this style, not OpenMaps canvas overlays.
 *
 * [routePoints] stores alternating latitude/longitude values in microdegrees.
 */
@Composable
fun VersaTilesMapSurface(
    latitude: Double,
    longitude: Double,
    cameraLatitude: Double = latitude,
    cameraLongitude: Double = longitude,
    destination: Pair<Double, Double>? = null,
    zoom: Double,
    bearing: Double,
    tilt: Double,
    modifier: Modifier = Modifier,
    styleUri: String = VERSATILES_STYLE_URL,
    routePoints: IntArray? = null,
    showPosition: Boolean = true,
    followPosition: Boolean = true,
    interactive: Boolean = true,
    vehicleBitmap: Bitmap? = null,
    vehicleBearing: Double = bearing,
    onCameraChanged: ((Double, Double) -> Unit)? = null,
) {
    val latestOnCameraChanged = rememberUpdatedState(onCameraChanged)
    val context = LocalContext.current
    val lifecycleOwner = context.findLifecycleOwner()
    val mapRef = remember { mutableStateOf<MapLibreMap?>(null) }
    val appliedStyle = remember { mutableStateOf(styleUri) }
    val styleReady = remember { mutableStateOf(false) }
    val cameraKey = remember { mutableStateOf<String?>(null) }
    // Route geometry is serialized only when the route changes, not on every GPS update.
    val routeGeoJson = remember(routePoints) { routeCollection(routePoints) }
    val positionGeoJson = remember(latitude, longitude, showPosition, vehicleBitmap) {
        if (showPosition && vehicleBitmap == null) pointCollection(latitude, longitude) else emptyPointCollection()
    }
    val vehicleGeoJson = remember(latitude, longitude, vehicleBitmap, vehicleBearing) {
        if (vehicleBitmap != null) vehiclePointCollection(latitude, longitude, vehicleBearing) else emptyPointCollection()
    }
    val destinationGeoJson = remember(destination) {
        destination?.let { pointCollection(it.first, it.second) } ?: emptyPointCollection()
    }
    val latest = remember(routeGeoJson, positionGeoJson, vehicleGeoJson, destinationGeoJson, vehicleBitmap, vehicleBearing) {
        OverlayPayload(routeGeoJson, positionGeoJson, vehicleGeoJson, destinationGeoJson, vehicleBitmap, vehicleBearing)
    }
    val latestOverlay = rememberUpdatedState(latest)
    val mapView = remember(context) {
        MapLibre.getInstance(context.applicationContext)
        MapView(context).apply {
            onCreate(Bundle())
            getMapAsync { map ->
                mapRef.value = map
                map.uiSettings.isScrollGesturesEnabled = interactive
                map.uiSettings.isZoomGesturesEnabled = interactive
                map.uiSettings.isRotateGesturesEnabled = interactive
                map.uiSettings.isTiltGesturesEnabled = interactive
                map.addOnCameraIdleListener {
                    if (interactive) {
                        val target = map.cameraPosition.target
                        latestOnCameraChanged.value?.invoke(target.latitude, target.longitude)
                    }
                }
                map.setStyle(Style.Builder().fromUri(styleUri)) { style ->
                    installOverlayLayers(style, latestOverlay.value.vehicleBitmap)
                    applyOverlays(style, latestOverlay.value)
                    styleReady.value = true
                    map.cameraPosition = camera(cameraLatitude, cameraLongitude, zoom, bearing, tilt)
                    cameraKey.value = cameraSignature(cameraLatitude, cameraLongitude, zoom, bearing, tilt) + "|true"
                }
            }
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { mapView },
        update = {
            val map = mapRef.value ?: return@AndroidView
            val key = cameraSignature(cameraLatitude, cameraLongitude, zoom, bearing, tilt) + "|$followPosition"
            // Do not fight MapLibre's native pan/zoom gestures. Remember the follow transition
            // so a later recenter works even when the GPS coordinates have not changed.
            if (cameraKey.value != key) {
                if (followPosition) map.cameraPosition = camera(cameraLatitude, cameraLongitude, zoom, bearing, tilt)
                cameraKey.value = key
            }
            if (appliedStyle.value != styleUri) {
                appliedStyle.value = styleUri
                styleReady.value = false
                map.setStyle(Style.Builder().fromUri(styleUri)) { style ->
                    installOverlayLayers(style, latestOverlay.value.vehicleBitmap)
                    applyOverlays(style, latestOverlay.value)
                    styleReady.value = true
                }
            }
        },
    )

    LaunchedEffect(routeGeoJson, styleUri, styleReady.value) {
        if (styleReady.value) {
            mapRef.value?.style?.getSourceAs<GeoJsonSource>(ROUTE_SOURCE)?.setGeoJson(routeGeoJson)
        }
    }
    LaunchedEffect(positionGeoJson, styleUri, styleReady.value) {
        if (styleReady.value) {
            mapRef.value?.style?.getSourceAs<GeoJsonSource>(POSITION_SOURCE)?.setGeoJson(positionGeoJson)
        }
    }
    LaunchedEffect(destinationGeoJson, styleUri, styleReady.value) {
        if (styleReady.value) {
            mapRef.value?.style?.getSourceAs<GeoJsonSource>(DESTINATION_SOURCE)?.setGeoJson(destinationGeoJson)
        }
    }
    LaunchedEffect(vehicleGeoJson, vehicleBitmap, vehicleBearing, styleUri, styleReady.value) {
        if (styleReady.value) {
            mapRef.value?.style?.let { style ->
                ensureOverlayLayers(style, vehicleBitmap)
                style.getSourceAs<GeoJsonSource>(VEHICLE_SOURCE)?.setGeoJson(vehicleGeoJson)
                style.getLayerAs<SymbolLayer>(VEHICLE_LAYER)?.setProperties(iconRotate(vehicleBearing.toFloat()))
            }
        }
    }

    DisposableEffect(mapView, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                else -> Unit
            }
        }
        lifecycleOwner?.lifecycle?.addObserver(observer)
        onDispose {
            lifecycleOwner?.lifecycle?.removeObserver(observer)
            mapRef.value = null
            mapView.onPause()
            mapView.onStop()
            mapView.onDestroy()
        }
    }
}

private data class OverlayPayload(
    val routeGeoJson: String,
    val positionGeoJson: String,
)

private fun installOverlayLayers(style: Style, vehicleBitmap: Bitmap?) {
    ensureOverlayLayers(style, vehicleBitmap)
}

private fun ensureOverlayLayers(style: Style, vehicleBitmap: Bitmap? = null) {
    if (style.getSource(ROUTE_SOURCE) == null) {
        style.addSource(GeoJsonSource(ROUTE_SOURCE, emptyLineCollection()))
    }
    if (style.getSource(POSITION_SOURCE) == null) {
        style.addSource(GeoJsonSource(POSITION_SOURCE, emptyPointCollection()))
    }
    if (style.getLayer(ROUTE_LAYER) == null) {
        style.addLayer(
            LineLayer(ROUTE_LAYER, ROUTE_SOURCE).withProperties(
                lineColor("#2589FF"),
                lineWidth(5.0f),
            ),
        )
    }
    if (style.getLayer(POSITION_LAYER) == null) {
        style.addLayer(
            CircleLayer(POSITION_LAYER, POSITION_SOURCE).withProperties(
                circleRadius(7.0f),
                circleColor("#FFFFFF"),
                circleStrokeColor("#1769D2"),
                circleStrokeWidth(3.0f),
            ),
        )
    }
    if (style.getSource(VEHICLE_SOURCE) == null) {
        style.addSource(GeoJsonSource(VEHICLE_SOURCE, emptyPointCollection()))
    }
    if (style.getSource(DESTINATION_SOURCE) == null) {
        style.addSource(GeoJsonSource(DESTINATION_SOURCE, emptyPointCollection()))
    }
    if (style.getLayer(DESTINATION_LAYER) == null) {
        style.addLayer(
            CircleLayer(DESTINATION_LAYER, DESTINATION_SOURCE).withProperties(
                circleRadius(8.0f),
                circleColor("#FF8A00"),
                circleStrokeColor("#FFFFFF"),
                circleStrokeWidth(2.5f),
            ),
        )
    }
    if (vehicleBitmap != null) {
        runCatching {
            if (style.getImage(VEHICLE_IMAGE) != null) style.removeImage(VEHICLE_IMAGE)
            style.addImage(VEHICLE_IMAGE, vehicleBitmap)
        }
        if (style.getLayer(VEHICLE_LAYER) == null) {
            style.addLayer(
                SymbolLayer(VEHICLE_LAYER, VEHICLE_SOURCE).withProperties(
                    iconImage(VEHICLE_IMAGE),
                    iconSize(0.42f),
                    iconRotate(0.0f),
                    iconAllowOverlap(true),
                    iconIgnorePlacement(true),
                ),
            )
        }
    }
}

private fun applyOverlays(style: Style, payload: OverlayPayload) {
    val route = style.getSourceAs<GeoJsonSource>(ROUTE_SOURCE) ?: return
    val position = style.getSourceAs<GeoJsonSource>(POSITION_SOURCE) ?: return
    val vehicle = style.getSourceAs<GeoJsonSource>(VEHICLE_SOURCE) ?: return
    route.setGeoJson(payload.routeGeoJson)
    position.setGeoJson(payload.positionGeoJson)
    vehicle.setGeoJson(payload.vehicleGeoJson)
    style.getSourceAs<GeoJsonSource>(DESTINATION_SOURCE)?.setGeoJson(payload.destinationGeoJson)
    style.getLayerAs<SymbolLayer>(VEHICLE_LAYER)?.setProperties(iconRotate(payload.vehicleBearing.toFloat()))
}

internal fun routeCollection(points: IntArray?): String {
    if (points == null || points.size < 4) return emptyLineCollection()
    val coordinates = JSONArray()
    var i = 0
    while (i + 1 < points.size) {
        coordinates.put(JSONArray().put(points[i + 1] / 1_000_000.0).put(points[i] / 1_000_000.0))
        i += 2
    }
    if (coordinates.length() < 2) return emptyLineCollection()
    return JSONObject()
        .put("type", "FeatureCollection")
        .put("features", JSONArray().put(
            JSONObject()
                .put("type", "Feature")
                .put("properties", JSONObject())
                .put("geometry", JSONObject().put("type", "LineString").put("coordinates", coordinates)),
        ))
        .toString()
}

private fun vehiclePointCollection(latitude: Double, longitude: Double, bearing: Double): String =
    JSONObject()
        .put("type", "FeatureCollection")
        .put("features", JSONArray().put(
            JSONObject()
                .put("type", "Feature")
                .put("properties", JSONObject().put("bearing", bearing))
                .put("geometry", JSONObject().put("type", "Point").put("coordinates", JSONArray().put(longitude).put(latitude))),
        ))
        .toString()

private fun pointCollection(latitude: Double, longitude: Double): String =
    JSONObject()
        .put("type", "FeatureCollection")
        .put("features", JSONArray().put(
            JSONObject()
                .put("type", "Feature")
                .put("properties", JSONObject())
                .put("geometry", JSONObject().put("type", "Point").put("coordinates", JSONArray().put(longitude).put(latitude))),
        ))
        .toString()

private fun emptyLineCollection(): String =
    """{"type":"FeatureCollection","features":[]}"""

private fun emptyPointCollection(): String =
    """{"type":"FeatureCollection","features":[]}"""

private fun cameraSignature(latitude: Double, longitude: Double, zoom: Double, bearing: Double, tilt: Double): String =
    "$latitude|$longitude|$zoom|$bearing|$tilt"

private fun camera(
    latitude: Double,
    longitude: Double,
    zoom: Double,
    bearing: Double,
    tilt: Double,
): CameraPosition = CameraPosition.Builder()
    .target(LatLng(latitude, longitude))
    .zoom(zoom)
    .bearing(bearing)
    .tilt(tilt.coerceIn(0.0, 80.0))
    .build()

private tailrec fun Context.findLifecycleOwner(): LifecycleOwner? = when (this) {
    is LifecycleOwner -> this
    is android.content.ContextWrapper -> baseContext.findLifecycleOwner()
    else -> null
}
