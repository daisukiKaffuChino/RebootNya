package github.daisukikaffuchino.rebootnya

import github.daisukikaffuchino.rebootnya.utils.NyaSettings
import github.daisukikaffuchino.rebootnya.utils.SoftRebootHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SoftRebootHelperTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    private val allMethods = listOf(
        NyaSettings.SOFT_REBOOT_METHOD.ZYGOTE,
        NyaSettings.SOFT_REBOOT_METHOD.SURFACEFLINGER,
        NyaSettings.SOFT_REBOOT_METHOD.KERNELSU_EMULATED,
        NyaSettings.SOFT_REBOOT_METHOD.ZYGOTE_STAGED,
        99
    )

    @Test
    fun loadScriptSource_loadsLfNormalizedResource() {
        val script = loadRawScriptSource()
        assertTrue("Script resource must not be empty", script.isNotBlank())
        assertFalse("Script resource must use LF line endings", script.contains("\r"))
        assertTrue("Script must escape cgroups first", script.contains("escape_cgroups"))
    }

    @Test
    fun allMethods_passPosixShellSyntaxCheck_outerAndInner() {
        val sh = resolvePosixShellOrSkip()
        val rawScript = loadRawScriptSource()
        assertSyntaxValid(sh, "raw soft_reboot.sh", rawScript)

        val mksh = findExecutableOnPath("mksh")
        if (mksh != null) {
            assertSyntaxValid(mksh, "mksh raw soft_reboot.sh", rawScript)
        }

        for (method in allMethods) {
            val cmd = SoftRebootHelper.buildCommandFromScript(rawScript, method, relaunchDaemons = true)
            assertSyntaxValid(sh, "outer(method=$method)", cmd)
            assertTrue("Expected post-setsid handoff sleep for method=$method", cmd.endsWith("fi; sleep 0.1"))
            assertFalse("Must not override persist.sys.rescue_level", cmd.contains("persist.sys.rescue_level"))
        }
    }

    @Test
    fun unknownMethod_fallsBackToZygoteCommand() {
        val rawScript = loadRawScriptSource()
        val defaultCmd = SoftRebootHelper.buildCommandFromScript(rawScript, NyaSettings.SOFT_REBOOT_METHOD.ZYGOTE)
        val fallbackCmd = SoftRebootHelper.buildCommandFromScript(rawScript, 99)
        assertEquals(defaultCmd, fallbackCmd)
    }

    @Test
    fun zygoteDefault_escapesCgroupsResetsCountsRearmsCtlAndUsesCtlRestart() {
        val sh = resolvePosixShellOrSkip()
        val env = createMockEnv()
        val zsuMod = env.createModule("zygisksu")
        val znctl = writeMockExec(
            File(zsuMod, "bin/znctl"),
            "echo \"znctl $*\" >> \"\$SR_TEST_LOG\""
        )
        val postFs = writeMockExec(
            File(zsuMod, "post-fs-data.sh"),
            "echo \"post-fs-data\" >> \"\$SR_TEST_LOG\""
        )
        val neoMod = env.createModule("neozygisk")
        val neoPtrace = writeMockExec(
            File(neoMod, "bin/zygisk-ptrace64"),
            "echo \"neozygisk-ptrace $*\" >> \"\$SR_TEST_LOG\""
        )
        assertTrue(znctl.exists() && postFs.exists() && neoPtrace.exists())

        val result = runCommand(
            sh = sh,
            method = NyaSettings.SOFT_REBOOT_METHOD.ZYGOTE,
            relaunchDaemons = true,
            env = env,
            props = mapOf(
                "ro.zygote" to "zygote64_32",
                "init.svc.zygote" to "running",
                "init.svc.zygote_secondary" to "stopped"
            )
        )

        val cgFile = File(env.cgroupRoot, "cgroup.procs")
        val memcgFile = env.memcgProcs
        assertTrue("cgroup.procs should contain shell PID", cgFile.readText().trim().isNotEmpty())
        assertTrue("memcg cgroup.procs should contain shell PID", memcgFile.readText().trim().isNotEmpty())

        val log = result.events
        assertTrue("Expected sys.rescue_boot_count reset: $log", log.contains("setprop sys.rescue_boot_count 0"))
        assertTrue("Expected crashrecovery.rescue_boot_count reset: $log", log.contains("setprop crashrecovery.rescue_boot_count 0"))
        assertFalse("Must not touch persist.sys.rescue_level: $log", log.any { it.contains("persist.sys.rescue_level") })
        assertTrue("Expected cgroup escape marker before ctl.restart: $log", result.cgroupPopulatedBeforeCtlRestart)
        assertTrue("Expected module-local znctl start: $log", log.contains("znctl start"))
        assertTrue("Expected NeoZygisk ctl start: $log", log.contains("neozygisk-ptrace ctl start"))
        assertFalse("Default mode must never run post-fs-data.sh: $log", log.contains("post-fs-data"))
        assertFalse("Default mode must not ctl.stop zygote: $log", log.contains("setprop ctl.stop zygote"))
        assertTrue("Expected ctl.restart zygote: $log", log.contains("setprop ctl.restart zygote"))
        assertTrue("Expected zygote_secondary start on zygote64_32: $log", log.contains("setprop ctl.start zygote_secondary"))
    }

    @Test
    fun zygoteDefault_skipsZygoteSecondaryWhenSingleArchOrEmptyRoZygote() {
        val sh = resolvePosixShellOrSkip()
        for (roZygote in listOf("zygote64", "zygote32", "")) {
            val env = createMockEnv()
            val result = runCommand(
                sh = sh,
                method = NyaSettings.SOFT_REBOOT_METHOD.ZYGOTE,
                env = env,
                props = mapOf(
                    "ro.zygote" to roZygote,
                    "init.svc.zygote" to "running",
                    "init.svc.zygote_secondary" to "stopped"
                )
            )
            assertFalse(
                "Must not touch zygote_secondary for ro.zygote='$roZygote': ${result.events}",
                result.events.any { it.contains("zygote_secondary") }
            )
        }
    }

    @Test
    fun surfaceFlinger_cascadesWithoutPreStopAndWithoutRedundantRestart() {
        val sh = resolvePosixShellOrSkip()
        val env = createMockEnv()
        val result = runCommand(
            sh = sh,
            method = NyaSettings.SOFT_REBOOT_METHOD.SURFACEFLINGER,
            env = env,
            props = mapOf(
                "ro.zygote" to "zygote64",
                "init.svc.surfaceflinger" to "running",
                "init.svc.zygote" to "running"
            ),
            extraPreamble = """
                SF_RESTARTED=0
                setprop() {
                    echo "setprop $*" >> "${'$'}SR_TEST_LOG"
                    if [ "$1" = "ctl.restart" ] && [ "$2" = "surfaceflinger" ]; then
                        SF_RESTARTED=1
                    fi
                }
                getprop() {
                    case "$1" in
                        init.svc.zygote)
                            if [ "${'$'}SF_RESTARTED" = "1" ]; then echo "restarting"; else echo "running"; fi ;;
                        init.svc.surfaceflinger) echo "running" ;;
                        ro.zygote) echo "zygote64" ;;
                    esac
                }
            """.trimIndent()
        )
        val log = result.events
        assertFalse("SurfaceFlinger must not ctl.stop zygote: $log", log.contains("setprop ctl.stop zygote"))
        assertTrue("Expected ctl.restart surfaceflinger: $log", log.contains("setprop ctl.restart surfaceflinger"))
        assertFalse("Should not redundantly ctl.restart zygote when cascading via restarting: $log", log.contains("setprop ctl.restart zygote"))
    }

    @Test
    fun surfaceFlinger_detectsCascadeViaPidChange() {
        val sh = resolvePosixShellOrSkip()
        val env = createMockEnv()
        val result = runCommand(
            sh = sh,
            method = NyaSettings.SOFT_REBOOT_METHOD.SURFACEFLINGER,
            env = env,
            props = mapOf(
                "ro.zygote" to "zygote64",
                "init.svc.surfaceflinger" to "running",
                "init.svc.zygote" to "running"
            ),
            extraPreamble = """
                Z_PID=1000
                setprop() {
                    echo "setprop $*" >> "${'$'}SR_TEST_LOG"
                    if [ "$1" = "ctl.restart" ] && [ "$2" = "surfaceflinger" ]; then
                        Z_PID=2000
                    fi
                }
                pidof() {
                    if [ "$1" = "zygote64" ]; then echo "${'$'}Z_PID"; return 0; fi
                    return 1
                }
            """.trimIndent()
        )
        assertTrue("Expected ctl.restart surfaceflinger", result.events.contains("setprop ctl.restart surfaceflinger"))
        assertFalse("PID change should be detected as cascade without ctl.restart zygote: ${result.events}", result.events.contains("setprop ctl.restart zygote"))
    }

    @Test
    fun surfaceFlinger_fallsBackToZygoteRestartWhenNoCascadeOrSfStopped() {
        val sh = resolvePosixShellOrSkip()
        val env1 = createMockEnv()
        val noCascade = runCommand(
            sh = sh,
            method = NyaSettings.SOFT_REBOOT_METHOD.SURFACEFLINGER,
            env = env1,
            props = mapOf(
                "ro.zygote" to "zygote64",
                "init.svc.surfaceflinger" to "running",
                "init.svc.zygote" to "running"
            )
        )
        assertTrue(noCascade.events.contains("setprop ctl.restart surfaceflinger"))
        assertTrue("Expected fallback ctl.restart zygote: ${noCascade.events}", noCascade.events.contains("setprop ctl.restart zygote"))

        val env2 = createMockEnv()
        val sfStopped = runCommand(
            sh = sh,
            method = NyaSettings.SOFT_REBOOT_METHOD.SURFACEFLINGER,
            env = env2,
            props = mapOf(
                "ro.zygote" to "zygote64",
                "init.svc.surfaceflinger" to "stopped",
                "init.svc.zygote" to "running"
            )
        )
        assertFalse("Must not restart stopped surfaceflinger: ${sfStopped.events}", sfStopped.events.contains("setprop ctl.restart surfaceflinger"))
        assertTrue("Expected fallback ctl.restart zygote: ${sfStopped.events}", sfStopped.events.contains("setprop ctl.restart zygote"))
    }

    @Test
    fun ksuEmulated_succeedsWhenBootCompletedResetsToZero() {
        val sh = resolvePosixShellOrSkip()
        val env = createMockEnv()
        val flag = File(env.root, "boot_reset.flag")
        writeMockExec(
            File(env.ksuBinDir, "ksud"),
            """
            if [ "$1" = "soft-reboot" ] && [ "$2" = "--help" ]; then exit 0; fi
            if [ "$1" = "soft-reboot" ]; then
                echo "ksud soft-reboot" >> "${'$'}SR_TEST_LOG"
                echo 1 > "${toShellPath(flag)}"
                exit 0
            fi
            exit 1
            """.trimIndent()
        )

        val result = runCommand(
            sh = sh,
            method = NyaSettings.SOFT_REBOOT_METHOD.KERNELSU_EMULATED,
            env = env,
            props = mapOf(
                "ro.zygote" to "zygote64",
                "init.svc.zygote" to "running",
                "init.svc.surfaceflinger" to "running",
                "init.svc.netd" to "running"
            ),
            extraPreamble = """
                getprop() {
                    case "$1" in
                        sys.boot_completed)
                            if [ -f "${toShellPath(flag)}" ]; then echo "0"; else echo "1"; fi ;;
                        init.svc.zygote|init.svc.surfaceflinger|init.svc.netd) echo "running" ;;
                        ro.zygote) echo "zygote64" ;;
                    esac
                }
            """.trimIndent()
        )

        assertTrue("Expected ksud soft-reboot invocation: ${result.events}", result.events.contains("ksud soft-reboot"))
        assertFalse("Must not fall back when boot_completed becomes 0: ${result.events}", result.events.contains("setprop ctl.restart zygote"))
        assertFalse("Must not run toolbox start on success: ${result.events}", result.events.contains("start"))
    }

    @Test
    fun ksuEmulated_fallsBackWithoutStartWhenExitZeroButNoStateChange() {
        val sh = resolvePosixShellOrSkip()
        val env = createMockEnv()
        writeMockExec(
            File(env.ksuBinDir, "ksud"),
            """
            if [ "$1" = "soft-reboot" ] && [ "$2" = "--help" ]; then exit 0; fi
            if [ "$1" = "soft-reboot" ]; then
                echo "ksud soft-reboot" >> "${'$'}SR_TEST_LOG"
                exit 0
            fi
            exit 1
            """.trimIndent()
        )

        val result = runCommand(
            sh = sh,
            method = NyaSettings.SOFT_REBOOT_METHOD.KERNELSU_EMULATED,
            env = env,
            props = mapOf(
                "ro.zygote" to "zygote64",
                "sys.boot_completed" to "1",
                "init.svc.zygote" to "running",
                "init.svc.surfaceflinger" to "running",
                "init.svc.netd" to "running"
            )
        )

        assertTrue(result.events.contains("ksud soft-reboot"))
        assertFalse("Should not invoke toolbox start when surfaceflinger and netd are running: ${result.events}", result.events.contains("start"))
        assertTrue("Expected fallback ctl.restart zygote: ${result.events}", result.events.contains("setprop ctl.restart zygote"))
    }

    @Test
    fun ksuEmulated_fallsBackWithStartWhenExitNonZeroAndSurfaceFlingerStopped() {
        val sh = resolvePosixShellOrSkip()
        val env = createMockEnv()
        writeMockExec(
            File(env.ksuBinDir, "ksud"),
            """
            if [ "$1" = "soft-reboot" ] && [ "$2" = "--help" ]; then exit 0; fi
            if [ "$1" = "soft-reboot" ]; then
                echo "ksud soft-reboot" >> "${'$'}SR_TEST_LOG"
                exit 1
            fi
            exit 1
            """.trimIndent()
        )

        val result = runCommand(
            sh = sh,
            method = NyaSettings.SOFT_REBOOT_METHOD.KERNELSU_EMULATED,
            env = env,
            props = mapOf(
                "ro.zygote" to "zygote64",
                "init.svc.zygote" to "stopped",
                "init.svc.surfaceflinger" to "stopped",
                "init.svc.netd" to "stopped"
            )
        )

        val startIdx = result.events.indexOf("start")
        val restartIdx = result.events.indexOf("setprop ctl.restart zygote")
        assertTrue("Expected toolbox start when surfaceflinger stopped: ${result.events}", startIdx >= 0)
        assertTrue("Expected ctl.restart zygote after start: ${result.events}", restartIdx > startIdx)
    }

    @Test
    fun ksuEmulated_fallsBackDirectlyWhenKsudAbsent() {
        val sh = resolvePosixShellOrSkip()
        val env = createMockEnv()
        val result = runCommand(
            sh = sh,
            method = NyaSettings.SOFT_REBOOT_METHOD.KERNELSU_EMULATED,
            env = env,
            props = mapOf(
                "ro.zygote" to "zygote64",
                "init.svc.zygote" to "running"
            )
        )
        assertTrue(result.events.contains("setprop ctl.restart zygote"))
        assertFalse(result.events.contains("start"))
    }

    @Test
    fun zygoteStaged_replaysParsedRcAndSkipsRedundantRestartWhenRestarting() {
        val sh = resolvePosixShellOrSkip()
        val env = createMockEnv()
        val wakeFile = File(env.root, "wake_lock")
        wakeFile.writeText("")
        val rcFile = File(env.initHwDir, "init.zygote64_32.rc")
        rcFile.writeText(
            """
            service zygote /system/bin/app_process64
                class main
                onrestart exec_background - system system -- /system/bin/vdc volume abort_fuse
                onrestart write ${toShellPath(wakeFile)} zygote_kwl
                onrestart restart audioserver
                onrestart restart --only-if-running media.tuner
                onrestart restart --only-if-running stopped.svc

            service other /system/bin/other
                onrestart restart should_not_run
            """.trimIndent() + "\n"
        )

        val zsuMod = env.createModule("zygisksu")
        writeMockExec(File(zsuMod, "post-fs-data.sh"), "echo \"post-fs-data\" >> \"\$SR_TEST_LOG\"")
        val lspMod = env.createModule("zygisk_vector")
        writeMockExec(File(lspMod, "service.sh"), "echo \"lsp-service\" >> \"\$SR_TEST_LOG\"")

        val result = runCommand(
            sh = sh,
            method = NyaSettings.SOFT_REBOOT_METHOD.ZYGOTE_STAGED,
            relaunchDaemons = false,
            env = env,
            props = mapOf(
                "ro.zygote" to "zygote64_32",
                "init.svc.zygote_secondary" to "stopped",
                "init.svc.media.tuner" to "running",
                "init.svc.stopped.svc" to "stopped"
            ),
            extraPreamble = """
                Z_STARTED=0
                setprop() {
                    echo "setprop $*" >> "${'$'}SR_TEST_LOG"
                    if [ "$1" = "ctl.start" ] && [ "$2" = "zygote" ]; then
                        Z_STARTED=1
                    fi
                }
                getprop() {
                    case "$1" in
                        ro.zygote) echo "zygote64_32" ;;
                        init.svc.zygote)
                            if [ "${'$'}Z_STARTED" = "1" ]; then echo "restarting"; else echo "stopped"; fi ;;
                        init.svc.zygote_secondary) echo "stopped" ;;
                        init.svc.media.tuner) echo "running" ;;
                        init.svc.stopped.svc) echo "stopped" ;;
                    esac
                }
            """.trimIndent()
        )

        val log = result.events
        assertTrue("Expected ctl.stop zygote: $log", log.contains("setprop ctl.stop zygote"))
        assertTrue("Expected ctl.stop zygote_secondary: $log", log.contains("setprop ctl.stop zygote_secondary"))
        assertTrue("Expected kill -9 4242: $log", log.contains("kill -9 4242"))
        assertTrue("Expected parsed vdc volume abort_fuse: $log", log.contains("vdc volume abort_fuse"))
        assertEquals("zygote_kwl", wakeFile.readText().trim())
        assertTrue("Expected parsed restart audioserver: $log", log.contains("setprop ctl.restart audioserver"))
        assertTrue("Expected parsed running media.tuner: $log", log.contains("setprop ctl.restart media.tuner"))
        assertFalse("Must skip stopped --only-if-running service: $log", log.contains("setprop ctl.restart stopped.svc"))
        assertFalse("Must not leak into next service section: $log", log.contains("should_not_run"))
        assertFalse("relaunchDaemons=false must not run post-fs-data.sh: $log", log.contains("post-fs-data"))
        assertFalse("relaunchDaemons=false must not run service.sh: $log", log.contains("lsp-service"))
        assertTrue("Expected ctl.start zygote: $log", log.contains("setprop ctl.start zygote"))
        assertFalse("init.svc.zygote=restarting must not trigger redundant ctl.restart zygote: $log", log.contains("setprop ctl.restart zygote"))
        assertTrue("Expected ctl.start zygote_secondary: $log", log.contains("setprop ctl.start zygote_secondary"))
    }

    @Test
    fun zygoteStaged_fallsBackToHardcodedOnrestartWhenRcMissing() {
        val sh = resolvePosixShellOrSkip()
        val env = createMockEnv()
        val result = runCommand(
            sh = sh,
            method = NyaSettings.SOFT_REBOOT_METHOD.ZYGOTE_STAGED,
            env = env,
            props = mapOf(
                "ro.zygote" to "zygote64",
                "init.svc.zygote" to "running"
            )
        )
        val log = result.events
        assertTrue(log.contains("vdc volume abort_fuse"))
        for (svc in listOf("audioserver", "cameraserver", "media", "netd", "wificond")) {
            assertTrue("Expected fallback restart $svc: $log", log.contains("setprop ctl.restart $svc"))
        }
    }

    @Test
    fun zygoteStaged_relaunchDaemons_respectsLegacyZygiskdDisabledModulesAndNsenter() {
        val sh = resolvePosixShellOrSkip()
        val env = createMockEnv()
        val nsenter = writeMockExec(
            File(env.mockBinDir, "nsenter"),
            """
            echo "nsenter $*" >> "${'$'}SR_TEST_LOG"
            while [ "$#" -gt 0 ]; do
                if [ "$1" = "--" ]; then shift; break; fi
                shift
            done
            "$@"
            """.trimIndent()
        )
        assertTrue(nsenter.exists())

        val zsuMod = env.createModule("zygisksu")
        writeMockExec(File(zsuMod, "post-fs-data.sh"), "echo \"zsu-post-fs-data\" >> \"\$SR_TEST_LOG\"")
        val vectorMod = env.createModule("zygisk_vector")
        writeMockExec(File(vectorMod, "service.sh"), "echo \"vector-service\" >> \"\$SR_TEST_LOG\"")
        val lsposedMod = env.createModule("zygisk_lsposed")
        File(lsposedMod, "disable").writeText("")
        writeMockExec(File(lsposedMod, "service.sh"), "echo \"lsposed-disabled-service\" >> \"\$SR_TEST_LOG\"")
        val neoDisabled = env.createModule("neozygisk")
        File(neoDisabled, "remove").writeText("")
        writeMockExec(File(neoDisabled, "bin/zygisk-ptrace64"), "echo \"neo-removed\" >> \"\$SR_TEST_LOG\"")

        // Case 1: legacy zygiskd alive -> must NOT re-run post-fs-data.sh; dead lspd -> launches vector service.sh via nsenter
        val case1 = runCommand(
            sh = sh,
            method = NyaSettings.SOFT_REBOOT_METHOD.ZYGOTE_STAGED,
            relaunchDaemons = true,
            env = env,
            props = mapOf("ro.zygote" to "zygote64", "init.svc.zygote" to "running"),
            extraPreamble = """
                pidof() {
                    if [ "$1" = "zygiskd" ]; then echo 5555; return 0; fi
                    return 1
                }
            """.trimIndent(),
            mockNsenterPath = toShellPath(nsenter),
            useRealPollSleep = true
        )
        assertFalse("Legacy zygiskd alive must prevent post-fs-data.sh re-run: ${case1.events}", case1.events.contains("zsu-post-fs-data"))
        assertTrue("Expected vector service.sh via nsenter: ${case1.events}", case1.events.contains("vector-service"))
        assertTrue("Expected nsenter -t 1 -m invocation: ${case1.events}", case1.events.any { it.startsWith("nsenter -t 1 -m --") })
        assertFalse("Disabled/removed modules must be skipped: ${case1.events}", case1.events.any { it.contains("lsposed-disabled") || it.contains("neo-removed") })

        // Case 2: both zn-daemon and zygiskd dead -> launches post-fs-data.sh via nsenter
        val case2 = runCommand(
            sh = sh,
            method = NyaSettings.SOFT_REBOOT_METHOD.ZYGOTE_STAGED,
            relaunchDaemons = true,
            env = env,
            props = mapOf("ro.zygote" to "zygote64", "init.svc.zygote" to "running"),
            mockNsenterPath = toShellPath(nsenter),
            useRealPollSleep = true
        )
        assertTrue("Expected post-fs-data.sh when both zn-daemon and zygiskd are dead: ${case2.events}", case2.events.contains("zsu-post-fs-data"))
        assertTrue("Expected vector service.sh when lspd is dead: ${case2.events}", case2.events.contains("vector-service"))
    }

    private data class MockEnv(
        val root: File,
        val cgroupRoot: File,
        val memcgProcs: File,
        val modulesDir: File,
        val ksuBinDir: File,
        val apBinDir: File,
        val magiskDir: File,
        val ksuDaemon: File,
        val initHwDir: File,
        val initRootDir: File,
        val mockBinDir: File
    ) {
        fun createModule(name: String): File = File(modulesDir, name).apply { mkdirs() }
    }

    private data class RunResult(
        val events: List<String>,
        val cgroupPopulatedBeforeCtlRestart: Boolean
    )

    private fun createMockEnv(): MockEnv {
        val root = tempFolder.newFolder()
        val cgroupRoot = File(root, "cgroup").apply { mkdirs() }
        File(cgroupRoot, "cgroup.procs").writeText("")
        val memcgDir = File(root, "memcg").apply { mkdirs() }
        val memcgProcs = File(memcgDir, "cgroup.procs").apply { writeText("") }
        return MockEnv(
            root = root,
            cgroupRoot = cgroupRoot,
            memcgProcs = memcgProcs,
            modulesDir = File(root, "modules").apply { mkdirs() },
            ksuBinDir = File(root, "ksu_bin").apply { mkdirs() },
            apBinDir = File(root, "ap_bin").apply { mkdirs() },
            magiskDir = File(root, "magisk").apply { mkdirs() },
            ksuDaemon = File(root, "ksud_missing"),
            initHwDir = File(root, "init_hw").apply { mkdirs() },
            initRootDir = File(root, "init_root").apply { mkdirs() },
            mockBinDir = File(root, "mock_bin").apply { mkdirs() }
        )
    }

    private fun writeMockExec(file: File, body: String): File {
        file.parentFile?.mkdirs()
        file.writeText("#!/bin/sh\n$body\n")
        file.setExecutable(true)
        return file
    }

    private fun toShellPath(file: File): String = file.absolutePath.replace('\\', '/')

    private fun runCommand(
        sh: String,
        @NyaSettings.SOFT_REBOOT_METHOD method: Int,
        relaunchDaemons: Boolean = false,
        env: MockEnv,
        props: Map<String, String>,
        extraPreamble: String = "",
        mockNsenterPath: String? = null,
        useRealPollSleep: Boolean = false
    ): RunResult {
        val logFile = tempFolder.newFile("events_${System.nanoTime()}.log").apply { writeText("") }
        val logPath = toShellPath(logFile)
        val propCases = props.entries.joinToString("\n") { (k, v) ->
            "    \"$k\") echo \"$v\" ;;"
        }
        val nsenterCase = if (mockNsenterPath != null) {
            "nsenter) echo \"$mockNsenterPath\"; return 0 ;;"
        } else {
            "nsenter) return 1 ;;"
        }
        val sleepDef = if (useRealPollSleep) {
            ""
        } else {
            "sleep() { :; }"
        }
        val mockPreamble = """
            SS_KILLED=""
            CG_BEFORE_CTL=""
            setprop() {
                if [ "$1" = "ctl.restart" ] || [ "$1" = "ctl.stop" ] || [ "$1" = "ctl.start" ]; then
                    if [ -z "${'$'}CG_BEFORE_CTL" ] && [ -s "${toShellPath(File(env.cgroupRoot, "cgroup.procs"))}" ]; then
                        CG_BEFORE_CTL="1"
                        echo "META:CG_BEFORE_CTL=1" >> "$logPath"
                    fi
                fi
                echo "setprop $*" >> "$logPath"
            }
            $sleepDef
            vdc() { echo "vdc $*" >> "$logPath"; }
            start() { echo "start" >> "$logPath"; }
            mock_kill() {
                echo "kill $*" >> "$logPath"
                SS_KILLED=1
            }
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
            command() {
                if [ "$1" = "-v" ]; then
                    case "$2" in
                        setsid) return 0 ;;
                        $nsenterCase
                        timeout) return 1 ;;
                        znctl) return 1 ;;
                    esac
                fi
                _old_ifs="${'$'}IFS"
                IFS=:
                for _dir in ${'$'}PATH; do
                    IFS="${'$'}_old_ifs"
                    if [ -x "${'$'}_dir/$2" ]; then
                        echo "${'$'}_dir/$2"
                        return 0
                    fi
                done
                IFS="${'$'}_old_ifs"
                return 1
            }
            setsid() {
                _sr_script="$3"
                _sr_m="$5"
                _sr_r="$6"
                set -- "${'$'}_sr_m" "${'$'}_sr_r"
                eval "${'$'}_sr_script"
            }
            $extraPreamble
        """.trimIndent()

        val cmd = SoftRebootHelper.buildCommandFromScript(loadRawScriptSource(), method, relaunchDaemons)
        val syncCmd = cmd
            .replace(" </dev/null >/dev/null 2>&1 &", ";")
            .replace("kill -9 ", "mock_kill -9 ")

        val scriptFile = tempFolder.newFile("run_test_${System.nanoTime()}.sh").apply {
            writeText("$mockPreamble\n$syncCmd\nwait 2>/dev/null || true\n", Charsets.UTF_8)
        }
        val pb = ProcessBuilder(sh, toShellPath(scriptFile))
            .redirectErrorStream(true)
        pb.environment().apply {
            put("SR_TEST_LOG", logPath)
            put("SR_CGROUP_ROOTS", toShellPath(env.cgroupRoot))
            put("SR_MEMCG_PROCS", toShellPath(env.memcgProcs))
            put("SR_MODULES_DIR", toShellPath(env.modulesDir))
            put("SR_KSU_BIN_DIR", toShellPath(env.ksuBinDir))
            put("SR_AP_BIN_DIR", toShellPath(env.apBinDir))
            put("SR_MAGISK_DIR", toShellPath(env.magiskDir))
            put("SR_KSU_DAEMON", toShellPath(env.ksuDaemon))
            put("SR_INIT_HW_DIR", toShellPath(env.initHwDir))
            put("SR_INIT_ROOT_DIR", toShellPath(env.initRootDir))
            put("SR_POLL_SLEEP", if (useRealPollSleep) "0.05" else "0")
            put("SR_SETTLE_SLEEP", "0")
        }

        val process = pb.start()
        val outputLines = process.inputStream.bufferedReader().readLines()
        val exitCode = process.waitFor()
        assertEquals("Command exited non-zero: ${outputLines.joinToString("\n")}", 0, exitCode)
        val logged = logFile.readLines(Charsets.UTF_8).filter { it.isNotEmpty() }
        return RunResult(
            events = logged.filterNot { it.startsWith("META:") },
            cgroupPopulatedBeforeCtlRestart = logged.contains("META:CG_BEFORE_CTL=1")
        )
    }

    private fun assertSyntaxValid(shellBin: String, label: String, script: String) {
        val scriptFile = tempFolder.newFile("syntax_${System.nanoTime()}.sh").apply {
            writeText(script, Charsets.UTF_8)
        }
        val process = ProcessBuilder(shellBin, "-n", toShellPath(scriptFile))
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().readText()
        val exitCode = process.waitFor()
        assertEquals("Syntax error in $label ($shellBin -n): $output", 0, exitCode)
    }

    companion object {
        private fun loadRawScriptFile(): File {
            val candidates = listOf(
                File("src/main/res/raw/soft_reboot.sh"),
                File("app/src/main/res/raw/soft_reboot.sh")
            )
            return candidates.firstOrNull { it.isFile }
                ?: throw AssertionError("Missing raw script file: ${candidates.joinToString { it.path }}")
        }

        private fun loadRawScriptSource(): String =
            loadRawScriptFile().readText(Charsets.UTF_8)

        fun resolvePosixShellOrSkip(): String {
            val found = findExecutableOnPath("sh") ?: findWindowsGitSh()
            if (found != null) {
                return found
            }
            if (System.getenv("CI").equals("true", ignoreCase = true)) {
                fail("POSIX sh is required in CI")
            }
            Assume.assumeTrue("POSIX sh not available on this host", false)
            throw AssertionError("Unreachable")
        }

        fun findExecutableOnPath(name: String): String? {
            return try {
                val p = ProcessBuilder(name, "-c", "true")
                    .redirectErrorStream(true)
                    .start()
                if (p.waitFor() == 0) name else null
            } catch (_: Exception) {
                null
            }
        }

        private fun findWindowsGitSh(): String? {
            val isWindows = System.getProperty("os.name").orEmpty().lowercase().contains("win")
            if (!isWindows) return null
            val candidates = listOf(
                """C:\Program Files\Git\bin\sh.exe""",
                """C:\Program Files\Git\usr\bin\sh.exe""",
                """C:\Program Files (x86)\Git\bin\sh.exe"""
            )
            return candidates.firstOrNull { File(it).isFile }
        }
    }
}
