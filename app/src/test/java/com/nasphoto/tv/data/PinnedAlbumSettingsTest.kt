/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.data

import com.nasphoto.tv.data.model.Album
import com.nasphoto.tv.data.model.NasAccount
import com.nasphoto.tv.data.model.NasConnection
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class PinnedAlbumSettingsTest {
    private val connection = NasConnection(
        host = "unit.invalid", accounts = listOf(NasAccount("a", "one"), NasAccount("b", "two")),
        activeAccountId = "a",
    )

    @Before
    fun setUp() {
        SettingsStore.updateNas { connection }
    }

    @After
    fun clear() {
        for (account in connection.accounts) {
            SettingsStore.updateNas { connection.withActiveAccount(account.id) }
            SettingsStore.retainReadablePins(emptyList())
        }
        SettingsStore.reset()
    }

    @Test
    fun newestFirstDoesNotChangeScreenSaverOrOtherAccounts() {
        SettingsStore.setDisplayAlbumEnabled("3", true)
        SettingsStore.togglePinnedAlbum("1")
        SettingsStore.togglePinnedAlbum("2")
        assertEquals(listOf("2", "1"), SettingsStore.pinnedAlbumIds)
        assertEquals(setOf("3"), SettingsStore.displayAlbumIds)
        SettingsStore.switchAccount("b")
        assertTrue(SettingsStore.pinnedAlbumIds.isEmpty())
        SettingsStore.togglePinnedAlbum("4")
        SettingsStore.switchAccount("a")
        SettingsStore.updateActiveAccount { it.copy(password = "updated") }
        assertEquals(listOf("2", "1"), SettingsStore.pinnedAlbumIds)
        SettingsStore.updateNas { it.copy(basePath = "/different") }
        assertTrue(SettingsStore.pinnedAlbumIds.isEmpty())
        SettingsStore.updateNas { connection }
        SettingsStore.retainReadablePins(listOf(Album("1", "still here", "", 1)))
        assertEquals(listOf("1"), SettingsStore.pinnedAlbumIds)
        SettingsStore.togglePinnedAlbum("1")
        assertTrue(SettingsStore.pinnedAlbumIds.isEmpty())
        SettingsStore.switchAccount("b")
        assertEquals(listOf("4"), SettingsStore.pinnedAlbumIds)
    }

    @Test
    fun removedAccountCannotDonateItsPinsToAReusedSlot() {
        SettingsStore.togglePinnedAlbum("1")
        assertTrue(SettingsStore.removeAccount("a"))
        SettingsStore.updateNas { connection }
        assertTrue(SettingsStore.pinnedAlbumIds.isEmpty())
    }
}
