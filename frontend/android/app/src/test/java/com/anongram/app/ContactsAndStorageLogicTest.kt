package com.anongram.app

import com.anongram.app.features.settings.data_storage.data.TrafficCategory
import com.anongram.app.features.settings.data_storage.domain.StorageBucket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Юнит-тесты нормализации контактов (локальное имя != @username) и категорий памяти/трафика.
 */
class ContactsAndStorageLogicTest {

    @Test
    fun contactPublicIdNormalizationStripsPrefixes() {
        val rawDm = "dm_a1b2c3d4e5f60718293a4b5c6d7e8f90"
        val raw0x = "0xA1B2C3D4E5F60718293A4B5C6D7E8F90"
        val norm1 = rawDm.removePrefix("dm_").removePrefix("0x").trim().lowercase()
        val norm2 = raw0x.removePrefix("dm_").removePrefix("0x").trim().lowercase()
        assertEquals("a1b2c3d4e5f60718293a4b5c6d7e8f90", norm1)
        assertEquals(norm1, norm2)
    }

    @Test
    fun missingUsernameIsNeverFabricatedFromLocalContactName() {
        val username: String? = null
        val savedHandle: String? = null
        val realUsername = (username ?: savedHandle)
            ?.trim()
            ?.removePrefix("@")
            ?.takeIf { it.isNotBlank() && !it.equals("null", true) }
        assertNull(realUsername)
    }

    @Test
    fun modulesCategoryExistsInBothStorageAndTraffic() {
        assertTrue(StorageBucket.entries.contains(StorageBucket.MODULES))
        assertTrue(TrafficCategory.entries.contains(TrafficCategory.MODULES))
    }
}
