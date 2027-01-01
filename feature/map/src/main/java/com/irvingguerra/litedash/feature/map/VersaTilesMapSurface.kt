package com.irvingguerra.litedash.feature.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.BlurMaskFilter
import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillExtrusionLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.PropertyFactory.fillExtrusionBase
import org.maplibre.android.style.layers.PropertyFactory.fillExtrusionColor
import org.maplibre.android.style.layers.PropertyFactory.fillExtrusionHeight
import org.maplibre.android.style.layers.PropertyFactory.fillExtrusionOpacity
import org.maplibre.android.style.layers.PropertyFactory.circleColor
import org.maplibre.android.style.layers.PropertyFactory.circleRadius
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeColor
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeWidth
import org.maplibre.android.style.layers.PropertyFactory.iconAllowOverlap
import org.maplibre.android.style.layers.PropertyFactory.iconIgnorePlacement
import org.maplibre.android.style.layers.PropertyFactory.iconImage
import org.maplibre.android.style.layers.PropertyFactory.iconRotate
import org.maplibre.android.style.layers.PropertyFactory.iconPitchAlignment
import org.maplibre.android.style.layers.PropertyFactory.iconRotationAlignment
import org.maplibre.android.style.layers.PropertyFactory.iconSize
import org.maplibre.android.style.layers.PropertyFactory.lineColor
import org.maplibre.android.style.layers.PropertyFactory.lineWidth
import org.maplibre.android.style.sources.GeoJsonSource

private const val ROUTE_SOURCE = "litedash-route-source"
private const val ROUTE_LAYER = "litedash-route-line"
private const val POSITION_SOURCE = "litedash-position-source"
private const val POSITION_LAYER = "litedash-position-arrow"
private const val POSITION_IMAGE = "litedash-gps-arrow"
private const val VEHICLE_SOURCE = "litedash-vehicle-source"
private const val VEHICLE_LAYER = "litedash-vehicle-icon"
private const val VEHICLE_IMAGE = "litedash-vehicle-image"
private const val DESTINATION_SOURCE = "litedash-destination-source"
private const val DESTINATION_LAYER = "litedash-destination-pin"
private const val GPS_CAMERA_TOP_PADDING_RATIO = 0.30f
private const val GPS_ARROW_ICON_SCALE = 0.68f

