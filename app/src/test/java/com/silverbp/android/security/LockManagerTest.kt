package com.silverbp.android.security

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LockManagerTest {
    @Test fun `startup stays locked until settings have been loaded`() {
        val manager = LockManager()
        assertTrue(manager.locked.value)
        manager.bind(enabled = true, timeoutSeconds = 60)
        assertTrue(manager.locked.value)
    }

    @Test fun `disabled setting opens the initial gate`() {
        val manager = LockManager()
        manager.bind(enabled = false, timeoutSeconds = 60)
        assertFalse(manager.locked.value)
    }

    @Test fun `successful authentication explicitly opens the enabled gate`() {
        val manager = LockManager()
        manager.bind(enabled = true, timeoutSeconds = 60)
        manager.onUnlocked()
        assertFalse(manager.locked.value)
    }
}
