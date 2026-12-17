package app.couplespace.twogether

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.edit
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.amap.api.maps.*
import com.amap.api.maps.model.*
import com.amap.api.services.core.ServiceSettings
import kotlinx.coroutines.delay
import kotlin.math.*

// Persist GPS coordinates so changing the renderer never changes EXIF or exported locations.
internal data class GeoPoint(val latitude: Double, val longitude: Double) {
    fun distanceTo(other: GeoPoint): Double {
        val a = Math.toRadians(latitude)
        val b = Math.toRadians(other.latitude)
        val d = Math.toRadians(other.longitude - longitude)
        val h = sin((a-b)/2).pow(2) + cos(a) * cos(b) * sin(d/2).pow(2)
        return 12_742_000 * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }

    fun display(context: Context): LatLng {
        val raw = LatLng(latitude, longitude)
        if (!CoordinateConverter.isAMapDataAvailable(latitude, longitude)) return raw
        return CoordinateConverter(context).from(CoordinateConverter.CoordType.GPS).coord(raw).convert() ?: raw
    }
}

internal fun LatLng.gps(context: Context): GeoPoint {
    var guess = GeoPoint(latitude, longitude)
    repeat(4) {
        val projected = guess.display(context)
        guess = GeoPoint(guess.latitude + latitude - projected.latitude, guess.longitude + longitude - projected.longitude)
    }
    return guess
}

internal fun SharedPoint.geo() = GeoPoint(latitude, longitude)

internal fun initializeMapIfAllowed(context: Context): Boolean {
    if (!BuildConfig.AMAP_CONFIGURED ||
        !context.getSharedPreferences("map", Context.MODE_PRIVATE).getBoolean("amapPrivacy", false)) return false
    MapsInitializer.updatePrivacyShow(context, true, true)
    MapsInitializer.updatePrivacyAgree(context, true)
    MapsInitializer.setProtocol(MapsInitializer.HTTPS)
    ServiceSettings.updatePrivacyShow(context, true, true)
    ServiceSettings.updatePrivacyAgree(context, true)
    return true
}

