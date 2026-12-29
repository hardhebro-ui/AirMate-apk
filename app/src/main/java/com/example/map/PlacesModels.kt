package com.example.map

import kotlin.math.abs

/**
 * Lightweight, SDK-free autocomplete suggestion model used across ViewModel, UI, and unit tests.
 */
data class PlaceSuggestion(
    val placeId: String,
    val primaryText: String,
    val secondaryText: String,
    val fullText: String
)

/**
 * Resolved real-world place selected by the user from Google Maps Places.
 * Strictly client-local: never written to Firestore and never treated as an AirMate event.
 */
data class SelectedMapPlace(
    val placeId: String,
    val name: String,
    val formattedAddress: String,
    val lat: Double,
    val lng: Double
)

/**
 * Public map viewport bounds used strictly for optional Places autocomplete location bias.
 * Never derived directly from raw private GPS coordinates sent to other users.
 */
data class MapViewportBounds(
    val southWestLat: Double,
    val southWestLng: Double,
    val northEastLat: Double,
    val northEastLng: Double
) {
    fun isValid(): Boolean = PlacesSearchPolicy.isValidBounds(this)
}

/**
 * Independent camera movement request for a selected Google Maps place.
 * Uses a monotonic requestId so it never races with My Location recenter requests.
 */
data class PlaceCameraRequest(
    val requestId: Int,
    val lat: Double,
    val lng: Double,
    val zoom: Float = PlacesSearchPolicy.SELECTED_PLACE_ZOOM
)

sealed class PlacesSearchError(open val userMessage: String) {
    data object ApiKeyMissing : PlacesSearchError(
        "Google Maps Places search isn't configured yet. AirMate search still works above."
    )

    data object ApiNotEnabled : PlacesSearchError(
        "Places API (New) isn't enabled for this app key yet. AirMate search still works above."
    )

    data object QuotaOrBilling : PlacesSearchError(
        "Places search is temporarily unavailable due to quota or billing limits. AirMate search still works above."
    )

    data object NetworkOffline : PlacesSearchError(
        "No internet connection for Google Maps Places. AirMate search still works above."
    )

    data object Timeout : PlacesSearchError(
        "Places search timed out. Try again or continue using AirMate search."
    )

    data object InvalidCoordinates : PlacesSearchError(
        "That place doesn't have valid map coordinates to focus on."
    )

    data class Unknown(
        override val userMessage: String = "Couldn't load Google Maps Places right now. AirMate search still works above."
    ) : PlacesSearchError(userMessage)
}

/**
 * Exception carrier so SDK data sources report strongly-typed failures without exposing secrets.
 */
class PlacesSdkException(
    val error: PlacesSearchError,
    cause: Throwable? = null
) : Exception(error.userMessage, cause)

enum class PlacesSearchStatus {
    IDLE,
    LOADING,
    RESULTS,
    EMPTY,
    ERROR
}

data class PlacesSearchUiState(
    val status: PlacesSearchStatus = PlacesSearchStatus.IDLE,
    val query: String = "",
    val suggestions: List<PlaceSuggestion> = emptyList(),
    val error: PlacesSearchError? = null,
    val isFetchingDetails: Boolean = false,
    val detailsError: PlacesSearchError? = null
)

/**
 * Abstraction over the Google Places SDK for Android (New) for deterministic JVM unit testing.
 */
interface PlacesSearchDataSource {
    fun isAvailable(): Boolean

    suspend fun autocomplete(
        query: String,
        viewportBounds: MapViewportBounds?,
        sessionToken: String
    ): Result<List<PlaceSuggestion>>

    suspend fun fetchPlaceDetails(
        placeId: String,
        sessionToken: String
    ): Result<SelectedMapPlace>

    fun discardSessionToken(sessionToken: String) {}
}

/**
 * Pure-JVM policy rules for Places search cost control, validation, deduplication, and error mapping.
 */
object PlacesSearchPolicy {
    const val MIN_QUERY_LENGTH: Int = 2
    const val DEBOUNCE_MILLIS: Long = 320L
    const val SELECTED_PLACE_ZOOM: Float = 17f
    const val MAX_CACHE_ENTRIES: Int = 40
    const val MAX_SUGGESTIONS: Int = 6

    fun shouldQueryPlaces(rawQuery: String): Boolean {
        return rawQuery.trim().length >= MIN_QUERY_LENGTH
    }