/**
 * VersaTiles-native renderer. Basemap, overlays, camera gestures and offline regions are owned
 * by MapLibre; this surface never reads or writes the OpenMaps tile store.
 *
 * Route coordinates arrive as alternating latitude/longitude integer microdegrees.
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
    speedKmh: Float? = null,
    steadyHeading: Boolean = true,
    onCameraChanged: ((Double, Double, Double, Double, Double) -> Unit)? = null,
) {
    val latestCameraCallback = rememberUpdatedState(onCameraChanged)
    val smoothed = rememberSmoothedGpsPosition(latitude, longitude, bearing.toFloat(), speedKmh, steadyHeading = steadyHeading)
    val shownLatitude = smoothed.latitude
    val shownLongitude = smoothed.longitude
    val shownBearing = smoothed.bearing?.toDouble() ?: bearing
    val autoFollowAfterIdle = remember { mutableStateOf(false) }
    val resumeFollowPending = remember { mutableStateOf(false) }
    val userGestureActive = remember { mutableStateOf(false) }
    // Stop GPS recentering as soon as a native gesture starts, not only after its idle callback.
    val shouldFollowPosition = followPosition && (!userGestureActive.value || autoFollowAfterIdle.value)
    val effectiveCameraLatitude = if (shouldFollowPosition) shownLatitude else cameraLatitude
    val effectiveCameraLongitude = if (shouldFollowPosition) shownLongitude else cameraLongitude
    val context = LocalContext.current
    val lifecycleOwner = context.findLifecycleOwner()
    val mapRef = remember { mutableStateOf<MapLibreMap?>(null) }
    val appliedStyle = remember { mutableStateOf(styleUri) }
    val styleReady = remember { mutableStateOf(false) }
    val cameraKey = remember { mutableStateOf<String?>(null) }

    // Serialize route geometry only when the route changes, not on each GPS update.
    val routeGeoJson = remember(routePoints) { routeCollection(routePoints) }
    val positionGeoJson = remember(shownLatitude, shownLongitude, showPosition, vehicleBitmap) {
        if (showPosition && vehicleBitmap == null) pointCollection(shownLatitude, shownLongitude) else emptyPointCollection()
    }
    val vehicleGeoJson = remember(shownLatitude, shownLongitude, vehicleBitmap, vehicleBearing, shownBearing) {
        if (vehicleBitmap != null) vehiclePointCollection(shownLatitude, shownLongitude, shownBearing) else emptyPointCollection()
    }
    val destinationGeoJson = remember(destination) {
        destination?.let { pointCollection(it.first, it.second) } ?: emptyPointCollection()
    }
    val latestOverlay = rememberUpdatedState(
        OverlayPayload(
            routeGeoJson = routeGeoJson,
            positionGeoJson = positionGeoJson,
            vehicleGeoJson = vehicleGeoJson,
            destinationGeoJson = destinationGeoJson,
            vehicleBitmap = vehicleBitmap,
            vehicleBearing = shownBearing,
        ),
    )

    val mapView = remember(context) {
        MapLibre.getInstance(context.applicationContext)
        MapView(context).apply {
            val nativeMapView = this
            onCreate(Bundle())
            getMapAsync { map ->
                mapRef.value = map
                map.uiSettings.isScrollGesturesEnabled = interactive
                map.uiSettings.isZoomGesturesEnabled = interactive
                map.uiSettings.isRotateGesturesEnabled = interactive
                map.uiSettings.isTiltGesturesEnabled = interactive
                map.addOnCameraMoveStartedListener { reason ->
                    val userGesture = reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE
                    userGestureActive.value = userGesture
                    if (userGesture) {
                        // A new drag cancels the previous idle countdown and temporarily suspends GPS follow.
                        resumeFollowPending.value = false
                        autoFollowAfterIdle.value = false
                    }
                }
                // The native SDK defaults to a 60-degree maximum pitch. Set it explicitly
                // so the 3D setting is not silently clamped by the camera constraint.
                map.setMaxPitchPreference(60.0)
                // Shift the visible camera center downward so the GPS marker sits below screen center.
                val applyGpsCameraPadding = {
                    val height = nativeMapView.height
                    if (height > 0) map.setPadding(0, (height * GPS_CAMERA_TOP_PADDING_RATIO).toInt(), 0, 0)
                }
                nativeMapView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> applyGpsCameraPadding() }
                applyGpsCameraPadding()
                map.addOnCameraIdleListener {
                    if (interactive && userGestureActive.value) {
                        val position = map.cameraPosition
                        position.target?.let { target ->
                            latestCameraCallback.value?.invoke(
                                target.latitude,
                                target.longitude,
                                position.zoom,
                                position.bearing,
                                position.tilt,
                            )
                        }
                    }
                    if (interactive && userGestureActive.value) resumeFollowPending.value = true
                    userGestureActive.value = false
                }
                map.setStyle(Style.Builder().fromUri(styleUri)) { style ->
                    style.addImage(POSITION_IMAGE, createGpsArrowBitmap())
                    installOverlayLayers(style, latestOverlay.value.vehicleBitmap)
                    installVersaTiles3dBuildings(style)
                    applyOverlays(style, latestOverlay.value)
                    styleReady.value = true
                    map.cameraPosition = camera(effectiveCameraLatitude, effectiveCameraLongitude, zoom, bearing, tilt)
                    cameraKey.value = cameraSignature(effectiveCameraLatitude, effectiveCameraLongitude, zoom, bearing, tilt) + "|true"
                }
            }
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { mapView },
        update = {
            val map = mapRef.value ?: return@AndroidView
            // Camera following is driven by the GPS effect below. Keep AndroidView.update
            // focused on style changes so a native view rebind cannot leave the camera stale.
            if (appliedStyle.value != styleUri) {
                appliedStyle.value = styleUri
                styleReady.value = false
                map.setStyle(Style.Builder().fromUri(styleUri)) { style ->
                    style.addImage(POSITION_IMAGE, createGpsArrowBitmap())
                    installOverlayLayers(style, latestOverlay.value.vehicleBitmap)
                    installVersaTiles3dBuildings(style)
                    applyOverlays(style, latestOverlay.value)
                    styleReady.value = true
                    if (shouldFollowPosition) map.cameraPosition = camera(effectiveCameraLatitude, effectiveCameraLongitude, zoom, bearing, tilt)
                }
            }
        },
    )

    // Resume GPS follow five seconds after the last completed user gesture. A new gesture
    // clears resumeFollowPending, cancelling and restarting this countdown.
    LaunchedEffect(resumeFollowPending.value) {
        if (resumeFollowPending.value) {
            delay(5_000)
            autoFollowAfterIdle.value = true
            resumeFollowPending.value = false
        }
    }

    // Keep the native MapLibre camera subscribed to every smoothed GPS fix. AndroidView.update
    // is not a reliable GPS observer on its own when the native view is retained/rebound.
    // When the user drags the map, followPosition becomes false and this effect stops moving it.
    LaunchedEffect(
        mapRef.value,
        effectiveCameraLatitude,
        effectiveCameraLongitude,
        zoom,
        bearing,
        tilt,
        shouldFollowPosition,
        styleReady.value,
    ) {
        val map = mapRef.value
        if (map != null && styleReady.value && shouldFollowPosition) {
            val key = cameraSignature(effectiveCameraLatitude, effectiveCameraLongitude, zoom, bearing, tilt) + "|true"
            if (cameraKey.value != key) {
                map.cameraPosition = camera(effectiveCameraLatitude, effectiveCameraLongitude, zoom, bearing, tilt)
                cameraKey.value = key
            }
        }
    }

    LaunchedEffect(routeGeoJson, styleUri, styleReady.value) {
        if (styleReady.value) {
            mapRef.value?.style?.getSourceAs<GeoJsonSource>(ROUTE_SOURCE)?.setGeoJson(routeGeoJson)
        }
    }
    LaunchedEffect(positionGeoJson, shownBearing, styleUri, styleReady.value) {
        if (styleReady.value) {
            mapRef.value?.style?.let { style ->
                style.getSourceAs<GeoJsonSource>(POSITION_SOURCE)?.setGeoJson(positionGeoJson)
                // The arrow bitmap points north (0°); rotate it with the smoothed GPS heading.
                // Map alignment keeps that heading in map coordinates while the camera follows it.
                style.getLayerAs<SymbolLayer>(POSITION_LAYER)?.setProperties(iconRotate(shownBearing.toFloat()))
            }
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
    val vehicleGeoJson: String,
    val destinationGeoJson: String,
    val vehicleBitmap: Bitmap?,
    val vehicleBearing: Double,
)

private fun createGpsArrowBitmap(): Bitmap {
    val size = 96
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val arrow = Path().apply {
        moveTo(size * 0.5f, size * 0.08f)
        lineTo(size * 0.88f, size * 0.88f)
        lineTo(size * 0.5f, size * 0.68f)
        lineTo(size * 0.12f, size * 0.88f)
        close()
    }
    val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.rgb(28, 133, 255)
        maskFilter = BlurMaskFilter(15f, BlurMaskFilter.Blur.NORMAL)
        style = Paint.Style.FILL
    }
    canvas.drawPath(arrow, glow)
    val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 7f
        strokeJoin = Paint.Join.ROUND
    }
    canvas.drawPath(arrow, outline)
    val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.rgb(35, 139, 255)
        style = Paint.Style.FILL
    }
    canvas.drawPath(arrow, fill)
    return bitmap
}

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
    if (style.getSource(VEHICLE_SOURCE) == null) {
        style.addSource(GeoJsonSource(VEHICLE_SOURCE, emptyPointCollection()))
    }
    if (style.getSource(DESTINATION_SOURCE) == null) {
        style.addSource(GeoJsonSource(DESTINATION_SOURCE, emptyPointCollection()))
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
            SymbolLayer(POSITION_LAYER, POSITION_SOURCE).withProperties(
                iconImage(POSITION_IMAGE),
                iconSize(GPS_ARROW_ICON_SCALE),
                iconRotate(0.0f),
                iconAllowOverlap(true),
                iconIgnorePlacement(true),
                iconPitchAlignment("map"),
                iconRotationAlignment("map"),
            ),
        )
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
    val destination = style.getSourceAs<GeoJsonSource>(DESTINATION_SOURCE) ?: return
    route.setGeoJson(payload.routeGeoJson)
    position.setGeoJson(payload.positionGeoJson)
    vehicle.setGeoJson(payload.vehicleGeoJson)
    destination.setGeoJson(payload.destinationGeoJson)
    style.getLayerAs<SymbolLayer>(VEHICLE_LAYER)?.setProperties(iconRotate(payload.vehicleBearing.toFloat()))
}

/** Converts LiteDash's microdegree latitude/longitude pairs to GeoJSON longitude/latitude order. */
internal fun routeCollection(points: IntArray?): String {
    if (points == null || points.size < 4) return emptyLineCollection()
    val coordinates = JSONArray()
    var i = 0
    while (i + 1 < points.size) {
        coordinates.put(
            JSONArray()
                .put(points[i + 1] / 1_000_000.0)
                .put(points[i] / 1_000_000.0),
        )
        i += 2
    }
    if (coordinates.length() < 2) return emptyLineCollection()
    return JSONObject()
        .put("type", "FeatureCollection")
        .put(
            "features",
            JSONArray().put(
                JSONObject()
                    .put("type", "Feature")
                    .put("properties", JSONObject())
                    .put(
                        "geometry",
                        JSONObject().put("type", "LineString").put("coordinates", coordinates),
                    ),
            ),
        )
        .toString()
}

