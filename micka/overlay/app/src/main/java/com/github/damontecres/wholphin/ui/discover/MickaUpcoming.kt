package com.github.damontecres.wholphin.ui.discover

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.github.damontecres.wholphin.api.seerr.model.DownloadingItem
import com.github.damontecres.wholphin.api.seerr.model.Episode
import com.github.damontecres.wholphin.api.seerr.model.MediaRequest
import com.github.damontecres.wholphin.api.seerr.model.MovieDetails
import com.github.damontecres.wholphin.api.seerr.model.TvDetails
import com.github.damontecres.wholphin.data.model.BaseItem
import com.github.damontecres.wholphin.data.model.DiscoverItem
import com.github.damontecres.wholphin.data.model.RequestStatus
import com.github.damontecres.wholphin.data.model.SeerrAvailability
import com.github.damontecres.wholphin.data.model.SeerrItemType
import com.github.damontecres.wholphin.services.SeerrService
import com.github.damontecres.wholphin.ui.launchIO
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.itemsApi
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ItemFields
import org.jellyfin.sdk.model.api.SeriesStatus
import org.jellyfin.sdk.model.api.request.GetItemsRequest
import timber.log.Timber
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

private val dayFormatter = DateTimeFormatter.ofPattern("EEE d MMM", Locale.FRENCH)
private val longDayFormatter = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.FRENCH)

private fun parseDate(value: String?): LocalDate? =
    try {
        value?.takeIf { it.length >= 10 }?.let { LocalDate.parse(it.substring(0, 10)) }
    } catch (ex: Exception) {
        null
    }

/**
 * "aujourd'hui", "demain" or eg "mer. 3 déc."
 */
fun formatDay(
    date: LocalDate,
    long: Boolean = false,
): String {
    val today = LocalDate.now()
    return when (date) {
        today -> "aujourd'hui"
        today.plusDays(1) -> "demain"
        else -> date.format(if (long) longDayFormatter else dayFormatter)
    }
}

private fun Episode.code(): String = "S${seasonNumber ?: 0}E${episodeNumber ?: 0}"

/**
 * eg "45 % · 12 min", from Sonarr/Radarr's queue as reported by Seerr
 */
private fun downloadCaption(downloads: List<DownloadingItem>): String {
    val size = downloads.sumOf { it.propertySize ?: 0L }
    val left = downloads.sumOf { it.sizeLeft ?: 0L }
    val percent = if (size > 0) ((size - left) * 100 / size).toInt().coerceIn(0, 100) else 0
    val timeLeft =
        downloads
            .firstNotNullOfOrNull { it.timeLeft?.takeIf { t -> t.isNotBlank() } }
            ?.let { formatTimeLeft(it) }
    val files = if (downloads.size > 1) " · ${downloads.size} fichiers" else ""
    return "⬇ $percent %" + (timeLeft?.let { " · $it" } ?: "") + files
}

/**
 * Sonarr/Radarr time left, eg "00:12:30" or "1.02:00:00" -> "12 min" / "26 h"
 */
private fun formatTimeLeft(value: String): String? {
    val days = value.substringBefore(".", "").toIntOrNull() ?: 0
    val parts = value.substringAfter(".").split(":")
    if (parts.size < 2) return null
    val hours = (parts[0].toIntOrNull() ?: return null) + days * 24
    val minutes = parts[1].toIntOrNull() ?: return null
    return if (hours > 0) "$hours h" else "${minutes.coerceAtLeast(1)} min"
}

private val monthFormatter = DateTimeFormatter.ofPattern("MMM yyyy", Locale.FRENCH)

/**
 * Day, with the year when it isn't this year
 */
private fun formatRelease(date: LocalDate): String =
    if (date.year == LocalDate.now().year) {
        formatDay(date)
    } else {
        date.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.FRENCH))
    }

/** French "chronologie des médias": rental VOD about 4 months after the cinema release */
private const val FR_VOD_DELAY_MONTHS = 4L

/**
 * Release dates of a country from TMDB (via Seerr), by TMDB type:
 * 1 premiere, 2 limited, 3 theatrical, 4 digital, 5 physical, 6 TV
 */