    fun isValidCoordinate(lat: Double, lng: Double): Boolean {
        if (!lat.isFinite() || !lng.isFinite()) return false
        if (lat < -90.0 || lat > 90.0) return false
        if (lng < -180.0 || lng > 180.0) return false
        // Reject uninitialized (0, 0) placeholder coordinates.
        if (abs(lat) < 1e-6 && abs(lng) < 1e-6) return false
        return true
    }

    fun isValidBounds(bounds: MapViewportBounds): Boolean {
        if (!bounds.southWestLat.isFinite() || !bounds.southWestLng.isFinite()) return false
        if (!bounds.northEastLat.isFinite() || !bounds.northEastLng.isFinite()) return false
        if (bounds.southWestLat < -90.0 || bounds.southWestLat > 90.0) return false
        if (bounds.northEastLat < -90.0 || bounds.northEastLat > 90.0) return false
        if (bounds.southWestLng < -180.0 || bounds.southWestLng > 180.0) return false
        if (bounds.northEastLng < -180.0 || bounds.northEastLng > 180.0) return false
        if (bounds.southWestLat >= bounds.northEastLat) return false
        if (abs(bounds.southWestLng - bounds.northEastLng) < 1e-6) return false
        return true
    }

    fun deduplicateAndNormalize(raw: List<PlaceSuggestion>): List<PlaceSuggestion> {
        val seenIds = LinkedHashSet<String>()
        val result = ArrayList<PlaceSuggestion>(raw.size.coerceAtMost(MAX_SUGGESTIONS))
        for (item in raw) {
            val id = item.placeId.trim()
            val primary = item.primaryText.trim()
            if (id.isEmpty() || primary.isEmpty()) continue
            if (!seenIds.add(id)) continue
            val secondary = item.secondaryText.trim()
            val full = item.fullText.trim().ifEmpty {
                if (secondary.isNotEmpty()) "$primary, $secondary" else primary
            }
            result.add(
                PlaceSuggestion(
                    placeId = id,
                    primaryText = primary,
                    secondaryText = secondary,
                    fullText = full
                )
            )
            if (result.size >= MAX_SUGGESTIONS) break
        }
        return result
    }

    /**
     * Maps Places SDK / Play Services error codes and messages into safe user-facing errors.
     * Never echoes raw API keys or internal stack details.
     */
    fun classifyError(
        statusCode: Int? = null,
        message: String? = null,
        isNetworkException: Boolean = false,
        isTimeoutException: Boolean = false
    ): PlacesSearchError {
        if (isTimeoutException) return PlacesSearchError.Timeout
        if (isNetworkException) return PlacesSearchError.NetworkOffline

        val normalized = message?.lowercase().orEmpty()
        return when {
            statusCode == STATUS_NETWORK_ERROR ||
                normalized.contains("unable to resolve host") ||
                normalized.contains("no internet") ||
                normalized.contains("network error") ||
                normalized.contains("offline") -> PlacesSearchError.NetworkOffline

            statusCode == STATUS_TIMEOUT ||
                normalized.contains("timed out") ||
                normalized.contains("timeout") -> PlacesSearchError.Timeout

            normalized.contains("api key") &&
                (normalized.contains("not valid") || normalized.contains("invalid") || normalized.contains("missing")) ->
                PlacesSearchError.ApiKeyMissing

            normalized.contains("not been used") ||
                normalized.contains("api is not enabled") ||
                normalized.contains("places api (new)") && normalized.contains("disabled") ||
                normalized.contains("permission_denied") ||
                normalized.contains("requests from this android client application") ||
                statusCode == STATUS_REQUEST_DENIED -> PlacesSearchError.ApiNotEnabled

            statusCode == STATUS_OVER_QUERY_LIMIT ||
                statusCode == STATUS_RESOURCE_EXHAUSTED ||
                normalized.contains("quota") ||
                normalized.contains("billing") ||
                normalized.contains("over_query_limit") ||
                normalized.contains("rate limit") -> PlacesSearchError.QuotaOrBilling

            else -> PlacesSearchError.Unknown()
        }
    }

    // Standard Google Play Services CommonStatusCodes / PlacesStatusCodes values (kept JVM-safe).
    private const val STATUS_NETWORK_ERROR = 7
    private const val STATUS_TIMEOUT = 15
    private const val STATUS_REQUEST_DENIED = 9011
    private const val STATUS_OVER_QUERY_LIMIT = 9010
    private const val STATUS_RESOURCE_EXHAUSTED = 8
}
