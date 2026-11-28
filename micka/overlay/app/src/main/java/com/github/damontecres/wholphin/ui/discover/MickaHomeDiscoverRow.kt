package com.github.damontecres.wholphin.ui.discover

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.damontecres.wholphin.data.ServerRepository
import com.github.damontecres.wholphin.data.model.DiscoverItem
import com.github.damontecres.wholphin.services.NavigationManager
import com.github.damontecres.wholphin.services.SeerrServerRepository
import com.github.damontecres.wholphin.services.SeerrService
import com.github.damontecres.wholphin.ui.launchIO
import com.github.damontecres.wholphin.ui.util.StringStringProvider
import com.github.damontecres.wholphin.util.DataLoadingState
import com.github.damontecres.wholphin.util.DiscoverRequestType
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import org.jellyfin.sdk.api.client.ApiClient
import timber.log.Timber
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

/**
 * Home page rows from Seerr: requests in progress (with download progress), next episodes of the library's
 * continuing series, and the newest titles on the streaming services rows configured in Seerr
 */
@HiltViewModel
class MickaHomeDiscoverViewModel
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        private val seerrService: SeerrService,
        private val api: ApiClient,
        val navigationManager: NavigationManager,
        private val serverRepository: ServerRepository,
        seerrServerRepository: SeerrServerRepository,
    ) : ViewModel() {
        val inProgress = MutableStateFlow<List<DiscoverItem>>(emptyList())
        val upcoming = MutableStateFlow<List<DiscoverItem>>(emptyList())
        val items = MutableStateFlow<List<DiscoverItem>>(emptyList())
        val currentSeerr = seerrServerRepository.current

        private var lastLoad = 0L
        private var lastProgressLoad = 0L

        fun load() {
            val now = System.currentTimeMillis()
            // Download progress changes quickly: refresh it each time the home page is shown (at most every 30s)
            if (now - lastProgressLoad > PROGRESS_RELOAD_INTERVAL_MS) {
                lastProgressLoad = now
                viewModelScope.launchIO {
                    inProgress.value = safely("requests") { fetchInProgressRequests(seerrService) } ?: inProgress.value
                }
            }
            if (items.value.isNotEmpty() && now - lastLoad < RELOAD_INTERVAL_MS) return
            lastLoad = now
            viewModelScope.launchIO {
                // Fails silently (no row) when no Seerr server is set up
                val sliders = fetchSeerrSliders(seerrService) ?: return@launchIO
                val kids = KidsCertification.from(serverRepository)
                items.value = safely("latest") { fetchLatestOnPlatforms(seerrService, sliders, kids) } ?: emptyList()
            }
            viewModelScope.launchIO {
                upcoming.value = safely("upcoming") { fetchUpcomingEpisodes(api, seerrService) } ?: upcoming.value
            }
        }

        private suspend fun <T> safely(
            name: String,
            block: suspend () -> T,
        ): T? =
            try {
                block.invoke()
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                Timber.e(ex, "Error loading home row %s", name)
                null
            }

        fun quickRequest(
            item: DiscoverItem,
            is4k: Boolean,
        ) {
            viewModelScope.launchIO {
                MickaQuickRequest.request(context, seerrService, item, is4k)
                lastProgressLoad = 0L
                inProgress.value = safely("requests") { fetchInProgressRequests(seerrService) } ?: inProgress.value
            }
        }

        companion object {
            private const val RELOAD_INTERVAL_MS = 30 * 60 * 1000L
            private const val PROGRESS_RELOAD_INTERVAL_MS = 30 * 1000L
        }
    }

@Composable
fun MickaHomeDiscoverRow(
    modifier: Modifier = Modifier,
    viewModel: MickaHomeDiscoverViewModel = hiltViewModel(),
) {
    LaunchedEffect(Unit) {
        viewModel.load()
    }
    val inProgress by viewModel.inProgress.collectAsState()
    val upcoming by viewModel.upcoming.collectAsState()
    val items by viewModel.items.collectAsState()
    val currentSeerr by viewModel.currentSeerr.collectAsState(null)
    var quickRequestItem by remember { mutableStateOf<DiscoverItem?>(null) }

    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier,
    ) {
        MickaRow("Mes demandes en cours", inProgress, viewModel.navigationManager) { quickRequestItem = it }
        MickaRow("À venir dans mes séries", upcoming, viewModel.navigationManager) { quickRequestItem = it }
        MickaRow("Sorties récentes sur mes plateformes", items, viewModel.navigationManager) { quickRequestItem = it }
    }
    quickRequestItem?.let { item ->
        QuickRequestDialog(
            item = item,
            seerr = currentSeerr,
            navigationManager = viewModel.navigationManager,
            onRequest = viewModel::quickRequest,
            onDismissRequest = { quickRequestItem = null },
        )
    }
}

@Composable
private fun MickaRow(
    title: String,
    items: List<DiscoverItem>,
    navigationManager: NavigationManager,
    onLongClick: (DiscoverItem) -> Unit,
) {
    if (items.isEmpty()) return
    val focusRequester = remember { FocusRequester() }
    val row =
        remember(items) {
            DiscoverRowData(
                title = StringStringProvider(title),
                items = DataLoadingState.Success(items),
                type = DiscoverRequestType.UNKNOWN,
            )
        }
    DiscoverRow(
        row = row,
        onClickItem = { _, item -> navigationManager.navigateTo(item.destination) },
        onLongClickItem = { _, item -> onLongClick(item) },
        onCardFocus = {},
        focusRequester = focusRequester,
    )
}
