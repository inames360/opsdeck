package com.opsdeck.app.model

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 1.0.0-rc.7 architecture step 3: SFTP mutating calls return their own [SftpResult]. There is no shared
 * `lastWriteError`, so one call's failure text can never show up on another call.
 */
@RunWith(RobolectricTestRunner::class)
class Rc7SftpPerCallErrorTest {
    private val pool = SshPool()

    private val node = FleetNode(
        hostname = "edge-sftp",
        publicIp = "203.0.113.40",
        region = "Tokyo"
    )

    @Test
    fun `invalid paths fail with their own message before any connection`() = runBlocking {
        val mkdir = pool.files.createDirectory(node, "/")
        val rename = pool.files.renamePath(node, "/", "/srv/new")
        assertEquals(SftpResult.Failure("Invalid folder path"), mkdir)
        assertEquals(SftpResult.Failure("Invalid rename path"), rename)
        assertFalse(pool.files.createDirectory(node, "/./").isSuccess)
    }

    @Test
    fun `concurrent failures keep separate messages`() = runBlocking {
        val results = (1..20).map { i ->
            async(Dispatchers.IO) {
                if (i % 2 == 0) pool.files.createDirectory(node, "//")
                else pool.files.renamePath(node, "/srv/a", "/..")
            }
        }.map { it.await() }
        results.forEachIndexed { index, result ->
            val expected = if ((index + 1) % 2 == 0) "Invalid folder path" else "Invalid rename path"
            assertEquals(expected, result.errorOrNull)
        }
    }
}
