package io.github.betterzslf.ui.content

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class DocumentBodySessionTest {
    @Test fun oldImageResultCannotReplaceTheActiveBody() = runTest {
        val entered = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val body = DocumentBodySession("first body")
        assertTrue(body.resolve(backgroundScope) {
            withContext(NonCancellable) { entered.complete(Unit); gate.await() }
            "retired images"
        })
        entered.await()
        body.show("second body")
        gate.complete(Unit)
        runCurrent()
        assertEquals("second body", body.html)
        assertFalse(body.resolving)
        assertTrue(body.resolve(backgroundScope) { "second body with images" })
        runCurrent()
        assertEquals("second body with images", body.html)
        assertFalse(body.resolving)
        body.cancel()
    }
}
