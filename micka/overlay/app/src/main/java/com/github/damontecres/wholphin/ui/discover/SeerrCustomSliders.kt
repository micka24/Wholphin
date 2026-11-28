package com.github.damontecres.wholphin.ui.discover

import com.github.damontecres.wholphin.api.seerr.model.DiscoverSlider
import com.github.damontecres.wholphin.data.filter.DiscoverFilter
import com.github.damontecres.wholphin.data.filter.DiscoverSort
import com.github.damontecres.wholphin.data.filter.DiscoverSortAndDirection
import com.github.damontecres.wholphin.data.model.DiscoverItem
import com.github.damontecres.wholphin.data.model.SeerrItemType
import com.github.damontecres.wholphin.services.SeerrService
import com.github.damontecres.wholphin.ui.nav.Destination
import com.github.damontecres.wholphin.ui.util.StringStringProvider
import com.github.damontecres.wholphin.util.DataLoadingState
import com.github.damontecres.wholphin.util.DiscoverRequestType
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.jellyfin.sdk.model.api.SortOrder
import timber.log.Timber
import java.time.LocalDate
import kotlin.coroutines.cancellation.CancellationException

/**
 * Slider types as defined by Seerr (server/constants/discover.ts, DiscoverSliderType)
 */
object SeerrSliderType {
    const val TRENDING = 4
    const val POPULAR_MOVIES = 5
    const val MOVIE_GENRES = 6
    const val UPCOMING_MOVIES = 7
    const val POPULAR_TV = 9
    const val TV_GENRES = 10
    const val UPCOMING_TV = 11
    const val TMDB_MOVIE_KEYWORD = 13
    const val TMDB_MOVIE_GENRE = 14
    const val TMDB_TV_KEYWORD = 15
    const val TMDB_TV_GENRE = 16
    const val TMDB_SEARCH = 17
    const val TMDB_STUDIO = 18
    const val TMDB_NETWORK = 19
    const val TMDB_MOVIE_STREAMING_SERVICES = 20
    const val TMDB_TV_STREAMING_SERVICES = 21
}

/**
 * A custom slider created by the Seerr admin (Discover -> Customize Discover -> Create New Slider)
 */
data class CustomDiscoverRow(
    val sliderId: Int?,
    val row: DiscoverRowData,
    val viewMore: Destination.DiscoverMoreResult?,
)

/**
 * How to fetch the items of a custom slider
 */
private class CustomSliderSpec(
    val sliderId: Int?,
    val title: String,
    val type: DiscoverRequestType,
    val filter: DiscoverFilter?,
    val fetch: suspend (SeerrService) -> List<DiscoverItem>,
)

private fun String.toIntList(): List<Int> = split(",").mapNotNull { it.trim().toIntOrNull() }

private fun buildFilterSpec(
    sliderId: Int?,
    title: String,
    type: DiscoverRequestType,
    filter: DiscoverFilter,
): CustomSliderSpec =
    CustomSliderSpec(sliderId, title, type, filter) { seerrService ->
        fetchWithFilter(seerrService, type, filter)
    }

/**
 * Fetch the first page of a movies/series discover query
 */
suspend fun fetchWithFilter(
    seerrService: SeerrService,
    type: DiscoverRequestType,
    filter: DiscoverFilter,
): List<DiscoverItem> {
    val searchApi = seerrService.api.searchApi
    return if (type == DiscoverRequestType.DISCOVER_TV) {
        filter
            .discoverTv(searchApi, 1)
            .results
            ?.map { seerrService.createDiscoverItem(it) }
            .orEmpty()
    } else {
        filter
            .discoverMovies(searchApi, 1)
            .results
            ?.map { seerrService.createDiscoverItem(it) }
            .orEmpty()
    }
}

/**
 * Seerr stores streaming services sliders as "REGION,PROVIDERS", eg "FR,8|119"
 */
private fun streamingFilter(data: String): DiscoverFilter? {
    val parts = data.split(",", limit = 2)
    val region = parts.getOrNull(0)?.trim()
    val providers = parts.getOrNull(1)?.trim()
    if (region.isNullOrBlank() || providers.isNullOrBlank()) return null
    return DiscoverFilter(watchRegion = region, watchProviders = providers)
}

