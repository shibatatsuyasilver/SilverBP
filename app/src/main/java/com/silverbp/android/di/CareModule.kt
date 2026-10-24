package com.silverbp.android.di

import com.silverbp.android.core.db.SilverBpDatabase
import com.silverbp.android.care.CareGrantRepository

/** Application-scoped care services, owned by [ServiceLocator]. */
internal class CareModule(private val services: ServiceLocator) {
    val careGrantRepository: CareGrantRepository by SilverBpDatabase.generationLazy {
        CareGrantRepository(
            services.database, services.syncDeviceId, services.syncCoordinator.clock, services.pairingKeyStore,
        )
    }
}