@Composable
internal fun MapPermission(content: @Composable () -> Unit) {
    val context = LocalContext.current.applicationContext
    val prefs = remember { context.getSharedPreferences("map", Context.MODE_PRIVATE) }
    var consent by remember { mutableStateOf(prefs.getBoolean("amapPrivacy", false)) }
    var asking by remember { mutableStateOf(false) }
    DisposableEffect(prefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { store, key ->
            if (key == "amapPrivacy") consent = store.getBoolean(key, false)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val uri = LocalUriHandler.current
    if (!BuildConfig.AMAP_CONFIGURED || !consent) {
        Box(Modifier.fillMaxSize().background(Blush), contentAlignment = Alignment.Center) {
            if (!BuildConfig.AMAP_CONFIGURED) Text("地图服务未配置", color = Muted)
            else PrimaryButton(onClick = { asking = true }) { Text("开启高德地图") }
        }
        if (asking) AlertDialog(onDismissRequest = { asking = false }, title = { Text("使用高德地图？") },
            text = {
                Column {
                    Text("高德地图 SDK 将联网加载底图、转换坐标和搜索地点，可能收集设备及网络信息。")
                    TextButton({ uri.openUri("https://lbs.amap.com/pages/privacy/") }) { Text("高德开放平台隐私政策") }
                }
            },
            confirmButton = { TextButton({
                prefs.edit { putBoolean("amapPrivacy", true) }
                consent = true
                asking = false
            }) { Text("同意并开启") } },
            dismissButton = { TextButton({ asking = false }) { Text("取消") } })
    } else {
        if (remember(context) { initializeMapIfAllowed(context) }) content()
    }
}

internal class MapCamera(val map: AMap, private val context: Context, private val overview: Boolean) {
    var frame by mutableIntStateOf(0)
    fun focus(point: GeoPoint, zoom: Float = 15f) {
        map.animateCamera(CameraUpdateFactory.newLatLngZoom(point.display(context), zoom))
    }

    fun fit(points: List<GeoPoint>) {
        val places = points.distinct()
        val target = when {
            places.isEmpty() -> CameraUpdateFactory.newLatLngZoom(LatLng(35.0, 105.0), 3.5f)
            places.size == 1 -> CameraUpdateFactory.newLatLngZoom(places.first().display(context), 14f)
            else -> {
                val bounds = LatLngBounds.builder()
                places.forEach { bounds.include(it.display(context)) }
                val density = context.resources.displayMetrics.density
                fun px(dp: Int) = (dp * density).roundToInt()
                if (overview) CameraUpdateFactory.newLatLngBoundsRect(bounds.build(), px(38), px(38), px(72), px(32))
                else CameraUpdateFactory.newLatLngBoundsRect(bounds.build(), px(44), px(44), px(128), px(90))
            }
        }
        map.moveCamera(target)
    }
}

@Composable
internal fun MapSurface(modifier: Modifier, initial: List<GeoPoint>, overview: Boolean = false,
                        tap: ((GeoPoint) -> Unit)? = null, longPress: ((GeoPoint) -> Unit)? = null,
                        overlay: @Composable BoxScope.(MapCamera) -> Unit) {
    val owner = LocalLifecycleOwner.current
    val currentTap by rememberUpdatedState(tap)
    val currentLongPress by rememberUpdatedState(longPress)
    val points by rememberUpdatedState(initial)
    var retry by remember { mutableIntStateOf(0) }
    Box(modifier) {
        MapPermission {
            key(owner, retry) {
                var camera by remember { mutableStateOf<MapCamera?>(null) }
                var failed by remember { mutableStateOf(false) }
                val lifetime = remember { mutableMapOf<TextureMapView, DefaultLifecycleObserver>() }
                LaunchedEffect(Unit) { delay(15000); if (camera == null) failed = true }
                AndroidView(modifier = Modifier.matchParentSize(), factory = { context ->
                    TextureMapView(context).apply {
                        onCreate(null)
                        val view = this
                        val observer = object : DefaultLifecycleObserver {
                            override fun onResume(owner: LifecycleOwner) = view.onResume()
                            override fun onPause(owner: LifecycleOwner) = view.onPause()
                        }
                        lifetime[view] = observer
                        owner.lifecycle.addObserver(observer)
                        val native = view.map
                        val controller = MapCamera(native, context, overview)
                        native.uiSettings.isZoomControlsEnabled = false
                        if (overview) native.uiSettings.setAllGesturesEnabled(false)
                        native.setOnMapClickListener { point -> currentTap?.invoke(point.gps(context)) }
                        native.setOnMapLongClickListener { point -> currentLongPress?.invoke(point.gps(context)) }
                        native.setOnMapLoadedListener {
                            controller.fit(points)
                            camera = controller
                            failed = false
                        }
                        native.setOnCameraChangeListener(object : AMap.OnCameraChangeListener {
                            override fun onCameraChange(position: CameraPosition) { controller.frame++ }
                            override fun onCameraChangeFinish(position: CameraPosition) { controller.frame++ }
                        })
                    }
                }, update = {}, onRelease = { view ->
                    lifetime.remove(view)?.let { owner.lifecycle.removeObserver(it) }
                    view.map.setOnCameraChangeListener(null)
                    view.map.setOnMapLoadedListener(null)
                    view.map.setOnMapClickListener(null)
                    view.map.setOnMapLongClickListener(null)
                    view.onPause()
                    view.onDestroy()
                })
                camera?.let {
                    if (overview) LaunchedEffect(it, points) { it.fit(points) }
                    overlay(it)
                }
                if (failed) FilledTonalButton({ retry++ }, Modifier.align(Alignment.Center)) { Text("底图加载失败，重试") }
            }
        }
    }
}

@Composable
internal fun PointMap(points: List<GeoPoint>, modifier: Modifier, onPosition: (GeoPoint) -> Unit) {
    MapSurface(modifier, points, tap = onPosition) { camera ->
        val point = points.firstOrNull()
        if (point != null) {
            val context = LocalContext.current
            DisposableEffect(camera, point) {
                val marker = camera.map.addMarker(MarkerOptions().position(point.display(context)))
                onDispose { marker?.remove() }
            }
        }
    }
}

@Composable
internal fun PartnerMap(point: SharedPoint, modifier: Modifier) {
    MapSurface(modifier, listOf(point.geo())) { camera ->
        AvatarPin(camera, point, false)
    }
}
