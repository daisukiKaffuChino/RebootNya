package github.daisukikaffuchino.rebootnya.utils

import android.content.Context
import github.daisukikaffuchino.rebootnya.R

/**
 * Builds POSIX shell commands for Soft Reboot across Root and Root-Shizuku modes.
 *
 * The shell logic lives in `res/raw/soft_reboot.sh` (`R.raw.soft_reboot`) for
 * compile-time resource safety, and can be validated directly with POSIX `sh -n` / `mksh -n`.
 */
object SoftRebootHelper {
    private const val RESCUE_PARTY_RESET_CMD =
        "setprop sys.rescue_boot_count 0 2>/dev/null; " +
            "setprop crashrecovery.rescue_boot_count 0 2>/dev/null"

    @Volatile
    private var cachedScriptBody: String? = null

    private fun loadScriptSource(context: Context): String {
        cachedScriptBody?.let { return it }
        val loaded = context.resources.openRawResource(R.raw.soft_reboot)
            .bufferedReader(Charsets.UTF_8)
            .use { it.readText() }
            .replace("\r\n", "\n")
        cachedScriptBody = loaded
        return loaded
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
        context: Context,
        @NyaSettings.SOFT_REBOOT_METHOD method: Int,
        relaunchDaemons: Boolean = false
    ): String {
        return buildCommandFromScript(loadScriptSource(context), method, relaunchDaemons)
    }

    internal fun buildCommandFromScript(
        scriptSource: String,
        @NyaSettings.SOFT_REBOOT_METHOD method: Int,
        relaunchDaemons: Boolean = false
    ): String {
        val normalizedBody = scriptSource.replace("\r\n", "\n")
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
        return "$RESCUE_PARTY_RESET_CMD; ${wrapDetached(normalizedBody, methodArg, relaunchArg)}"
    }
}
