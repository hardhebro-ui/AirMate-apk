package com.example.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.function.Consumer
import kotlin.coroutines.resume
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class LocationPermissionLevel {
    NONE,
    APPROXIMATE,
    PRECISE
}

/**
 * Pure JVM snapshot of a candidate location fix used for deterministic freshness,
 * accuracy, fallback ranking, and zoom selection unit tests.
 */
data class LocationFixSample(
    val lat: Double,
    val lng: Double,
    val accuracyMeters: Float?,
    val ageMillis: Long,
    val provider: String = "unknown"
)

/**
 * Strictly device-local location fix used ONLY for the user's own map camera and local indicator.
 * NEVER persist this object to Firestore or pass it into public profiles, events, or APIs.
 */
data class LocalDeviceLocation(
    val lat: Double,
    val lng: Double,
    val accuracyMeters: Float?,
    val ageMillis: Long,
    val permissionLevel: LocationPermissionLevel,
    val isLowAccuracy: Boolean,
    val isFromCache: Boolean,
    val provider: String,
    val recommendedZoom: Float
)

data class CoarseLocation(
    val lat: Double,
    val lng: Double,
    val label: String
)

sealed interface LocationFetchResult {
    data class Success(
        val location: CoarseLocation,
        val localDevice: LocalDeviceLocation? = null
    ) : LocationFetchResult
    data object PermissionDenied : LocationFetchResult
    data object LocationDisabled : LocationFetchResult
    data object Unavailable : LocationFetchResult
}

/**
 * Pure JVM policy helpers for location freshness, accuracy evaluation, and My Location zoom.
 */
object LocationAccuracyPolicy {
    const val MAX_CACHED_AGE_MS = 2 * 60_000L // 2 minutes
    const val MAX_FRESH_AGE_MS = 45_000L // 45 seconds
    const val GOOD_ACCURACY_METERS = 35f
    const val ACCEPTABLE_ACCURACY_METERS = 100f
    const val LOW_ACCURACY_WARNING_METERS = 120f
    const val APPROXIMATE_MAX_ACCURACY_METERS = 3_000f

    const val MIN_MY_LOCATION_ZOOM = 12.8f
    const val MAX_MY_LOCATION_ZOOM = 19.0f
    const val APPROXIMATE_ZOOM = 13.8f
    const val DEFAULT_DISCOVERY_ZOOM = 12.8f

    fun isUsableCachedFix(
        sample: LocationFixSample,
        permissionLevel: LocationPermissionLevel
    ): Boolean {
        if (!LocationHelper.isValidCoordinatePair(sample.lat, sample.lng)) return false
        if (permissionLevel == LocationPermissionLevel.NONE) return false
        if (sample.ageMillis < 0L || sample.ageMillis > MAX_CACHED_AGE_MS) return false
        val acc = sample.accuracyMeters ?: return false
        if (!acc.isFinite() || acc <= 0f) return false
        val maxAllowed = if (permissionLevel == LocationPermissionLevel.PRECISE) {
            ACCEPTABLE_ACCURACY_METERS
        } else {
            APPROXIMATE_MAX_ACCURACY_METERS
        }
        return acc <= maxAllowed
    }

    fun isAccurateEnoughToStopSearching(
        sample: LocationFixSample,
        permissionLevel: LocationPermissionLevel
    ): Boolean {
        if (!LocationHelper.isValidCoordinatePair(sample.lat, sample.lng)) return false
        if (sample.ageMillis > MAX_FRESH_AGE_MS) return false
        val acc = sample.accuracyMeters ?: return false
        if (!acc.isFinite() || acc <= 0f) return false
        return if (permissionLevel == LocationPermissionLevel.PRECISE) {
            acc <= GOOD_ACCURACY_METERS
        } else {
            acc <= APPROXIMATE_MAX_ACCURACY_METERS
        }
    }

    fun isLowAccuracy(
        accuracyMeters: Float?,
        permissionLevel: LocationPermissionLevel
    ): Boolean {
        if (permissionLevel != LocationPermissionLevel.PRECISE) return false
        if (accuracyMeters == null || !accuracyMeters.isFinite() || accuracyMeters <= 0f) return true
        return accuracyMeters > LOW_ACCURACY_WARNING_METERS
    }