private fun vehiclePointCollection(latitude: Double, longitude: Double, bearing: Double): String =
    JSONObject()
        .put("type", "FeatureCollection")
        .put(
            "features",
            JSONArray().put(
                JSONObject()
                    .put("type", "Feature")
                    .put("properties", JSONObject().put("bearing", bearing))
                    .put(
                        "geometry",
                        JSONObject().put("type", "Point").put("coordinates", JSONArray().put(longitude).put(latitude)),
                    ),
            ),
        )
        .toString()

private fun pointCollection(latitude: Double, longitude: Double): String =
    JSONObject()
        .put("type", "FeatureCollection")
        .put(
            "features",
            JSONArray().put(
                JSONObject()
                    .put("type", "Feature")
                    .put("properties", JSONObject())
                    .put(
                        "geometry",
                        JSONObject().put("type", "Point").put("coordinates", JSONArray().put(longitude).put(latitude)),
                    ),
            ),
        )
        .toString()

private fun emptyLineCollection(): String = """{"type":"FeatureCollection","features":[]}"""
private fun emptyPointCollection(): String = """{"type":"FeatureCollection","features":[]}"""

/**
 * VersaTiles publishes Shortbread vector tiles with the optional 3D-building attributes.
 * Its stock palettes draw building footprints in 2D, so add a native extrusion layer.
 */
