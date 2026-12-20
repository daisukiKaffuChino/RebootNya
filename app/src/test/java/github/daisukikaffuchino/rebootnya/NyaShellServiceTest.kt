package github.daisukikaffuchino.rebootnya

import github.daisukikaffuchino.rebootnya.shizuku.NyaShellService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NyaShellServiceTest {

    private fun nullDevice(): File {
        val isWindows = System.getProperty("os.name").orEmpty().lowercase().contains("win")
        return File(if (isWindows) "NUL" else "/dev/null")
    }

    @Test
    fun executeCommandWithTimeout_returnsZeroOnSuccess() {
        val sh = SoftRebootHelperTest.resolvePosixShellOrSkip()
        val service = NyaShellService()
        val exitCode = service.executeCommandWithTimeout("true", 3000L, sh, nullDevice())
        assertEquals(0, exitCode)
    }

    @Test
    fun executeCommandWithTimeout_propagatesNonZeroExitCode() {
        val sh = SoftRebootHelperTest.resolvePosixShellOrSkip()
        val service = NyaShellService()
        val exitCode = service.executeCommandWithTimeout("exit 7", 3000L, sh, nullDevice())
        assertEquals(7, exitCode)
    }

    @Test
    fun executeCommandWithTimeout_returnsMinusTwoAndTerminatesOnTimeout() {
        val sh = SoftRebootHelperTest.resolvePosixShellOrSkip()
        val service = NyaShellService()
        val startMs = System.currentTimeMillis()
        val exitCode = service.executeCommandWithTimeout("sleep 10", 250L, sh, nullDevice())
        val elapsedMs = System.currentTimeMillis() - startMs
        assertEquals(-2, exitCode)
        assertTrue("Expected timeout to abort promptly, took ${elapsedMs}ms", elapsedMs < 3000L)
    }
}