private fun MovieDetails.tmdbReleaseDates(
    country: String,
    vararg types: Int,
): List<LocalDate> =
    releases
        ?.results
        ?.filter { it.iso31661 == country }
        ?.flatMap { it.releaseDates.orEmpty() }
        ?.filter { types.contains(it.type ?: -1) }
        ?.mapNotNull { parseDate(it.releaseDate) }
        ?.sorted()
        .orEmpty()

/**
 * When a requested movie should be available, French dates first:
 * cinema, VOD (known, or estimated from the French cinema release), else US VOD
 */
private fun movieReleaseCaption(movie: MovieDetails): String? {
    val today = LocalDate.now()
    val frCinema = movie.tmdbReleaseDates("FR", 3, 2).firstOrNull()
    val frDigital = movie.tmdbReleaseDates("FR", 4).firstOrNull()
    val usDigital = movie.tmdbReleaseDates("US", 4).firstOrNull()
    val anyCinema = frCinema ?: parseDate(movie.releaseDate)

    return when {
        frDigital != null && frDigital.isAfter(today) -> {
            if (frCinema != null && frCinema.isAfter(today)) {
                "Ciné ${formatRelease(frCinema)} · VOD ${formatRelease(frDigital)}"
            } else {
                "VOD FR le ${formatRelease(frDigital)}"
            }
        }

        frDigital != null -> {
            null
        }

        frCinema != null -> {
            val estimate = frCinema.plusMonths(FR_VOD_DELAY_MONTHS)
            when {
                frCinema.isAfter(today) -> "Ciné ${formatRelease(frCinema)} · VOD ~${estimate.format(monthFormatter)}"
                estimate.isAfter(today) -> "VOD FR ~${estimate.format(monthFormatter)}"
                else -> null
            }
        }

        usDigital != null && usDigital.isAfter(today) -> {
            "VOD US le ${formatRelease(usDigital)}"
        }

        anyCinema != null && anyCinema.isAfter(today) && usDigital == null -> {
            "Au ciné le ${formatRelease(anyCinema)}"
        }

        else -> {
            null
        }
    }
}

/**
 * When a requested series (or its next season) starts airing
 */
private fun tvReleaseCaption(tv: TvDetails): String? {
    val today = LocalDate.now()
    val firstAir = parseDate(tv.firstAirDate)
    if (firstAir != null && firstAir.isAfter(today)) return "Sortie le ${formatRelease(firstAir)}"
    val next = tv.nextEpisodeToAir
    val nextDate = parseDate(next?.airDate)
    if (next != null && nextDate != null && !nextDate.isBefore(today)) {
        return if ((next.episodeNumber ?: 0) <= 1) {
            "Saison ${next.seasonNumber ?: 1} le ${formatRelease(nextDate)}"
        } else {
            "${next.code()} le ${formatRelease(nextDate)}"
        }
    }
    return tv.seasons
        ?.filter { (it.seasonNumber ?: 0) > 0 }
        ?.mapNotNull { season -> parseDate(season.airDate)?.takeIf { it.isAfter(today) }?.let { season to it } }
        ?.minByOrNull { it.second }
        ?.let { (season, date) -> "Saison ${season.seasonNumber} le ${formatRelease(date)}" }
}

private fun longRelease(date: LocalDate): String =
    date.format(
        DateTimeFormatter.ofPattern(if (date.year == LocalDate.now().year) "d MMMM" else "d MMMM yyyy", Locale.FRENCH),
    )

/**
 * ISO date from TMDB to eg "27 nov. 2026"
 */
fun mickaDate(value: String): String = parseDate(value)?.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.FRENCH)) ?: value

/**
 * Release line on a movie page, French dates first, eg
 * "Au cinéma depuis le 27 novembre · VOD vers mars 2027"
 */
