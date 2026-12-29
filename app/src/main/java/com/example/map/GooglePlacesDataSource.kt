package com.example.map

import android.content.Context
import android.util.Log
import com.example.BuildConfig
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.android.gms.tasks.Task
import com.google.android.libraries.places.api.Places
import com.google.android.libraries.places.api.model.AutocompleteSessionToken
import com.google.android.libraries.places.api.model.Place
import com.google.android.libraries.places.api.model.RectangularBounds
import com.google.android.libraries.places.api.net.FetchPlaceRequest
import com.google.android.libraries.places.api.net.FindAutocompletePredictionsRequest
import com.google.android.libraries.places.api.net.PlacesClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Official Google Places SDK for Android (New) implementation.
 *
 * Security & cost guarantees:
 * - Reuses existing BuildConfig.MAPS_API_KEY without hardcoding or logging it.
 * - Uses Places.initializeWithNewPlacesApiEnabled(...) exclusively (no legacy Places API).
 * - Bundles autocomplete + place details under the same AutocompleteSessionToken.
 * - Requests strictly minimal fields (ID, DISPLAY_NAME, FORMATTED_ADDRESS, LOCATION).
 * - Cancels Play Services tasks when coroutine jobs are cancelled.
 */
class GooglePlacesDataSource(
    context: Context
) : PlacesSearchDataSource {

    private val appContext = context.applicationContext
    private val tokenLock = Any()
    private val sessionTokens = LinkedHashMap<String, AutocompleteSessionToken>()

    @Volatile
    private var cachedClient: PlacesClient? = null

    override fun isAvailable(): Boolean = hasValidMapsApiKey()

    override suspend fun autocomplete(
        query: String,
        viewportBounds: MapViewportBounds?,
        sessionToken: String
    ): Result<List<PlaceSuggestion>> {
        if (!isAvailable()) {
            return Result.failure(PlacesSdkException(PlacesSearchError.ApiKeyMissing))
        }
        val client = getOrCreateClient()
            ?: return Result.failure(PlacesSdkException(PlacesSearchError.ApiKeyMissing))

        val sdkToken = getOrCreateSessionToken(sessionToken)
        val requestBuilder = FindAutocompletePredictionsRequest.builder()
            .setQuery(query)
            .setSessionToken(sdkToken)

        // Optional viewport bias keeps results relevant without restricting solely to user GPS.
        if (viewportBounds != null && viewportBounds.isValid()) {
            val bounds = RectangularBounds.newInstance(
                LatLng(viewportBounds.southWestLat, viewportBounds.southWestLng),
                LatLng(viewportBounds.northEastLat, viewportBounds.northEastLng)
            )
            requestBuilder.setLocationBias(bounds)
        }

        val cts = CancellationTokenSource()
        requestBuilder.setCancellationToken(cts.token)

        return try {
            val response = client.findAutocompletePredictions(requestBuilder.build()).awaitCancellable(cts)
            val parsed = response.autocompletePredictions.map { prediction ->
                val primary = prediction.getPrimaryText(null).toString()
                val secondary = prediction.getSecondaryText(null).toString()
                PlaceSuggestion(
                    placeId = prediction.placeId,
                    primaryText = primary,
                    secondaryText = secondary,
                    fullText = prediction.getFullText(null).toString()
                )
            }
            Result.success(PlacesSearchPolicy.deduplicateAndNormalize(parsed))
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val classified = mapThrowable(t)
            Log.w(TAG, "Places autocomplete failed: ${classified::class.simpleName}")
            Result.failure(PlacesSdkException(classified, t))
        }
    }

    override suspend fun fetchPlaceDetails(
        placeId: String,
        sessionToken: String
    ): Result<SelectedMapPlace> {
        if (!isAvailable()) {
            return Result.failure(PlacesSdkException(PlacesSearchError.ApiKeyMissing))
        }
        val client = getOrCreateClient()
            ?: return Result.failure(PlacesSdkException(PlacesSearchError.ApiKeyMissing))

        // Reuse the exact session token from autocomplete to complete the billing session.
        val sdkToken = getOrCreateSessionToken(sessionToken)
        val requestBuilder = FetchPlaceRequest.builder(placeId, MINIMAL_PLACE_FIELDS)
            .setSessionToken(sdkToken)

        val cts = CancellationTokenSource()
        requestBuilder.setCancellationToken(cts.token)

        return try {
            val response = client.fetchPlace(requestBuilder.build()).awaitCancellable(cts)
            // Consume session token after details fetch completes.
            discardSessionToken(sessionToken)

            val place = response.place
            val loc = place.location
            if (loc == null || !PlacesSearchPolicy.isValidCoordinate(loc.latitude, loc.longitude)) {
                return Result.failure(PlacesSdkException(PlacesSearchError.InvalidCoordinates))
            }

            val resolvedId = place.id?.takeIf { it.isNotBlank() } ?: placeId
            val resolvedName = place.displayName?.takeIf { it.isNotBlank() }
                ?: place.formattedAddress?.takeIf { it.isNotBlank() }
                ?: "Selected place"
            val resolvedAddress = place.formattedAddress.orEmpty()

            Result.success(
                SelectedMapPlace(
                    placeId = resolvedId,
                    name = resolvedName,
                    formattedAddress = resolvedAddress,
                    lat = loc.latitude,
                    lng = loc.longitude
                )
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val classified = mapThrowable(t)
            Log.w(TAG, "Place details fetch failed: ${classified::class.simpleName}")
            Result.failure(PlacesSdkException(classified, t))
        }
    }

    override fun discardSessionToken(sessionToken: String) {
        synchronized(tokenLock) {
            sessionTokens.remove(sessionToken)
        }
    }

    @Synchronized
    private fun getOrCreateClient(): PlacesClient? {
        cachedClient?.let { return it }
        if (!hasValidMapsApiKey()) return null
        return try {
            if (!Places.isInitialized()) {
                Places.initializeWithNewPlacesApiEnabled(appContext, BuildConfig.MAPS_API_KEY)
            }
            Places.createClient(appContext).also { cachedClient = it }
        } catch (t: Throwable) {
            Log.w(TAG, "Places initialization failed: ${t::class.simpleName}")
            null
        }
    }

    private fun getOrCreateSessionToken(key: String): AutocompleteSessionToken {
        synchronized(tokenLock) {
            // Keep token cache small and bounded.
            if (sessionTokens.size > 6 && !sessionTokens.containsKey(key)) {
                val oldestKey = sessionTokens.entries.firstOrNull()?.key
                if (oldestKey != null) sessionTokens.remove(oldestKey)
            }
            return sessionTokens.getOrPut(key) { AutocompleteSessionToken.newInstance() }
        }
    }

    private fun mapThrowable(t: Throwable): PlacesSearchError {
        return when (t) {
            is PlacesSdkException -> t.error
            is SocketTimeoutException -> PlacesSearchError.Timeout
            is UnknownHostException -> PlacesSearchError.NetworkOffline
            is ApiException -> PlacesSearchPolicy.classifyError(
                statusCode = t.statusCode,
                message = t.message
            )
            is IOException -> PlacesSearchPolicy.classifyError(
                message = t.message,
                isNetworkException = true
            )
            else -> PlacesSearchPolicy.classifyError(message = t.message)
        }
    }

    private suspend fun <T> Task<T>.awaitCancellable(cts: CancellationTokenSource): T {
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { cts.cancel() }
            addOnSuccessListener { result ->
                if (cont.isActive) cont.resume(result)
            }
            addOnFailureListener { exception ->
                if (cont.isActive) cont.resumeWithException(exception)
            }
            addOnCanceledListener {
                if (cont.isActive) cont.cancel()
            }
        }
    }

    companion object {
        private const val TAG = "AirMatePlaces"

        // Strictly minimal Place Details field mask for cost control.
        val MINIMAL_PLACE_FIELDS: List<Place.Field> = listOf(
            Place.Field.ID,
            Place.Field.DISPLAY_NAME,
            Place.Field.FORMATTED_ADDRESS,
            Place.Field.LOCATION
        )
    }
}
