package com.github.damontecres.wholphin.ui.discover

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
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
import javax.inject.Inject

/**
 * Home page row with the newest titles on the streaming services rows configured in Seerr
 */
@HiltViewModel
class MickaHomeDiscoverViewModel
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        private val seerrService: SeerrService,
        val navigationManager: NavigationManager,
        private val serverRepository: ServerRepository,
        seerrServerRepository: SeerrServerRepository,
    ) : ViewModel() {
        val items = MutableStateFlow<List<DiscoverItem>>(emptyList())
        val currentSeerr = seerrServerRepository.current

        private var lastLoad = 0L

        fun load() {
            val now = System.currentTimeMillis()
            if (items.value.isNotEmpty() && now - lastLoad < RELOAD_INTERVAL_MS) return
            lastLoad = now
            viewModelScope.launchIO {
                // Fails silently (no row) when no Seerr server is set up
                val sliders = fetchSeerrSliders(seerrService) ?: return@launchIO
                val kids = KidsCertification.from(serverRepository)
                items.value = fetchLatestOnPlatforms(seerrService, sliders, kids)
            }
        }

        fun quickRequest(
            item: DiscoverItem,
            is4k: Boolean,
        ) {
            viewModelScope.launchIO {
                MickaQuickRequest.request(context, seerrService, item, is4k)
            }
        }

        companion object {
            private const val RELOAD_INTERVAL_MS = 30 * 60 * 1000L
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
    val items by viewModel.items.collectAsState()
    val currentSeerr by viewModel.currentSeerr.collectAsState(null)
    var quickRequestItem by remember { mutableStateOf<DiscoverItem?>(null) }
    val focusRequester = remember { FocusRequester() }

    if (items.isNotEmpty()) {
        val row =
            remember(items) {
                DiscoverRowData(
                    title = StringStringProvider("Sorties récentes sur mes plateformes"),
                    items = DataLoadingState.Success(items),
                    type = DiscoverRequestType.UNKNOWN,
                )
            }
        DiscoverRow(
            row = row,
            onClickItem = { _, item -> viewModel.navigationManager.navigateTo(item.destination) },
            onLongClickItem = { _, item -> quickRequestItem = item },
            onCardFocus = {},
            focusRequester = focusRequester,
            modifier = modifier,
        )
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
