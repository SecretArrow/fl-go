package com.secretarrow.flgo.feature.airdrop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.secretarrow.flgo.core.data.model.Announcement
import com.secretarrow.flgo.core.data.model.AnnouncementSource
import com.secretarrow.flgo.core.designsystem.FlTextButton
import com.secretarrow.flgo.core.util.Formatters

/** Announcements feed with unseen badge, mark-all-read and refresh affordances. */
@Composable
internal fun AnnouncementsCard(
    announcements: List<Announcement>,
    unseenCount: Int,
    refreshing: Boolean,
    onAnnouncementTap: (Announcement) -> Unit,
    onMarkAllRead: () -> Unit,
    onRefresh: () -> Unit,
) {
    FlCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "Announcements",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "Docs, releases and faucet events",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (unseenCount > 0) {
                    Text(
                        text = "$unseenCount new",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier =
                            Modifier
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f), RoundedCornerShape(10.dp))
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                    FlTextButton(text = "Mark all read", onClick = onMarkAllRead)
                }
                IconButton(onClick = onRefresh) {
                    if (refreshing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Refresh faucet status and announcements",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            when {
                announcements.isEmpty() && refreshing -> SkeletonLines(lines = 3)
                announcements.isEmpty() ->
                    Text(
                        text = "No announcements yet — new docs changes, releases and faucet events land here.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                else ->
                    announcements.forEachIndexed { index, announcement ->
                        AnnouncementRow(announcement = announcement, onTap = onAnnouncementTap)
                        if (index < announcements.lastIndex) {
                            RowDivider()
                        }
                    }
            }
        }
    }
}

@Composable
private fun AnnouncementRow(
    announcement: Announcement,
    onTap: (Announcement) -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable { onTap(announcement) }
                .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SourceChip(source = announcement.source)
            if (!announcement.seen) {
                Box(
                    modifier =
                        Modifier
                            .size(8.dp)
                            .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(4.dp)),
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = Formatters.formatRelativeTime(announcement.publishedAtEpochMs),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = announcement.title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = announcement.summary,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SourceChip(source: AnnouncementSource) {
    val color =
        when (source) {
            AnnouncementSource.DOCS -> MaterialTheme.colorScheme.primary
            AnnouncementSource.RELEASES -> MaterialTheme.colorScheme.secondary
            AnnouncementSource.FAUCET -> MaterialTheme.colorScheme.tertiary
        }
    Text(
        text = source.name,
        style = MaterialTheme.typography.labelSmall,
        color = color,
        modifier =
            Modifier
                .background(color.copy(alpha = 0.15f), RoundedCornerShape(6.dp))
                .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}
