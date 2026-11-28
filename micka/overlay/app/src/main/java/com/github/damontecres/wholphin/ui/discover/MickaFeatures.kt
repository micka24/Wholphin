package com.github.damontecres.wholphin.ui.discover

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.api.seerr.model.RequestPostRequest
import com.github.damontecres.wholphin.data.ServerRepository
import com.github.damontecres.wholphin.data.model.DiscoverItem
import com.github.damontecres.wholphin.data.model.SeerrAvailability
import com.github.damontecres.wholphin.data.model.SeerrItemType
import com.github.damontecres.wholphin.services.CurrentSeerr
import com.github.damontecres.wholphin.services.NavigationManager
import com.github.damontecres.wholphin.services.SeerrServerRepository
import com.github.damontecres.wholphin.services.SeerrService
import com.github.damontecres.wholphin.ui.components.DialogItem
import com.github.damontecres.wholphin.ui.components.DialogPopup
import com.github.damontecres.wholphin.ui.launchIO
import com.github.damontecres.wholphin.ui.showToast
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import timber.log.Timber
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

/**
 * Kids mode: highest French certifications allowed for the current Jellyfin user, based on the parental
 * control of their Jellyfin profile ("Classification parentale maximale autorisée").
 *
 * TMDB uses different French certifications for movies (U, 10, 12, 16, 18) and series (TP, 10, 12, 16, 18).
 */
data class KidsCertification(
    val movie: String,
    val tv: String,
) {
    fun forType(type: SeerrItemType): String = if (type == SeerrItemType.TV) tv else movie

    companion object {
        /**
         * Returns null when the current Jellyfin user has no parental control (adult profile)
         */
        fun from(serverRepository: ServerRepository): KidsCertification? {
            val maxRating =
                serverRepository.currentUserDto
                    ?.policy
                    ?.maxParentalRating ?: return null
            return when {
                maxRating < 10 -> KidsCertification(movie = "U", tv = "TP")
                maxRating < 12 -> KidsCertification(movie = "10", tv = "10")
                maxRating < 16 -> KidsCertification(movie = "12", tv = "12")
                maxRating < 18 -> KidsCertification(movie = "16", tv = "16")
                else -> null
            }
        }
    }
}

/**
 * Request a movie or a whole series from a Discover row (long press), with Seerr's default server & profile
 */
object MickaQuickRequest {
    suspend fun request(
        context: Context,
        seerrService: SeerrService,
        item: DiscoverItem,
        is4k: Boolean,
    ) {
        try {
            val postRequest =
                when (item.type) {
                    SeerrItemType.MOVIE -> {
                        RequestPostRequest(
                            is4k = is4k,
                            mediaId = item.id,
                            mediaType = RequestPostRequest.MediaType.MOVIE,
                            tags = emptyList(),
                        )
                    }

                    SeerrItemType.TV -> {
                        val tv = seerrService.api.tvApi.tvTvIdGet(tvId = item.id)
                        val seasons =
                            tv.seasons
                                .orEmpty()
                                .mapNotNull { it.seasonNumber }
                                .filter { it > 0 }
                                .distinct()
                        RequestPostRequest(
                            is4k = is4k,
                            mediaId = item.id,
                            mediaType = RequestPostRequest.MediaType.TV,
                            seasons = seasons,
                            tags = emptyList(),
                        )
                    }

                    else -> {
                        return
                    }
                }
            seerrService.api.requestApi.requestPost(postRequest)
            showToast(context, "Demande envoyée : ${item.title.orEmpty()}${if (is4k) " (4K)" else ""}")
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: Exception) {
            Timber.e(ex, "Error requesting %s", item.id)
            showToast(context, "Impossible de demander ${item.title.orEmpty()} : ${ex.localizedMessage}")
        }
    }
}

/**
 * Dialog shown on a long press on a Discover card: request in 1080p / 4K, or open the details page
 */
@Composable
fun QuickRequestDialog(
    item: DiscoverItem,
    seerr: CurrentSeerr?,
    navigationManager: NavigationManager,
    onRequest: (DiscoverItem, Boolean) -> Unit,
    onDismissRequest: () -> Unit,
) {
    val isTv = item.type == SeerrItemType.TV
    val canRequest = if (isTv) seerr?.requestTvEnabled == true else seerr?.requestMovieEnabled == true
    val canRequest4k = if (isTv) seerr?.request4kTvEnabled == true else seerr?.request4kMovieEnabled == true
    val dialogItems =
        buildList {
            when (item.availability) {
                SeerrAvailability.AVAILABLE -> {
                    add(DialogItem("Déjà disponible : ouvrir", R.string.fa_play) { navigationManager.navigateTo(item.destination) })
                }

                SeerrAvailability.PENDING,
                SeerrAvailability.PROCESSING,
                -> {
                    add(DialogItem("Déjà demandé : voir la fiche", R.string.fa_clock) { navigationManager.navigateTo(item.destination) })
                }

                else -> {
                    if (canRequest) {
                        add(
                            DialogItem(
                                if (isTv) "Demander toute la série" else "Demander le film",
                                R.string.fa_cloud_arrow_down,
                            ) { onRequest(item, false) },
                        )
                    }
                    if (canRequest4k) {
                        add(
                            DialogItem(
                                if (isTv) "Demander toute la série en 4K" else "Demander en 4K",
                                R.string.fa_cloud_arrow_down,
                            ) { onRequest(item, true) },
                        )
                    }
                    add(DialogItem("Voir la fiche", R.string.fa_film) { navigationManager.navigateTo(item.destination) })
                }
            }
        }
    DialogPopup(
        showDialog = true,
        title = item.title.orEmpty(),
        dialogItems = dialogItems,
        onDismissRequest = onDismissRequest,
        dismissOnClick = true,
        waitToLoad = true,
    )
}

/**
 * Long press menu for any screen showing Discover cards, without changing that screen's view model
 */
@HiltViewModel
class MickaQuickRequestViewModel
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        private val seerrService: SeerrService,
        val navigationManager: NavigationManager,
        seerrServerRepository: SeerrServerRepository,
    ) : ViewModel() {
        val currentSeerr = seerrServerRepository.current

        fun request(
            item: DiscoverItem,
            is4k: Boolean,
        ) {
            viewModelScope.launchIO {
                MickaQuickRequest.request(context, seerrService, item, is4k)
            }
        }
    }

@Composable
fun MickaQuickRequestHost(
    item: DiscoverItem?,
    onDismissRequest: () -> Unit,
    viewModel: MickaQuickRequestViewModel = hiltViewModel(),
) {
    val seerr by viewModel.currentSeerr.collectAsState(null)
    item?.let {
        QuickRequestDialog(
            item = it,
            seerr = seerr,
            navigationManager = viewModel.navigationManager,
            onRequest = viewModel::request,
            onDismissRequest = onDismissRequest,
        )
    }
}
