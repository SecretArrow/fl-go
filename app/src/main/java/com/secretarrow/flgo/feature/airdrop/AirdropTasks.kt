package com.secretarrow.flgo.feature.airdrop

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.secretarrow.flgo.core.data.model.TaskDifficulty
import com.secretarrow.flgo.core.designsystem.FlTextButton
import com.secretarrow.flgo.core.designsystem.LocalFlExtraColors
import com.secretarrow.flgo.nav.Nav

/** One checklist task card: checkbox, copy, detail line and the official links. */
@Composable
internal fun TaskCard(
    item: AirdropTaskItem,
    highlighted: Boolean,
    onToggle: (Boolean) -> Unit,
    nav: Nav,
) {
    val borderColor by animateColorAsState(
        targetValue =
            if (highlighted) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.outlineVariant
            },
        label = "taskBorder",
    )
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(18.dp))
                .border(
                    1.dp,
                    if (highlighted) borderColor.copy(alpha = 0.8f) else borderColor,
                    RoundedCornerShape(18.dp),
                ).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Checkbox(
                checked = item.done,
                onCheckedChange = onToggle,
                modifier = Modifier.testTag("task_done_${item.task.id}"),
            )
            Column(
                modifier = Modifier.padding(top = 10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = item.task.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (item.done) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = item.task.description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        val detail = item.task.detail
        if (!detail.isNullOrBlank()) {
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DifficultyBadge(difficulty = item.task.difficulty)
            Text(
                text = "",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.labelSmall,
            )
            item.task.links.forEach { link ->
                FlTextButton(text = link.label, onClick = { nav.openExternal(link.url) })
            }
        }
    }
}

@Composable
private fun DifficultyBadge(difficulty: TaskDifficulty) {
    val extra = LocalFlExtraColors.current
    val color =
        when (difficulty) {
            TaskDifficulty.Easy -> MaterialTheme.colorScheme.tertiary
            TaskDifficulty.Medium -> extra.warning
            TaskDifficulty.Hard -> MaterialTheme.colorScheme.error
        }
    Text(
        text = difficulty.name,
        style = MaterialTheme.typography.labelSmall,
        color = color,
        modifier =
            Modifier
                .background(color.copy(alpha = 0.15f), RoundedCornerShape(6.dp))
                .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}
