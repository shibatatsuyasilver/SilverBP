package com.silverbp.android.ui.nav

import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import com.silverbp.android.ui.report.ReportScreen
import com.silverbp.android.ui.report.VisitSummaryScreen

/** Keep report entry points together as the reporting flow grows. */
internal fun NavGraphBuilder.reportRoutes(nav: NavHostController) {
    composable(Routes.REPORT) {
        ReportScreen(
            onClose = { nav.popBackStack() },
            onOpenVisitSummary = { nav.navigate(Routes.VISIT_SUMMARY) },
            onCsvExport = { nav.navigate(Routes.CSV_EXPORT) },
        )
    }
    composable(Routes.VISIT_SUMMARY) {
        VisitSummaryScreen(onClose = { nav.popBackStack() })
    }
}
