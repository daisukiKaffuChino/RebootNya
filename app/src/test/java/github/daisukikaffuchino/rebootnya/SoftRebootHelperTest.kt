package github.daisukikaffuchino.rebootnya

import github.daisukikaffuchino.rebootnya.utils.NyaSettings
import github.daisukikaffuchino.rebootnya.utils.SoftRebootHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SoftRebootHelperTest {

    private val allMethods = listOf(
        NyaSettings.SOFT_REBOOT_METHOD.ZYGOTE,
        NyaSettings.SOFT_REBOOT_METHOD.SURFACEFLINGER,
        NyaSettings.SOFT_REBOOT_METHOD.KERNELSU_EMULATED,
        99
    )

    @Test
    fun allMethods_passPosixShellSyntaxCheck_outerAndInner() {
        for (method in allMethods) {
            val cmd = SoftRebootHelper.buildCommand(method)
            assertPosixSyntaxValid("outer(method=$method)", cmd)

            val innerBody = extractInnerShPayload(cmd)
            assertTrue("Expected inner detached sh -c payload for method=$method", innerBody.isNotEmpty())
            assertPosixSyntaxValid("inner(method=$method)", innerBody)
        }
    }

    @Test
    fun zygoteMethod_resetsRescuePartyRearmsZygiskEnsuresLspdAndStagesZygoteRestart() {
        val cmd = SoftRebootHelper.buildCommand(NyaSettings.SOFT_REBOOT_METHOD.ZYGOTE)

        assertTrue(cmd.contains("setprop persist.sys.rescue_level 0"))
        assertTrue(cmd.contains("setprop sys.rescue_boot_count 0"))
        assertTrue(cmd.contains("setprop crashrecovery.rescue_boot_count 0"))
        assertTrue(cmd.contains("pidof zn-daemon"))
        assertTrue(cmd.contains("/data/adb/ksu/bin/znctl"))
        assertTrue(cmd.contains("zygisk-ptrace64"))
        assertTrue(cmd.contains("ctl start"))
        assertTrue(cmd.contains("[ ! -f /data/adb/modules/zygisksu/disable ]"))
        assertTrue(cmd.contains("/data/adb/modules/zygisk_vector /data/adb/modules/zygisk_lsposed"))
        assertTrue(cmd.contains("pidof lspd"))
        assertTrue(cmd.contains("setprop ctl.stop zygote"))
        assertTrue(cmd.contains("setprop ctl.stop zygote_secondary"))
        assertTrue(cmd.contains("pidof system_server"))
        assertTrue(cmd.contains("setprop ctl.start zygote"))
        assertTrue(cmd.contains("setprop ctl.start zygote_secondary"))
        assertTrue(cmd.contains("setprop ctl.restart zygote"))
        assertTrue(cmd.contains("setsid sh -c"))

        // Slow daemon checks must live inside the detached payload so NyaShellService's 3s timeout
        // and the UI thread never block waiting on lspd/post-fs-data.
        val beforeDetached = cmd.substringBefore("if command -v setsid")
        assertFalse("LSPD wait loop must not run synchronously before setsid", beforeDetached.contains("pidof lspd"))
        assertFalse("Zygisk re-arm must not run synchronously before setsid", beforeDetached.contains("pidof zn-daemon"))
    }

    @Test
    fun surfaceFlingerMethod_stagesStopThenRestartsSurfaceFlingerAndFallsBackToZygote() {
        val cmd = SoftRebootHelper.buildCommand(NyaSettings.SOFT_REBOOT_METHOD.SURFACEFLINGER)

        assertTrue(cmd.contains("setprop persist.sys.rescue_level 0"))
        assertTrue(cmd.contains("setprop ctl.stop zygote"))
        assertTrue(cmd.contains("setprop ctl.stop zygote_secondary"))
        assertTrue(cmd.contains("pidof system_server"))
        assertTrue(cmd.contains("init.svc.surfaceflinger"))
        assertTrue(cmd.contains("setprop ctl.restart surfaceflinger"))
        assertTrue(cmd.contains("setprop ctl.start zygote"))
        assertTrue(cmd.contains("setprop ctl.start zygote_secondary"))
        assertTrue(cmd.contains("setsid sh -c"))
    }

    @Test
    fun ksuEmulatedMethod_probesKsudDetachedWithoutExecAndFallsBackToStagedZygote() {
        val cmd = SoftRebootHelper.buildCommand(NyaSettings.SOFT_REBOOT_METHOD.KERNELSU_EMULATED)

        assertTrue(cmd.contains("setprop persist.sys.rescue_level 0"))
        assertTrue(cmd.contains("setsid sh -c"))
        assertTrue(cmd.contains("/data/adb/ksu/bin/ksud"))
        assertTrue(cmd.contains("soft-reboot --help"))
        assertTrue(cmd.contains("\"\$_ksud\" soft-reboot || {"))
        assertFalse("Must not use `exec` inside persistent shell", cmd.contains("exec \"\$_k\""))
        assertTrue(cmd.contains("setprop ctl.stop zygote"))
        assertTrue(cmd.contains("setprop ctl.start zygote"))
    }

    @Test
    fun unknownMethod_fallsBackToZygoteCommand() {
        val defaultCmd = SoftRebootHelper.buildCommand(NyaSettings.SOFT_REBOOT_METHOD.ZYGOTE)
        val fallbackCmd = SoftRebootHelper.buildCommand(99)

        assertEquals(defaultCmd, fallbackCmd)
    }

    @Test
    fun zygoteMethod_executesExpectedSequenceWithMockBinaries() {
        val log = runCommandWithMockBinaries(
            method = NyaSettings.SOFT_REBOOT_METHOD.ZYGOTE,
            props = mapOf(
                "init.svc.zygote" to "stopped",
                "init.svc.zygote_secondary" to "stopped"
            )
        )

        val resetIdx = log.indexOf("setprop persist.sys.rescue_level 0")
        val stopZygoteIdx = log.indexOf("setprop ctl.stop zygote")
        val stopSecondaryIdx = log.indexOf("setprop ctl.stop zygote_secondary")
        val killSsIdx = log.indexOf("kill -9 4242")
        val startZygoteIdx = log.indexOf("setprop ctl.start zygote")
        val restartZygoteIdx = log.indexOf("setprop ctl.restart zygote")
        val startSecondaryIdx = log.indexOf("setprop ctl.start zygote_secondary")

        assertTrue("Expected RescueParty reset, log=$log", resetIdx >= 0)
        assertTrue("Expected ctl.stop zygote after reset, log=$log", stopZygoteIdx > resetIdx)
        assertTrue("Expected ctl.stop zygote_secondary after ctl.stop zygote, log=$log", stopSecondaryIdx > stopZygoteIdx)
        assertTrue("Expected kill -9 system_server after stop, log=$log", killSsIdx > stopSecondaryIdx)
        assertTrue("Expected ctl.start zygote after kill, log=$log", startZygoteIdx > killSsIdx)
        assertTrue("Expected ctl.restart zygote fallback when not running, log=$log", restartZygoteIdx > startZygoteIdx)
        assertTrue("Expected ctl.start zygote_secondary after zygote start, log=$log", startSecondaryIdx > restartZygoteIdx)
    }

    @Test
    fun surfaceFlingerMethod_restartsSurfaceFlingerAndStartsZygoteIfStopped() {
        val log = runCommandWithMockBinaries(
            method = NyaSettings.SOFT_REBOOT_METHOD.SURFACEFLINGER,
            props = mapOf(
                "init.svc.surfaceflinger" to "running",
                "init.svc.zygote" to "stopped",
                "init.svc.zygote_secondary" to "stopped"
            )
        )

        val stopZygoteIdx = log.indexOf("setprop ctl.stop zygote")
        val restartSfIdx = log.indexOf("setprop ctl.restart surfaceflinger")
        val startZygoteIdx = log.indexOf("setprop ctl.start zygote")
        val restartZygoteIdx = log.indexOf("setprop ctl.restart zygote")
        val startSecondaryIdx = log.indexOf("setprop ctl.start zygote_secondary")

        assertTrue("Expected ctl.stop zygote, log=$log", stopZygoteIdx >= 0)
        assertTrue("Expected ctl.restart surfaceflinger after stop, log=$log", restartSfIdx > stopZygoteIdx)
        assertTrue("Expected ctl.start zygote after surfaceflinger restart, log=$log", startZygoteIdx > restartSfIdx)
        assertTrue("Expected ctl.restart zygote fallback if still stopped, log=$log", restartZygoteIdx > startZygoteIdx)
        assertTrue("Expected ctl.start zygote_secondary after zygote recovery, log=$log", startSecondaryIdx > restartZygoteIdx)
    }

    @Test
    fun surfaceFlingerMethod_fallsBackToZygoteStartWhenSurfaceFlingerStopped() {
        val log = runCommandWithMockBinaries(
            method = NyaSettings.SOFT_REBOOT_METHOD.SURFACEFLINGER,
            props = mapOf(
                "init.svc.surfaceflinger" to "stopped",
                "init.svc.zygote" to "running",
                "init.svc.zygote_secondary" to "stopped"
            )
        )

        assertFalse("Should not restart surfaceflinger when not running, log=$log", log.contains("setprop ctl.restart surfaceflinger"))
        assertTrue("Expected ctl.start zygote fallback, log=$log", log.contains("setprop ctl.start zygote"))
        assertTrue("Expected ctl.start zygote_secondary fallback, log=$log", log.contains("setprop ctl.start zygote_secondary"))
    }

    @Test
    fun allMethods_endWithPostSetsidHandoffSleep() {
        for (method in allMethods) {
            val cmd = SoftRebootHelper.buildCommand(method)
            assertTrue("Expected post-setsid handoff sleep for method=$method", cmd.endsWith("fi; sleep 0.1"))
        }
    }

    @Test
    fun ksuEmulatedMethod_fallsBackToStagedZygoteWhenKsudUnavailable() {
        val log = runCommandWithMockBinaries(
            method = NyaSettings.SOFT_REBOOT_METHOD.KERNELSU_EMULATED,
            props = mapOf(
                "init.svc.zygote" to "running",
                "init.svc.zygote_secondary" to ""
            )
        )

        assertTrue("Expected RescueParty reset, log=$log", log.contains("setprop persist.sys.rescue_level 0"))
        assertTrue("Expected fallback ctl.stop zygote, log=$log", log.contains("setprop ctl.stop zygote"))
        assertTrue("Expected fallback ctl.start zygote, log=$log", log.contains("setprop ctl.start zygote"))
        assertFalse("Should not touch zygote_secondary when absent, log=$log", log.contains("setprop ctl.stop zygote_secondary"))
        assertFalse("Should not ctl.restart zygote when already running, log=$log", log.contains("setprop ctl.restart zygote"))
    }

    private fun assertPosixSyntaxValid(label: String, script: String) {
        val process = ProcessBuilder("sh", "-n", "-c", script)
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().readText()
        val exitCode = process.waitFor()
        assertEquals("POSIX sh -n syntax error in $label: $output", 0, exitCode)
    }

    private fun extractInnerShPayload(cmd: String): String {
        val marker = "setsid sh -c '"
        val start = cmd.indexOf(marker)
        if (start < 0) return ""
        val endMarker = "' </dev/null"
        val end = cmd.indexOf(endMarker, start + marker.length)
        if (end < 0) return ""
        return cmd.substring(start + marker.length, end).replace("'\"'\"'", "'")
    }

    private fun runCommandWithMockBinaries(
        @NyaSettings.SOFT_REBOOT_METHOD method: Int,
        props: Map<String, String>
    ): List<String> {
        val propCases = props.entries.joinToString("\n") { (k, v) ->
            "    \"$k\") echo \"$v\" ;;"
        }
        val mockPreamble = """
            SS_KILLED=""
            setprop() { echo "EVENT:setprop $*"; }
            sleep() { :; }
            mock_kill() { echo "EVENT:kill $*"; SS_KILLED=1; }
            pidof() {
              if [ "$1" = "system_server" ] && [ -z "${'$'}SS_KILLED" ]; then
                echo 4242
                return 0
              fi
              return 1
            }
            getprop() {
              case "$1" in
            $propCases
              esac
            }
            setsid() { eval "$3"; }
        """.trimIndent()

        val cmd = SoftRebootHelper.buildCommand(method)
        // Run synchronously in current shell session and route POSIX builtin `kill` to `mock_kill`
        // so we can deterministically capture the full event trace in memory across Linux & Android.
        val syncCmd = cmd
            .replace(" </dev/null >/dev/null 2>&1 &", ";")
            .replace("kill -9 ", "mock_kill -9 ")

        val process = ProcessBuilder("sh", "-c", "$mockPreamble\n$syncCmd")
            .redirectErrorStream(true)
            .start()
        val lines = process.inputStream.bufferedReader().readLines()
        val exitCode = process.waitFor()
        assertEquals("Command exited non-zero: ${lines.joinToString("\n")}", 0, exitCode)
        return lines.filter { it.startsWith("EVENT:") }.map { it.removePrefix("EVENT:") }
    }
}
