package com.silverbp.android.ui.exercise

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.silverbp.android.R
import com.silverbp.android.analytics.toBpSession
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.exercise.ExerciseRepository
import com.silverbp.android.exercise.ExerciseSession
import com.silverbp.android.ui.components.AppTopBar
import com.silverbp.android.ui.exercise.components.RecentSessionsCard
import com.silverbp.android.ui.theme.AppSpacing
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

/**
 * Backs [ExerciseHistoryScreen] — the full cardio session list. Device-global:
 * exercise has NO member scoping (no memberId), so this lists EVERY session
 * regardless of the current member.
 */
class ExerciseHistoryViewModel(
    repo: ExerciseRepository = ServiceLocator.exerciseRepository,
) : ViewModel() {
    val sessions: StateFlow<List<ExerciseSession>> =
        repo.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
}

/**
 * Full cardio exercise history — every session (newest first), grouped by month,
 * unlike the Exercise hub's History card which only previews the 3 most recent.
 * Reuses [RecentSessionsCard] for the rows and the existing exercise-detail route.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExerciseHistoryScreen(
    onBack: () -> Unit,
    onOpenDetail: (String) -> Unit,
    onMeasureBp: () -> Unit,
    vm: ExerciseHistoryViewModel = viewModel(),
) {
    val sessions by vm.sessions.collectAsStateWithLifecycle()
    val engine = rememberWorkoutBpEngine()
    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.exercise_history_all_title),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.a11y_back),
                        )
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(horizontal = AppSpacing.screenH, vertical = AppSpacing.screenV),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
        ) {
            if (sessions.isEmpty()) {
                item {
                    Text(stringResource(R.string.exercise_history_empty), style = MaterialTheme.typography.bodyMedium)
                }
            } else {
                val zone = ZoneId.systemDefault()
                val monthFmt = DateTimeFormatter.ofPattern("yyyy/MM")
                // Sessions arrive newest-first; groupBy preserves encounter order,
                // so months (and rows within each) render newest-first.
                sessions.groupBy { YearMonth.from(it.startedAt.atZone(zone)) }
                    .forEach { (ym, monthSessions) ->
                        item(key = ym.toString()) {
                            Text(
                                text = stringResource(
                                    R.string.exercise_history_month_header,
                                    monthFmt.format(ym),
                                    monthSessions.size,
                                ),
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.padding(top = AppSpacing.itemGap),
                            )
                            RecentSessionsCard(
                                sessions = monthSessions,
                                onSessionClick = { onOpenDetail(it.id.toString()) },
                                titleRes = null,
                            ) { session ->
                                if (engine != null) SavedWorkoutBpContent(session.toBpSession(), engine, onMeasureBp)
                            }
                        }
                    }
            }
        }
    }
}
