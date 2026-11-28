package com.github.damontecres.wholphin.ui.discover

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.util.Version

/**
 * Readable version, eg "1.1.2 · build 9" instead of "v1.1.2-9-gc530f5c5"
 */
fun Version.mickaName(): String {
    val build = numCommits?.takeIf { it > 0 }?.let { " · build $it" } ?: ""
    return "$major.$minor.$patch$build"
}

/**
 * "Version installée 1.1.2 · build 8  →  Nouvelle version 1.1.2 · build 9"
 */
@Composable
fun MickaVersionChange(
    current: Version,
    next: Version,
    modifier: Modifier = Modifier,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(24.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier,
    ) {
        VersionLabel(
            label = stringResource(R.string.micka_installed_version),
            version = current.mickaName(),
            highlight = false,
        )
        Text(
            text = "→",
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        VersionLabel(
            label = stringResource(R.string.micka_new_version),
            version = next.mickaName(),
            highlight = true,
        )
    }
}

@Composable
private fun VersionLabel(
    label: String,
    version: String,
    highlight: Boolean,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = version,
            style = MaterialTheme.typography.titleLarge,
            color = if (highlight) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        )
    }
}
