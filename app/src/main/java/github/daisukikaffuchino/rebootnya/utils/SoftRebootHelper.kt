package github.daisukikaffuchino.rebootnya.utils

/**
 * Builds POSIX shell commands for Soft Reboot across Root and Root-Shizuku modes.
 *
 * The shell logic lives in classpath resource `/soft_reboot.sh` so it can be loaded
 * identically on Android and in JVM unit tests without requiring a [android.content.Context],
 * and validated directly with POSIX `sh -n` / `mksh -n`.
 */
object SoftRebootHelper {
    private const val RESCUE_PARTY_RESET_CMD =
        "setprop sys.rescue_boot_count 0 2>/dev/null; " +
            "setprop crashrecovery.rescue_boot_count 0 2>/dev/null"

    internal const val SCRIPT_RESOURCE_PATH = "/soft_reboot.sh"

    private val scriptBody: String by lazy { loadScriptSource() }

    internal fun loadScriptSource(): String {
        val stream = SoftRebootHelper::class.java.getResourceAsStream(SCRIPT_RESOURCE_PATH)
            ?: throw IllegalStateException("Missing soft reboot script resource: $SCRIPT_RESOURCE_PATH")
        return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            .replace("\r\n", "\n")
    }

    private fun wrapDetached(body: String, methodArg: String, relaunchArg: String): String {
        val escaped = body.replace("'", "'\"'\"'")
        return "if command -v setsid >/dev/null 2>&1; then " +
            "setsid sh -c '$escaped' _ '$methodArg' '$relaunchArg' </dev/null >/dev/null 2>&1 & " +
            "else " +
            "(trap '' HUP; sh -c '$escaped' _ '$methodArg' '$relaunchArg' </dev/null >/dev/null 2>&1 &); " +
            "fi; sleep 0.1"
    }

    fun buildCommand(
        @NyaSettings.SOFT_REBOOT_METHOD method: Int,
        relaunchDaemons: Boolean = false
    ): String {
        val methodArg = when (method) {
            NyaSettings.SOFT_REBOOT_METHOD.SURFACEFLINGER -> "surfaceflinger"
            NyaSettings.SOFT_REBOOT_METHOD.KERNELSU_EMULATED -> "ksu_emulated"
            NyaSettings.SOFT_REBOOT_METHOD.ZYGOTE_STAGED -> "zygote_staged"
            else -> "zygote"
        }
        val relaunchArg = if (method == NyaSettings.SOFT_REBOOT_METHOD.ZYGOTE_STAGED && relaunchDaemons) {
            "1"
        } else {
            "0"
        }
        return "$RESCUE_PARTY_RESET_CMD; ${wrapDetached(scriptBody, methodArg, relaunchArg)}"
    }
}