    /**
     * Picks the best valid candidate within [MAX_CACHED_AGE_MS]:
     * prefers fresh fixes (<= 45s), then tighter horizontal accuracy (lower meters),
     * then newer timestamp.
     */
    fun pickBestFix(
        candidates: List<LocationFixSample>,
        permissionLevel: LocationPermissionLevel
    ): LocationFixSample? {
        if (permissionLevel == LocationPermissionLevel.NONE) return null
        val valid = candidates.filter { sample ->
            LocationHelper.isValidCoordinatePair(sample.lat, sample.lng) &&
                sample.ageMillis in 0L..MAX_CACHED_AGE_MS
        }
        if (valid.isEmpty()) return null
        return valid.minWithOrNull(
            compareBy<LocationFixSample>(
                { if (it.ageMillis <= MAX_FRESH_AGE_MS) 0 else 1 },
                {
                    val acc = it.accuracyMeters
                    if (acc != null && acc.isFinite() && acc > 0f) acc else Float.MAX_VALUE
                },
                { it.ageMillis }
            )
        )
    }

    /**
     * Selects an appropriate My Location camera zoom level:
     * - Precise & accurate (<= 35m): close street/building view (18.0–18.5).
     * - Precise & moderate (36–75m): neighborhood block view (17.2).
     * - Precise & coarse indoors (> 75m): scaled safely so user isn't misled by fake precision.
     * - Approximate permission: ~13.8 to match OS-coarsened radius honestly.
     */
    fun selectRecommendedZoom(
        permissionLevel: LocationPermissionLevel,
        accuracyMeters: Float?
    ): Float {
        val raw = when (permissionLevel) {
            LocationPermissionLevel.NONE -> DEFAULT_DISCOVERY_ZOOM
            LocationPermissionLevel.APPROXIMATE -> APPROXIMATE_ZOOM
            LocationPermissionLevel.PRECISE -> {
                val acc = accuracyMeters
                when {
                    acc == null || !acc.isFinite() || acc <= 0f -> 16.5f
                    acc <= 15f -> 18.5f
                    acc <= 35f -> 18.0f
                    acc <= 75f -> 17.2f
                    acc <= 150f -> 16.4f
                    acc <= 300f -> 15.4f
                    else -> 14.5f
                }
            }
        }
        return raw.coerceIn(MIN_MY_LOCATION_ZOOM, MAX_MY_LOCATION_ZOOM)
    }

    fun toLocalDeviceLocation(
        sample: LocationFixSample,
        permissionLevel: LocationPermissionLevel,
        isFromCache: Boolean
    ): LocalDeviceLocation = LocalDeviceLocation(
        lat = sample.lat,
        lng = sample.lng,
        accuracyMeters = sample.accuracyMeters?.takeIf { it.isFinite() && it > 0f },
        ageMillis = sample.ageMillis.coerceAtLeast(0L),
        permissionLevel = permissionLevel,
        isLowAccuracy = isLowAccuracy(sample.accuracyMeters, permissionLevel),
        isFromCache = isFromCache,
        provider = sample.provider,
        recommendedZoom = selectRecommendedZoom(permissionLevel, sample.accuracyMeters)
    )
}

object LocationHelper {
    private const val FUSED_FRESH_TIMEOUT_MS = 10_000L
    private const val FUSED_APPROX_TIMEOUT_MS = 8_000L
    private const val MANAGER_FRESH_TIMEOUT_MS = 6_000L
    private const val DEFAULT_FALLBACK_LAT = 37.7749
    private const val DEFAULT_FALLBACK_LNG = -122.4194

    fun getLocationPermissionLevel(context: Context): LocationPermissionLevel {
        val fine = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return when {
            fine -> LocationPermissionLevel.PRECISE
            coarse -> LocationPermissionLevel.APPROXIMATE
            else -> LocationPermissionLevel.NONE
        }
    }

    fun hasLocationPermission(context: Context): Boolean =
        getLocationPermissionLevel(context) != LocationPermissionLevel.NONE

