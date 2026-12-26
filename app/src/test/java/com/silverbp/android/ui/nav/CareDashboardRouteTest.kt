package com.silverbp.android.ui.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.URI
import java.net.URLDecoder

class CareDashboardRouteTest {
    @Test
    fun overviewDoesNotSelectAGrant() {
        assertEquals(Routes.CARE_DASHBOARD.substringBefore('?'), Routes.careDashboard())
        assertNull(Routes.careDashboardGrantId(null))
    }

    @Test
    fun peerSuppliedIdsStayWithinOneQueryArgument() {
        for (id in listOf("123-abc", "id-123", "null", "家人 / + %2F ?&grantId=other#fragment")) {
            val uri = URI(Routes.careDashboard(id))
            assertEquals(Routes.careDashboard(), uri.path)
            assertNull(uri.fragment)
            val argument = uri.rawQuery.split('&').single()
            assertEquals(Routes.ARG_CARE_GRANT_ID, argument.substringBefore('='))
            val value = URLDecoder.decode(argument.substringAfter('='), "UTF-8")
            assertNotEquals("null", value)
            assertEquals(id, Routes.careDashboardGrantId(value))
        }
    }
}
