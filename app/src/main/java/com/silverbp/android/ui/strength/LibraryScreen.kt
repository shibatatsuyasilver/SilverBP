package com.silverbp.android.ui.strength

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.DirectionsRun
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Accessibility
import androidx.compose.material.icons.filled.FitnessCenter
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelfImprovement
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.silverbp.android.R
import com.silverbp.android.strength.BodyPart
import com.silverbp.android.strength.ExerciseCatalogItem
import com.silverbp.android.ui.components.AppTopBar
import com.silverbp.android.ui.components.ExpressiveFilterChip
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.theme.AppSpacing

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    onOpenDetail: (String) -> Unit,
    onBack: (() -> Unit)? = null,
    vm: ExerciseLibraryViewModel = viewModel(),
    header: (@Composable () -> Unit)? = null,
) {
    val state by vm.state.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            // Embedded as the Exercise hub's "動作庫" tab → no app bar (the tab
            // row already labels it). Only a standalone route passes onBack, which
            // restores the title + back arrow.
            if (onBack != null) {
                AppTopBar(
                    title = stringResource(R.string.strength_library_title),
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.a11y_back))
                        }
                    },
                )
            }
        },
    ) { padding ->
        // Keep filters in the same list so wrapped labels cannot push the results
        // beyond the bottom of the viewport at large font scales.
        LazyColumn(
            Modifier.fillMaxSize().padding(padding).imePadding(),
            contentPadding = PaddingValues(
                start = AppSpacing.screenH,
                end = AppSpacing.screenH,
                top = AppSpacing.itemGap,
                bottom = if (onBack == null) AppSpacing.fabClearance else AppSpacing.screenV,
            ),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
        ) {
            if (header != null) item { header() }
            item {
                OutlinedTextField(
                    value = state.query,
                    onValueChange = vm::setQuery,
                    placeholder = { Text(stringResource(R.string.strength_library_search_hint)) },
                    leadingIcon = { Icon(Icons.Filled.Search, null) },
                    singleLine = true,
                    shape = MaterialTheme.shapes.small,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surface,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                    ),
                    modifier = Modifier.fillMaxWidth().heightIn(min = AppSpacing.buttonHeight),
                )
            }
            item {
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
                    verticalArrangement = Arrangement.spacedBy(AppSpacing.tight),
                ) {
                    ExpressiveFilterChip(
                        label = stringResource(R.string.strength_filter_all),
                        selected = state.bodyPart == null && !state.savedOnly,
                        onClick = {
                            vm.setSavedOnly(false)
                            vm.setBodyPart(null)
                        },
                    )
                    BodyPart.entries.forEach { part ->
                        ExpressiveFilterChip(
                            label = stringResource(part.labelRes),
                            selected = state.bodyPart == part && !state.savedOnly,
                            onClick = {
                                vm.setSavedOnly(false)
                                vm.setBodyPart(if (state.bodyPart == part) null else part)
                            },
                        )
                    }
                    ExpressiveFilterChip(
                        label = stringResource(R.string.strength_saved),
                        selected = state.savedOnly,
                        onClick = { vm.setSavedOnly(!state.savedOnly) },
                        // The strength favourite tag is an identity colour (StrengthColors),
                        // surfaced here as the chip's leading dot.
                        leadingDotColor = FavoriteTagColor,
                    )
                }
            }
            if (state.items.isEmpty()) {
                item {
                    StandardCard {
                        Text(
                            stringResource(R.string.strength_library_empty),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                items(state.items, key = { it.id }) { item ->
                    ExerciseRow(
                        item = item,
                        onClick = { onOpenDetail(item.id) },
                        onToggleFavorite = { vm.toggleFavorite(item) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ExerciseRow(
    item: ExerciseCatalogItem,
    onClick: () -> Unit,
    onToggleFavorite: () -> Unit,
) {
    StandardCard(contentPadding = 0.dp) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(end = AppSpacing.tight),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clickable(onClick = onClick)
                    .heightIn(min = AppSpacing.touchTarget)
                    .padding(start = AppSpacing.compactCardPadding, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .background(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.shapes.small),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        bodyPartIcon(item.bodyPart),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(item.name, style = MaterialTheme.typography.titleMedium)
                    Text(
                        item.muscleGroups.joinToString("、"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconToggleButton(
                checked = item.isFavorite,
                onCheckedChange = { onToggleFavorite() },
                modifier = Modifier.size(AppSpacing.touchTarget),
            ) {
                Icon(
                    if (item.isFavorite) Icons.Filled.Star else Icons.Outlined.StarBorder,
                    contentDescription = stringResource(R.string.strength_favorite_a11y),
                    tint = if (item.isFavorite) FavoriteTagColor else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Leading icon for an exercise row, chosen by its primary body region. */
private fun bodyPartIcon(part: BodyPart): ImageVector = when (part) {
    BodyPart.UpperBody -> Icons.Filled.FitnessCenter
    BodyPart.LowerBody -> Icons.AutoMirrored.Filled.DirectionsRun
    BodyPart.Core -> Icons.Filled.SelfImprovement
    BodyPart.FullBody -> Icons.Filled.Accessibility
}