    fun isLocationEnabled(context: Context): Boolean {
        return try {
            val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                manager.isLocationEnabled
            } else {
                manager.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                    manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
            }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Rounds coordinates to ~0.01° (~1.1 km grid cell) so precise user GPS coordinates
     * are never stored or exposed publicly.
     */
    fun coarsen(lat: Double, lng: Double): Pair<Double, Double> {
        val rLat = (lat * 100.0).roundToInt() / 100.0
        val rLng = (lng * 100.0).roundToInt() / 100.0
        return rLat to rLng
    }

    /**
     * Rounds public event map pins to ~0.001° (~110 m block precision) so dropped venue pins
     * remain accurate while avoiding exact door/home GPS exposure.
     */
    fun coarsenEventPin(lat: Double, lng: Double): Pair<Double, Double> {
        val rLat = (lat * 1000.0).roundToInt() / 1000.0
        val rLng = (lng * 1000.0).roundToInt() / 1000.0
        return rLat to rLng
    }

    fun isLikelyDefaultFallback(lat: Double, lng: Double): Boolean {
        if (!isValidCoordinatePair(lat, lng)) return false
        return kotlin.math.abs(lat - DEFAULT_FALLBACK_LAT) < 0.015 &&
            kotlin.math.abs(lng - DEFAULT_FALLBACK_LNG) < 0.015
    }

    @SuppressLint("MissingPermission")
    suspend fun fetchCoarseLocationResult(
        context: Context,
        requireFreshFix: Boolean = false
    ): LocationFetchResult =
        fetchLocationResultInternal(context, venuePrecision = false, requireFreshFix = requireFreshFix)

    @SuppressLint("MissingPermission")
    suspend fun fetchEventPinLocationResult(context: Context): LocationFetchResult =
        fetchLocationResultInternal(context, venuePrecision = true, requireFreshFix = true)

    @SuppressLint("MissingPermission")
    private suspend fun fetchLocationResultInternal(
        context: Context,
        venuePrecision: Boolean,
        requireFreshFix: Boolean
    ): LocationFetchResult {
        val permissionLevel = getLocationPermissionLevel(context)
        if (permissionLevel == LocationPermissionLevel.NONE) return LocationFetchResult.PermissionDenied
        if (!isLocationEnabled(context)) return LocationFetchResult.LocationDisabled

        val client = LocationServices.getFusedLocationProviderClient(context)

        // For passive refreshes (not explicit My Location tap), accept a recent & accurate cached fix.
        if (!requireFreshFix) {
            val cached = fetchLastKnownSample(client)
            if (cached != null && LocationAccuracyPolicy.isUsableCachedFix(cached, permissionLevel)) {
                return buildSuccess(
                    sample = cached,
                    permissionLevel = permissionLevel,
                    venuePrecision = venuePrecision,
                    isFromCache = true
                )
            }
        }

        val candidates = mutableListOf<Pair<LocationFixSample, Boolean>>()

        // 1. Fresh Fused Location Provider request (High Accuracy when Precise is granted).
        val fusedPriority = if (permissionLevel == LocationPermissionLevel.PRECISE) {
            Priority.PRIORITY_HIGH_ACCURACY
        } else {
            Priority.PRIORITY_BALANCED_POWER_ACCURACY
        }
        val fusedMaxAge = if (permissionLevel == LocationPermissionLevel.PRECISE) 10_000L else 30_000L
        val fusedTimeout = if (permissionLevel == LocationPermissionLevel.PRECISE) {
            FUSED_FRESH_TIMEOUT_MS
        } else {
            FUSED_APPROX_TIMEOUT_MS
        }

        val fusedFresh = requestFusedCurrentSample(
            client = client,
            priority = fusedPriority,
            maxUpdateAgeMs = fusedMaxAge,
            timeoutMs = fusedTimeout
        )
        if (fusedFresh != null) {
            candidates.add(fusedFresh to false)
            if (LocationAccuracyPolicy.isAccurateEnoughToStopSearching(fusedFresh, permissionLevel)) {
                return buildSuccess(
                    sample = fusedFresh,
                    permissionLevel = permissionLevel,
                    venuePrecision = venuePrecision,
                    isFromCache = false
                )
            }
        }

        // 2. Fallback: active single-shot LocationManager fix (GPS/Network) if Fused failed or was coarse.
        val managerFresh = requestManagerSingleFreshSample(
            context = context,
            permissionLevel = permissionLevel,
            timeoutMs = MANAGER_FRESH_TIMEOUT_MS
        )
        if (managerFresh != null) {
            candidates.add(managerFresh to false)
        }

        val bestFresh = LocationAccuracyPolicy.pickBestFix(
            candidates.map { it.first },
            permissionLevel
        )
        if (bestFresh != null) {
            return buildSuccess(
                sample = bestFresh,
                permissionLevel = permissionLevel,
                venuePrecision = venuePrecision,
                isFromCache = false
            )
        }

        // 3. Last resort: only accept a cached fix if strictly within MAX_CACHED_AGE_MS and accuracy limits.
        // Stale fixes (> 2 minutes old) are rejected rather than silently misrepresenting the user's location.
        val fallbackCached = listOfNotNull(
            fetchLastKnownSample(client),
            getBestManagerLastKnownSample(context, permissionLevel)
        ).filter { LocationAccuracyPolicy.isUsableCachedFix(it, permissionLevel) }

        val bestCached = LocationAccuracyPolicy.pickBestFix(fallbackCached, permissionLevel)
        if (bestCached != null) {
            return buildSuccess(
                sample = bestCached,
                permissionLevel = permissionLevel,
                venuePrecision = venuePrecision,
                isFromCache = true
            )
        }

        return LocationFetchResult.Unavailable
    }

    @SuppressLint("MissingPermission")
    private suspend fun fetchLastKnownSample(
        client: com.google.android.gms.location.FusedLocationProviderClient
    ): LocationFixSample? = try {
        client.lastLocation.await()?.toFixSample(defaultProvider = "fused_cache")
    } catch (_: Exception) {
        null
    }

    @SuppressLint("MissingPermission")
    private suspend fun requestFusedCurrentSample(
        client: com.google.android.gms.location.FusedLocationProviderClient,
        priority: Int,
        maxUpdateAgeMs: Long,
        timeoutMs: Long
    ): LocationFixSample? {
        val request = CurrentLocationRequest.Builder()
            .setPriority(priority)
            .setMaxUpdateAgeMillis(maxUpdateAgeMs)
            .setDurationMillis(timeoutMs)
            .build()
        val cts = CancellationTokenSource()
        return try {
            withTimeoutOrNull(timeoutMs) {
                client.getCurrentLocation(request, cts.token).await()
            }?.toFixSample(defaultProvider = "fused")
        } catch (_: Exception) {
            null
        } finally {
            cts.cancel()
        }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private suspend fun requestManagerSingleFreshSample(
        context: Context,
        permissionLevel: LocationPermissionLevel,
        timeoutMs: Long
    ): LocationFixSample? {
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val providers = buildList {
            if (permissionLevel == LocationPermissionLevel.PRECISE &&
                runCatching { manager.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)
            ) {
                add(LocationManager.GPS_PROVIDER)
            }
            if (runCatching { manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(false)) {
                add(LocationManager.NETWORK_PROVIDER)
            }
        }
        if (providers.isEmpty()) return null

        val collected = mutableListOf<LocationFixSample>()
        for (provider in providers) {
            val sample = withTimeoutOrNull(timeoutMs / providers.size.coerceAtLeast(1)) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    suspendCancellableCoroutine<LocationFixSample?> { cont ->
                        val signal = android.os.CancellationSignal()
                        cont.invokeOnCancellation { signal.cancel() }
                        try {
                            manager.getCurrentLocation(
                                provider,
                                signal,
                                ContextCompat.getMainExecutor(context),
                                Consumer { loc ->
                                    if (cont.isActive) {
                                        cont.resume(loc?.toFixSample(defaultProvider = provider))
                                    }
                                }
                            )
                        } catch (_: Exception) {
                            if (cont.isActive) cont.resume(null)
                        }
                    }
                } else {
                    suspendCancellableCoroutine<LocationFixSample?> { cont ->
                        val listener = object : LocationListener {
                            override fun onLocationChanged(location: Location) {
                                runCatching { manager.removeUpdates(this) }
                                if (cont.isActive) {
                                    cont.resume(location.toFixSample(defaultProvider = provider))
                                }
                            }
                        }
                        cont.invokeOnCancellation { runCatching { manager.removeUpdates(listener) } }
                        try {
                            manager.requestSingleUpdate(provider, listener, Looper.getMainLooper())
                        } catch (_: Exception) {
                            if (cont.isActive) cont.resume(null)
                        }
                    }
                }
            }
            if (sample != null) {
                collected.add(sample)
                if (LocationAccuracyPolicy.isAccurateEnoughToStopSearching(sample, permissionLevel)) {
                    return sample
                }
            }
        }
        return LocationAccuracyPolicy.pickBestFix(collected, permissionLevel)
    }

    private fun Location.toFixSample(defaultProvider: String): LocationFixSample {
        val ageMs = computeLocationAgeMillis(this)
        val acc = if (hasAccuracy() && accuracy.isFinite() && accuracy > 0f) accuracy else null
        return LocationFixSample(
            lat = latitude,
            lng = longitude,
            accuracyMeters = acc,
            ageMillis = ageMs,
            provider = provider?.takeIf { it.isNotBlank() } ?: defaultProvider
        )
    }

    private fun computeLocationAgeMillis(location: Location): Long {
        val elapsedNanos = runCatching { location.elapsedRealtimeNanos }.getOrDefault(0L)
        if (elapsedNanos > 0L) {
            val ageNanos = SystemClock.elapsedRealtimeNanos() - elapsedNanos
            return TimeUnit.NANOSECONDS.toMillis(ageNanos.coerceAtLeast(0L))
        }
        return (System.currentTimeMillis() - location.time).coerceAtLeast(0L)
    }

    private fun buildSuccess(
        sample: LocationFixSample,
        permissionLevel: LocationPermissionLevel,
        venuePrecision: Boolean,
        isFromCache: Boolean
    ): LocationFetchResult.Success {
        val (cLat, cLng) = if (venuePrecision) {
            coarsenEventPin(sample.lat, sample.lng)
        } else {
            coarsen(sample.lat, sample.lng)
        }
        val label = when {
            venuePrecision -> "Current location (~100 m)"
            permissionLevel == LocationPermissionLevel.APPROXIMATE -> "Approximate area (device setting)"
            else -> "Near you (approx. area)"
        }
        val localDevice = LocationAccuracyPolicy.toLocalDeviceLocation(
            sample = sample,
            permissionLevel = permissionLevel,
            isFromCache = isFromCache
        )
        return LocationFetchResult.Success(
            location = CoarseLocation(lat = cLat, lng = cLng, label = label),
            localDevice = localDevice
        )
    }

    @Suppress("DEPRECATION")
    suspend fun reverseGeocodeAreaLabel(context: Context, lat: Double, lng: Double): String? {
        if (!isValidCoordinatePair(lat, lng)) return null
        if (!Geocoder.isPresent()) return null
        return withContext(Dispatchers.IO) {
            try {
                val geocoder = Geocoder(context.applicationContext, Locale.getDefault())
                val address: Address? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    withTimeoutOrNull(4_000L) {
                        suspendCancellableCoroutine { cont ->
                            geocoder.getFromLocation(lat, lng, 1, object : Geocoder.GeocodeListener {
                                override fun onGeocode(addresses: MutableList<Address>) {
                                    if (cont.isActive) cont.resume(addresses.firstOrNull())
                                }

                                override fun onError(errorMessage: String?) {
                                    if (cont.isActive) cont.resume(null)
                                }
                            })
                        }
                    }
                } else {
                    geocoder.getFromLocation(lat, lng, 1)?.firstOrNull()
                }
                address?.let { formatAreaLabel(it) }
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun formatAreaLabel(address: Address): String? {
        val sub = address.subLocality?.trim()?.takeIf { it.isNotEmpty() }
        val locality = address.locality?.trim()?.takeIf { it.isNotEmpty() }
            ?: address.subAdminArea?.trim()?.takeIf { it.isNotEmpty() }
        val feature = address.featureName?.trim()?.takeIf {
            it.isNotEmpty() && !it.all { ch -> ch.isDigit() || ch == '-' || ch == ' ' }
        }
        val combined = listOfNotNull(sub ?: feature, locality)
            .distinct()
            .joinToString(", ")
            .take(100)
        return combined.ifBlank { null }
    }

    @SuppressLint("MissingPermission")
    private fun getBestManagerLastKnownSample(
        context: Context,
        permissionLevel: LocationPermissionLevel
    ): LocationFixSample? {
        return try {
            val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
            val providers = buildList {
                if (permissionLevel == LocationPermissionLevel.PRECISE) add(LocationManager.GPS_PROVIDER)
                add(LocationManager.NETWORK_PROVIDER)
                add(LocationManager.PASSIVE_PROVIDER)
            }
            val samples = providers.mapNotNull { provider ->
                runCatching { manager.getLastKnownLocation(provider) }
                    .getOrNull()
                    ?.toFixSample(defaultProvider = provider)
            }
            LocationAccuracyPolicy.pickBestFix(samples, permissionLevel)
        } catch (_: Exception) {
            null
        }
    }

    suspend fun fetchCoarseLocation(context: Context): CoarseLocation? =
        (fetchCoarseLocationResult(context) as? LocationFetchResult.Success)?.location

    fun isValidCoordinatePair(lat: Double, lng: Double): Boolean =
        lat.isFinite() && lng.isFinite() && lat in -90.0..90.0 && lng in -180.0..180.0

    fun haversineKm(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        if (!isValidCoordinatePair(lat1, lng1) || !isValidCoordinatePair(lat2, lng2)) {
            return Double.NaN
        }
        val r = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLng = Math.toRadians(lng2 - lng1)
        val a = (sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
            sin(dLng / 2) * sin(dLng / 2)).coerceIn(0.0, 1.0)
        val c = 2 * atan2(sqrt(a), sqrt((1.0 - a).coerceIn(0.0, 1.0)))
        val km = r * c
        return if (km.isFinite()) (km * 10.0).roundToInt() / 10.0 else Double.NaN
    }
}
