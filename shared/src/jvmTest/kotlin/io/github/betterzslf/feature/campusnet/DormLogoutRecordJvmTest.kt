package io.github.betterzslf.feature.campusnet

import kotlin.test.Test
import kotlin.test.assertFalse

class DormLogoutRecordJvmTest {
    @Test fun theRecordNeverCarriesTheBroadbandPassword() {
        // Keep the structural guard alongside the common storage-behavior test.
        val fields = DormLogoutStore.Record::class.java.declaredFields.map { it.name }
        assertFalse(fields.any { it.contains("password", ignoreCase = true) }, fields.toString())
    }
}