private fun DiscoverSlider.toSpec(
    sort: DiscoverSortAndDirection?,
    kids: KidsCertification?,
): CustomSliderSpec? {
    val data = this.data?.takeIf { it.isNotBlank() } ?: return null
    val title = this.title?.takeIf { it.isNotBlank() } ?: return null
    val sliderId = this.id

    fun filterSpec(
        type: DiscoverRequestType,
        filter: DiscoverFilter,
    ): CustomSliderSpec {
        val certification =
            kids?.forType(if (type == DiscoverRequestType.DISCOVER_TV) SeerrItemType.TV else SeerrItemType.MOVIE)
        return buildFilterSpec(sliderId, title, type, filter.copy(sortBy = sort, certificationLte = certification))
    }

    return when (this.type) {
        SeerrSliderType.TMDB_MOVIE_STREAMING_SERVICES -> {
            streamingFilter(data)?.let { filterSpec(DiscoverRequestType.DISCOVER_MOVIES, it) }
        }

        SeerrSliderType.TMDB_TV_STREAMING_SERVICES -> {
            streamingFilter(data)?.let { filterSpec(DiscoverRequestType.DISCOVER_TV, it) }
        }

        SeerrSliderType.TMDB_MOVIE_GENRE -> {
            filterSpec(DiscoverRequestType.DISCOVER_MOVIES, DiscoverFilter(genreIds = data.toIntList()))
        }

        SeerrSliderType.TMDB_TV_GENRE -> {
            filterSpec(DiscoverRequestType.DISCOVER_TV, DiscoverFilter(genreIds = data.toIntList()))
        }

        SeerrSliderType.TMDB_MOVIE_KEYWORD -> {
            filterSpec(DiscoverRequestType.DISCOVER_MOVIES, DiscoverFilter(keywordIds = data.toIntList()))
        }

        SeerrSliderType.TMDB_TV_KEYWORD -> {
            filterSpec(DiscoverRequestType.DISCOVER_TV, DiscoverFilter(keywordIds = data.toIntList()))
        }

        // The rows below can't be filtered by certification, so they are hidden in kids mode
        SeerrSliderType.TMDB_STUDIO -> {
            if (kids != null) return null
            CustomSliderSpec(sliderId, title, DiscoverRequestType.UNKNOWN, null) { seerrService ->
                seerrService.api.searchApi
                    .discoverMoviesStudioStudioIdGet(studioId = data, page = 1)
                    .results
                    ?.map { seerrService.createDiscoverItem(it) }
                    .orEmpty()
            }
        }

        SeerrSliderType.TMDB_NETWORK -> {
            if (kids != null) return null
            CustomSliderSpec(sliderId, title, DiscoverRequestType.UNKNOWN, null) { seerrService ->
                seerrService.api.searchApi
                    .discoverTvNetworkNetworkIdGet(networkId = data, page = 1)
                    .results
                    ?.map { seerrService.createDiscoverItem(it) }
                    .orEmpty()
            }
        }

        SeerrSliderType.TMDB_SEARCH -> {
            if (kids != null) return null
            CustomSliderSpec(sliderId, title, DiscoverRequestType.UNKNOWN, null) { seerrService ->
                seerrService.search(data).map { seerrService.createDiscoverItem(it) }
            }
        }

        else -> {
            null
        }
    }
}

/**
 * Get all the sliders configured on the Seerr server (built-in and custom), in the admin's order.
 * Returns null if they can't be fetched.
 */
suspend fun fetchSeerrSliders(seerrService: SeerrService): List<DiscoverSlider>? =
    try {
        seerrService.api.settingsApi.settingsDiscoverGet()
    } catch (ex: CancellationException) {
        throw ex
    } catch (ex: Exception) {
        Timber.e(ex, "Error getting Seerr discover sliders")
        null
    }