fun movieReleaseInfo(movie: MovieDetails): String? {
    val today = LocalDate.now()
    val recent = today.minusMonths(6)
    val frCinema = movie.tmdbReleaseDates("FR", 3, 2).firstOrNull()
    val frDigital = movie.tmdbReleaseDates("FR", 4).firstOrNull()
    val usDigital = movie.tmdbReleaseDates("US", 4).firstOrNull()
    val parts = mutableListOf<String>()
    if (frCinema != null && frCinema.isAfter(recent)) {
        parts += if (frCinema.isAfter(today)) "Au cinéma le ${longRelease(frCinema)}" else "Au cinéma depuis le ${longRelease(frCinema)}"
    }
    when {
        frDigital != null -> {
            if (frDigital.isAfter(today)) {
                parts += "En VOD le ${longRelease(frDigital)}"
            } else if (frDigital.isAfter(recent)) {
                parts += "En VOD depuis le ${longRelease(frDigital)}"
            }
        }

        frCinema != null -> {
            val estimate = frCinema.plusMonths(FR_VOD_DELAY_MONTHS)
            if (estimate.isAfter(today)) {
                parts += "VOD vers ${estimate.format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.FRENCH))} (estimation)"
            }
        }

        usDigital != null && usDigital.isAfter(today) -> {
            parts += "VOD aux USA le ${longRelease(usDigital)}"
        }
    }
    if (parts.isEmpty() && frCinema == null) {
        parseDate(movie.releaseDate)?.takeIf { it.isAfter(today) }?.let { parts += "Au cinéma le ${longRelease(it)}" }
    }
    return parts.joinToString(" · ").ifEmpty { null }
}

/**
 * Release line on a series page, eg "Sortie le 25 déc."
 */
fun tvReleaseInfo(tv: TvDetails): String? = tvReleaseCaption(tv)

@Composable
fun MickaReleaseInfo(
    text: String?,
    modifier: Modifier = Modifier,
) {
    text?.let {
        Text(
            text = it,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = modifier,
        )
    }
}

private fun requestCaption(
    request: MediaRequest,
    item: DiscoverItem,
    movie: MovieDetails? = null,
    tv: TvDetails? = null,
): String {
    val downloads = request.media?.downloadStatus.orEmpty()
    if (downloads.isNotEmpty()) return downloadCaption(downloads)
    return when (RequestStatus.from(request.status)) {
        RequestStatus.PENDING -> {
            "En attente de validation"
        }

        RequestStatus.FAILURE -> {
            "Échec de la demande"
        }

        else -> {
            val release = item.releaseDate
            movie?.let { movieReleaseCaption(it) }
                ?: tv?.let { tvReleaseCaption(it) }
                ?: if (item.type == SeerrItemType.MOVIE && movie == null && release != null && release.isAfter(LocalDate.now())) {
                    "Sortie le ${formatRelease(release)}"
                } else {
                    "En recherche…"
                }
        }
    }
}

/**
 * Requests not available yet: waiting for approval, searching, or downloading (with progress)
 */
suspend fun fetchInProgressRequests(seerrService: SeerrService): List<DiscoverItem> {
    val requests =
        seerrService.api.requestApi
            .requestGet(take = 50)
            .results
            .orEmpty()
    val active =
        requests
            .filter { request ->
                val status = SeerrAvailability.from(request.media?.status)
                val requestStatus = RequestStatus.from(request.status)
                requestStatus != RequestStatus.DECLINED &&
                    (
                        status == SeerrAvailability.PENDING ||
                            status == SeerrAvailability.PROCESSING ||
                            // Ongoing series: only while an episode is downloading
                            (status == SeerrAvailability.PARTIALLY_AVAILABLE && !request.media?.downloadStatus.isNullOrEmpty())
                    )
            }.distinctBy { it.type to it.media?.tmdbId }
            .take(25)
    val semaphore = Semaphore(4)
    val items =
        coroutineScope {
            active
                .map { request ->
                    async {
                        semaphore.withPermit {
                            val tmdbId = request.media?.tmdbId ?: return@withPermit null
                            try {
                                when (SeerrItemType.fromString(request.type)) {
                                    SeerrItemType.MOVIE -> {
                                        val movie = seerrService.api.moviesApi.movieMovieIdGet(movieId = tmdbId)
                                        val item = seerrService.createDiscoverItem(movie)
                                        item.copy(cardCaption = requestCaption(request, item, movie)) to request
                                    }

                                    SeerrItemType.TV -> {
                                        val tv = seerrService.api.tvApi.tvTvIdGet(tvId = tmdbId)
                                        val item = seerrService.createDiscoverItem(tv)
                                        item.copy(cardCaption = requestCaption(request, item, tv = tv)) to request
                                    }

                                    else -> {
                                        null
                                    }
                                }
                            } catch (ex: CancellationException) {
                                throw ex
                            } catch (ex: Exception) {
                                Timber.e(ex, "Error getting request item %s", tmdbId)
                                null
                            }
                        }
                    }
                }.awaitAll()
                .filterNotNull()
        }
    // Downloading first, then the rest in request order
    return items
        .sortedBy { (_, request) -> if (request.media?.downloadStatus.isNullOrEmpty()) 1 else 0 }
        .map { it.first }
}

