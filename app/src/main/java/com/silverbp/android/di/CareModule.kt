package com.silverbp.android.di

import com.silverbp.android.care.CareDashboardRepository
import com.silverbp.android.care.CareGrantRepository
import com.silverbp.android.core.db.SilverBpDatabase

/** Application-scoped care services, owned by [ServiceLocator]. */
internal class CareModule(private val services: ServiceLocator) {
    val careGrantRepository: CareGrantRepository by SilverBpDatabase.generationLazy {
        CareGrantRepository(
            services.database, services.syncDeviceId, services.syncCoordinator.clock, services.pairingKeyStore,
        )
    }

    val careDashboardRepository: CareDashboardRepository by SilverBpDatabase.generationLazy {
        CareDashboardRepository(careGrantRepository, services.database.syncDao().devicesFlow())
    }
}