/**
 * Fetch the enabled custom sliders, in the admin's order.
 *
 * Built-in sliders are skipped since Wholphin already has its own rows for them.
 *
 * @param sort how to sort the rows based on a filter (streaming services, genres, keywords), null for Seerr's default
 * @param kids if not null, only show titles allowed for this certification
 */
suspend fun fetchCustomDiscoverRows(
    seerrService: SeerrService,
    sliders: List<DiscoverSlider>,
    sort: DiscoverSortAndDirection? = null,
    kids: KidsCertification? = null,
): List<CustomDiscoverRow> {
    val specs =
        sliders
            .filter { it.enabled == true && it.isBuiltIn != true }
            .mapNotNull { it.toSpec(sort, kids) }
    Timber.v("Got %s custom Seerr sliders", specs.size)
    return coroutineScope {
        specs
            .map { spec ->
                async {
                    val items =
                        try {
                            spec.fetch.invoke(seerrService)
                        } catch (ex: CancellationException) {
                            throw ex
                        } catch (ex: Exception) {
                            Timber.e(ex, "Error getting items for Seerr slider %s", spec.title)
                            emptyList()
                        }
                    if (items.isEmpty()) {
                        null
                    } else {
                        CustomDiscoverRow(
                            sliderId = spec.sliderId,
                            row =
                                DiscoverRowData(
                                    title = StringStringProvider(spec.title),
                                    items = DataLoadingState.Success(items),
                                    type = spec.type,
                                ),
                            viewMore =
                                spec.filter?.let {
                                    Destination.DiscoverMoreResult(
                                        type = spec.type,
                                        initialFilter = it,
                                        titleOverride = StringStringProvider(spec.title),
                                        startIndex = 0,
                                    )
                                },
                        )
                    }
                }
            }.awaitAll()
            .filterNotNull()
    }
}

/**
 * The newest titles on all the streaming services sliders (home page row), newest first, without duplicates.
 * Prefers the last [days] days, and widens to the last 60 days if that gives too few titles.
 */
suspend fun fetchLatestOnPlatforms(
    seerrService: SeerrService,
    sliders: List<DiscoverSlider>,
    kids: KidsCertification?,
    days: Long = 7,
    maxItems: Int = 30,
): List<DiscoverItem> {
    val newest = DiscoverSortAndDirection(DiscoverSort.RELEASE_DATE, SortOrder.DESCENDING)
    val queries =
        sliders
            .filter { it.enabled == true && it.isBuiltIn != true }
            .mapNotNull { slider ->
                val type =
                    when (slider.type) {
                        SeerrSliderType.TMDB_MOVIE_STREAMING_SERVICES -> DiscoverRequestType.DISCOVER_MOVIES
                        SeerrSliderType.TMDB_TV_STREAMING_SERVICES -> DiscoverRequestType.DISCOVER_TV
                        else -> return@mapNotNull null
                    }
                val filter = slider.data?.let { streamingFilter(it) } ?: return@mapNotNull null
                val certification =
                    kids?.forType(if (type == DiscoverRequestType.DISCOVER_TV) SeerrItemType.TV else SeerrItemType.MOVIE)
                type to filter.copy(sortBy = newest, certificationLte = certification)
            }
    if (queries.isEmpty()) return emptyList()
    val all =
        coroutineScope {
            queries
                .map { (type, filter) ->
                    async {
                        try {
                            fetchWithFilter(seerrService, type, filter)
                        } catch (ex: CancellationException) {
                            throw ex
                        } catch (ex: Exception) {
                            Timber.e(ex, "Error getting latest titles")
                            emptyList()
                        }
                    }
                }.awaitAll()
                .flatten()
        }
    val today = LocalDate.now()
    val unique =
        all
            .filter { it.releaseDate != null && !it.releaseDate.isAfter(today) && it.posterUrl != null }
            .distinctBy { it.type to it.id }
            .sortedByDescending { it.releaseDate }
    val recent = unique.filter { !it.releaseDate!!.isBefore(today.minusDays(days)) }
    val result =
        if (recent.size >= 10) {
            recent
        } else {
            unique.filter { !it.releaseDate!!.isBefore(today.minusDays(60)) }
        }
    return result.take(maxItems)
}