/**
 * Next episode to air for the continuing series of the Jellyfin library, soonest first
 */
suspend fun fetchUpcomingEpisodes(
    api: ApiClient,
    seerrService: SeerrService,
    maxDays: Long = 60,
): List<DiscoverItem> {
    val series =
        api.itemsApi
            .getItems(
                GetItemsRequest(
                    recursive = true,
                    includeItemTypes = listOf(BaseItemKind.SERIES),
                    seriesStatus = listOf(SeriesStatus.CONTINUING),
                    fields = listOf(ItemFields.PROVIDER_IDS),
                    enableTotalRecordCount = false,
                    limit = 300,
                ),
            ).content.items
    val tmdbIds =
        series
            .mapNotNull { dto ->
                dto.providerIds
                    ?.entries
                    ?.firstOrNull { it.key.equals("Tmdb", ignoreCase = true) }
                    ?.value
                    ?.toIntOrNull()
            }.distinct()
    val today = LocalDate.now()
    val semaphore = Semaphore(4)
    return coroutineScope {
        tmdbIds
            .map { tmdbId ->
                async {
                    semaphore.withPermit {
                        try {
                            val tv = seerrService.api.tvApi.tvTvIdGet(tvId = tmdbId)
                            val next = tv.nextEpisodeToAir ?: return@withPermit null
                            val date = parseDate(next.airDate) ?: return@withPermit null
                            if (date.isBefore(today) || date.isAfter(today.plusDays(maxDays))) return@withPermit null
                            seerrService
                                .createDiscoverItem(tv)
                                .copy(cardCaption = "${next.code()} · ${formatDay(date)}", releaseDate = date)
                        } catch (ex: CancellationException) {
                            throw ex
                        } catch (ex: Exception) {
                            Timber.e(ex, "Error getting next episode for %s", tmdbId)
                            null
                        }
                    }
                }
            }.awaitAll()
            .filterNotNull()
            .sortedBy { it.releaseDate }
    }
}

/**
 * "Prochain épisode" line on a Jellyfin series page
 */
@HiltViewModel
class MickaNextEpisodeViewModel
    @Inject
    constructor(
        private val seerrService: SeerrService,
    ) : ViewModel() {
        val text = MutableStateFlow<String?>(null)
        private var loadedFor: Int? = null

        fun load(tmdbId: Int) {
            if (loadedFor == tmdbId) return
            loadedFor = tmdbId
            viewModelScope.launchIO {
                try {
                    val tv = seerrService.api.tvApi.tvTvIdGet(tvId = tmdbId)
                    val next = tv.nextEpisodeToAir
                    val date = parseDate(next?.airDate)
                    text.value =
                        if (next != null && date != null && !date.isBefore(LocalDate.now())) {
                            val name = next.name?.takeIf { it.isNotBlank() }?.let { " « $it »" } ?: ""
                            "Prochain épisode : ${next.code()}$name, ${formatDay(date, long = true)}"
                        } else {
                            null
                        }
                } catch (ex: CancellationException) {
                    throw ex
                } catch (ex: Exception) {
                    Timber.w(ex, "No next episode for %s", tmdbId)
                }
            }
        }
    }

@Composable
fun MickaNextEpisode(
    series: BaseItem,
    modifier: Modifier = Modifier,
) {
    val dto = series.data
    if (dto.status?.equals("Continuing", ignoreCase = true) != true) return
    val tmdbId =
        dto.providerIds
            ?.entries
            ?.firstOrNull { it.key.equals("Tmdb", ignoreCase = true) }
            ?.value
            ?.toIntOrNull() ?: return
    val viewModel: MickaNextEpisodeViewModel = hiltViewModel(key = "micka_next_episode_$tmdbId")
    LaunchedEffect(tmdbId) {
        viewModel.load(tmdbId)
    }
    val text by viewModel.text.collectAsState()
    text?.let {
        Text(
            text = it,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = modifier,
        )
    }
}
