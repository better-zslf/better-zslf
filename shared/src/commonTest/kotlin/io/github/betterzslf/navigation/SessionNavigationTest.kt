package io.github.betterzslf.navigation

import io.github.betterzslf.Route
import io.github.betterzslf.canonicalRootStack
import io.github.betterzslf.popRootPage
import io.github.betterzslf.reconcileLoggedOutRoute
import io.github.betterzslf.reconcileShellAccess
import top.yukonga.miuix.kmp.nav.core.NavKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Logout uses the current product's admitted typed keys, not a compile-time edition boolean. */
class SessionNavigationTest {
    private data class OfflineFixture(val id: String) : NavKey
    private val fixtureNavigation = object : ProductNavigation by StandardNavigation {
        override val schemaId: String = "fixture.product.navigation"
        override fun accepts(key: NavKey): Boolean = key is OfflineFixture || StandardNavigation.accepts(key)
        override fun isOffline(key: NavKey): Boolean = key is OfflineFixture || StandardNavigation.isOffline(key)
    }

    @Test fun independentAcademicBindingAdmitsTheShellWithoutACampusSession() {
        val stack = mutableListOf<NavKey>(Route.Main, Route.Login)
        repeat(3) { stack.reconcileShellAccess(false, true) }
        assertEquals(listOf<NavKey>(Route.Main), stack)
    }

    @Test fun academicOnlyNativeDetailRemainsVisibleWhileCampusSessionIsAbsent() {
        val detail = Route.Page("scheduledetail", "fixture-local-selection")
        val stack = mutableListOf<NavKey>(Route.Main, detail)
        repeat(3) { stack.reconcileShellAccess(false, true) }
        assertEquals(listOf<NavKey>(Route.Main, detail), stack)
    }

    @Test fun losingBothIndependentAuthoritiesHidesProtectedDestinationsAgain() {
        val stack = mutableListOf<NavKey>(Route.Main, Route.Page("scheduledetail"))
        stack.reconcileShellAccess(false, false)
        assertEquals(listOf<NavKey>(Route.Login), stack)
        stack.reconcileShellAccess(false, true)
        assertEquals(listOf<NavKey>(Route.Main), stack) // Revoked details don't reappear under a new binding.
    }

    @Test fun admittedShellStillRejectsForeignKeysAndRetainsProductOfflineKeys() {
        val page = OfflineFixture("fixture")
        val stack = mutableListOf<NavKey>(Route.Main, Route.Login, page)
        stack.reconcileShellAccess(false, true, fixtureNavigation)
        assertEquals(listOf<NavKey>(Route.Main, page), stack)
        stack.reconcileShellAccess(true, false, StandardNavigation)
        assertEquals(listOf<NavKey>(Route.Main), stack)
    }

    @Test fun firstLoggedOutLaunchShowsLogin() {
        val stack = mutableListOf<NavKey>(Route.Main)
        stack.reconcileLoggedOutRoute()
        assertEquals(listOf<NavKey>(Route.Login), stack)
    }

    @Test fun restoredLegacyPrivatePagesAreRemovedFromThePublicProduct() {
        for (kind in listOf("water", "runimport", "runmanual", "runplan", "runsupplement", "extension:fixture")) {
            val stack = mutableListOf<NavKey>(Route.Main, Route.Login, Route.Page(kind))
            repeat(3) { stack.reconcileLoggedOutRoute(StandardNavigation) }
            assertEquals(listOf<NavKey>(Route.Login), stack)
        }
    }

    @Test fun rejectedTypedKeyCannotRemainInTheStandardLoggedOutStack() {
        val stack = mutableListOf<NavKey>(Route.Main, OfflineFixture("fixture"))
        stack.reconcileLoggedOutRoute(StandardNavigation)
        assertEquals(listOf<NavKey>(Route.Login), stack)
    }

    @Test fun currentProductKeepsItsTypedOfflineDestinationButNotTheHiddenShell() {
        val page = OfflineFixture("fixture")
        for (oldStack in listOf(listOf(Route.Main, Route.Login, page), listOf(Route.Main, page))) {
            val stack = oldStack.toMutableList()
            repeat(3) { stack.reconcileLoggedOutRoute(fixtureNavigation) }
            assertEquals(listOf<NavKey>(Route.Login, page), stack)
            assertTrue(stack.popRootPage(page))
            assertFalse(stack.popRootPage())
            assertEquals(listOf<NavKey>(Route.Login), stack)
        }
    }

    @Test fun protectedPageIsRemovedRatherThanHiddenOnLogout() {
        val stack = mutableListOf<NavKey>(Route.Main, Route.Page("runtracker"))
        stack.reconcileLoggedOutRoute()
        assertEquals(listOf<NavKey>(Route.Login), stack)
    }

    @Test fun offlineDocumentAndReceiptRemainReachableAndBackStopsAtChooser() {
        val document = Route.Page("document", "privacy")
        val receipt = Route.Page("resetpassword")
        val stack = mutableListOf<NavKey>(Route.Main, Route.Page("runtracker"), receipt, document)
        repeat(3) { stack.reconcileLoggedOutRoute() }
        assertEquals(listOf<NavKey>(Route.Login, receipt, document), stack)
        assertTrue(stack.popRootPage(document))
        assertFalse(stack.popRootPage(document)) // Late Back from the outgoing document.
        assertTrue(stack.popRootPage(receipt))
        assertFalse(stack.popRootPage(Route.Login))
        assertEquals(listOf<NavKey>(Route.Login), stack)
    }

    @Test fun aLegacySavedChooserDoesNotEnterDisplayWithASecondRoot() {
        val legacy = StandardNavigation.encode(listOf(Route.Main, Route.Login))
        val saver = productBackStackSaver(StandardNavigation, Route.Login) {
            canonicalRootStack(it, shellAdmitted = false, StandardNavigation)
        }
        val stack = requireNotNull(saver.restore(legacy))
        assertEquals(listOf<NavKey>(Route.Login), stack.toList())
        assertFalse(stack.popRootPage())
        stack.reconcileShellAccess(hasCampusSession = true, hasAcademicBinding = false)
        assertEquals(listOf<NavKey>(Route.Main), stack.toList())
        assertFalse(stack.popRootPage())
    }

    @Test fun anOfflinePageRemainsAboveTheShellAfterAutomaticLogin() {
        val offline = OfflineFixture("fixture")
        val stack = mutableListOf<NavKey>(Route.Login, offline)
        stack.reconcileShellAccess(true, false, fixtureNavigation)
        assertEquals(listOf<NavKey>(Route.Main, offline), stack)
        assertTrue(stack.popRootPage(offline))
        assertFalse(stack.popRootPage())
    }
}