private fun installVersaTiles3dBuildings(style: Style) {
    if (style.getSource("versatiles-shortbread") == null || style.getLayer("litedash-buildings-3d") != null) return
    val layer = FillExtrusionLayer("litedash-buildings-3d", "versatiles-shortbread").apply {
        sourceLayer = "buildings"
        minZoom = 14f
        setProperties(
            fillExtrusionColor("#c9c8c1"),
            fillExtrusionHeight(Expression.coalesce(Expression.get("height"), Expression.literal(5))),
            fillExtrusionBase(Expression.coalesce(Expression.get("min_height"), Expression.literal(0))),
            fillExtrusionOpacity(0.96f),
        )
    }
    val firstSymbol = style.layers.firstOrNull { it is SymbolLayer }
    if (firstSymbol != null) style.addLayerBelow(layer, firstSymbol.id) else style.addLayer(layer)
}

private fun cameraSignature(latitude: Double, longitude: Double, zoom: Double, bearing: Double, tilt: Double): String =
    listOf(latitude, longitude, zoom, bearing, tilt).joinToString("|")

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
    // MapLibre Native Android currently supports a maximum pitch of 60 degrees.
    .tilt(tilt.coerceIn(0.0, 60.0))
    .build()

private tailrec fun Context.findLifecycleOwner(): LifecycleOwner? = when (this) {
    is LifecycleOwner -> this
    is android.content.ContextWrapper -> baseContext.findLifecycleOwner()
    else -> null
}
