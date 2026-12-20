package github.daisukikaffuchino.rebootnya.utils

/**
 * Builds POSIX shell commands for Soft Reboot across Root and Root-Shizuku modes.
 *
 * A bare `setprop ctl.restart zygote` can leave standalone Zygisk implementations
 * (Zygisk Next, NeoZygisk, ReZygisk) unhooked if their crash-loop / SIGKILL guard
 * has paused injection, and repeated restarts increment Android's RescueParty
 * counters. Each method resets RescueParty counters first and re-arms any enabled
 * standalone Zygisk monitor before restarting the framework.
 */
object SoftRebootHelper {
    private const val RESCUE_PARTY_RESET_CMD =
        "setprop persist.sys.rescue_level 0 2>/dev/null; " +
            "setprop sys.rescue_boot_count 0 2>/dev/null; " +
            "setprop crashrecovery.rescue_boot_count 0 2>/dev/null"

    // Ensure standalone Zygisk daemons are running and re-armed without starting
    // disabled modules or spawning duplicate daemons:
    // - Zygisk Next (`zygisksu` without zygisk-ptrace*): ensure `zn-daemon` is alive
    //   (start via `post-fs-data.sh` if dead), then run `znctl start` / `zygiskd start`.
    // - NeoZygisk / ReZygisk (`zygisk-ptrace64` or `zygisk-ptrace32`): `ctl start`.
    private const val ZYGISK_REARM_CMD =
        "if [ -d /data/adb/modules/zygisksu ] && " +
            "[ ! -f /data/adb/modules/zygisksu/disable ] && " +
            "[ ! -f /data/adb/modules/zygisksu/remove ] && " +
            "[ ! -x /data/adb/modules/zygisksu/bin/zygisk-ptrace64 ] && " +
            "[ ! -x /data/adb/modules/zygisksu/bin/zygisk-ptrace32 ]; then " +
            "if ! pidof zn-daemon >/dev/null 2>&1 && [ -f /data/adb/modules/zygisksu/post-fs-data.sh ]; then " +
            "(cd /data/adb/modules/zygisksu && sh ./post-fs-data.sh </dev/null >/dev/null 2>&1); " +
            "_z=0; while [ \$_z -lt 10 ] && ! pidof zn-daemon >/dev/null 2>&1; do sleep 0.1; _z=\$((_z+1)); done; " +
            "fi; " +
            "for _zn in /data/adb/ksu/bin/znctl /data/adb/ap/bin/znctl /data/adb/modules/zygisksu/bin/zygiskd; do " +
            "if [ -x \"\$_zn\" ]; then \"\$_zn\" start >/dev/null 2>&1; break; fi; " +
            "done; " +
            "fi; " +
            "for _mod in /data/adb/modules/zygisksu /data/adb/modules/neozygisk /data/adb/modules/rezygisk; do " +
            "if [ -d \"\$_mod\" ] && [ ! -f \"\$_mod/disable\" ] && [ ! -f \"\$_mod/remove\" ]; then " +
            "for _tr in \"\$_mod/bin/zygisk-ptrace64\" \"\$_mod/bin/zygisk-ptrace32\"; do " +
            "if [ -x \"\$_tr\" ]; then \"\$_tr\" ctl start >/dev/null 2>&1; break; fi; " +
            "done; " +
            "fi; " +
            "done"

    // Ensure Vector-SR (`zygisk_vector`) / LSPosed (`zygisk_lsposed`) `lspd` daemon is alive.
    private const val LSPD_ENSURE_CMD =
        "for _lsp in /data/adb/modules/zygisk_vector /data/adb/modules/zygisk_lsposed; do " +
            "if [ -d \"\$_lsp\" ] && [ ! -f \"\$_lsp/disable\" ] && [ ! -f \"\$_lsp/remove\" ] && [ -f \"\$_lsp/service.sh\" ]; then " +
            "if ! pidof lspd >/dev/null 2>&1; then " +
            "(cd \"\$_lsp\" && sh ./service.sh </dev/null >/dev/null 2>&1 &); " +
            "_w=0; while [ \$_w -lt 20 ] && ! pidof lspd >/dev/null 2>&1; do sleep 0.1; _w=\$((_w+1)); done; " +
            "fi; " +
            "break; " +
            "fi; " +
            "done"

    // Stop zygote (and zygote_secondary on 64+32 devices) and wait for the old
    // system_server to terminate completely so its `activity` and `serial` Binder
    // services are reaped by servicemanager and Vector-SR / LSPosed (`lspd`)
    // finishes binderDied() + re-registers `serial` before the new zygote spawns
    // the replacement system_server.
    private const val STAGED_STOP_AND_SETTLE_BODY =
        "setprop ctl.stop zygote; " +
            "if [ -n \"\$(getprop init.svc.zygote_secondary 2>/dev/null)\" ]; then " +
            "setprop ctl.stop zygote_secondary 2>/dev/null; " +
            "fi; " +
            "_ss=\$(pidof system_server 2>/dev/null); " +
            "if [ -n \"\$_ss\" ]; then kill -9 \$_ss 2>/dev/null; fi; " +
            "_i=0; while [ \$_i -lt 30 ] && [ -n \"\$(pidof system_server 2>/dev/null)\" ]; do " +
            "sleep 0.1; _i=\$((_i+1)); " +
            "done; " +
            "$LSPD_ENSURE_CMD; " +
            "sleep 1; " +
            "$ZYGISK_REARM_CMD"

    private const val ZYGOTE_SECONDARY_START_BODY =
        "if [ -n \"\$(getprop init.svc.zygote_secondary 2>/dev/null)\" ] && " +
            "[ \"\$(getprop init.svc.zygote_secondary 2>/dev/null)\" != \"running\" ]; then " +
            "setprop ctl.start zygote_secondary 2>/dev/null; " +
            "fi"

    private const val ZYGOTE_START_BODY =
        "setprop ctl.start zygote; " +
            "sleep 0.5; " +
            "if [ \"\$(getprop init.svc.zygote 2>/dev/null)\" != \"running\" ]; then " +
            "setprop ctl.restart zygote; " +
            "fi; " +
            ZYGOTE_SECONDARY_START_BODY

    private const val SURFACEFLINGER_START_BODY =
        "if [ \"\$(getprop init.svc.surfaceflinger 2>/dev/null)\" = \"running\" ]; then " +
            "setprop ctl.restart surfaceflinger; " +
            "sleep 0.5; " +
            "if [ \"\$(getprop init.svc.zygote 2>/dev/null)\" != \"running\" ]; then " +
            "$ZYGOTE_START_BODY; " +
            "else " +
            "$ZYGOTE_SECONDARY_START_BODY; " +
            "fi; " +
            "else " +
            "$ZYGOTE_START_BODY; " +
            "fi"

    private fun wrapDetached(body: String): String {
        val escaped = body.replace("'", "'\"'\"'")
        return "if command -v setsid >/dev/null 2>&1; then " +
            "setsid sh -c '$escaped' </dev/null >/dev/null 2>&1 & " +
            "else " +
            "(trap '' HUP; sh -c '$escaped' </dev/null >/dev/null 2>&1 &); " +
            "fi; sleep 0.1"
    }

    private const val STAGED_ZYGOTE_BODY = "$STAGED_STOP_AND_SETTLE_BODY; $ZYGOTE_START_BODY"

    private val ZYGOTE_RESTART_CMD = wrapDetached(STAGED_ZYGOTE_BODY)

    private val SURFACEFLINGER_RESTART_CMD =
        wrapDetached("$STAGED_STOP_AND_SETTLE_BODY; $SURFACEFLINGER_START_BODY")

    // Do not use `exec` here so persistent shells remain intact; run inside
    // `wrapDetached` so NyaShellService's 3s timeout and app exit cannot kill
    // `ksud soft-reboot` mid-flight, and fall back to staged Zygote if ksud is
    // absent or exits non-zero.
    private val KSU_EMULATED_RESTART_CMD = wrapDetached(
        "_ksud=\"\"; " +
            "for _k in /data/adb/ksu/bin/ksud /data/adb/ksud; do " +
            "if [ -x \"\$_k\" ] && \"\$_k\" soft-reboot --help >/dev/null 2>&1; then " +
            "_ksud=\"\$_k\"; break; " +
            "fi; " +
            "done; " +
            "if [ -n \"\$_ksud\" ]; then " +
            "\"\$_ksud\" soft-reboot || { $STAGED_ZYGOTE_BODY; }; " +
            "else " +
            "$STAGED_ZYGOTE_BODY; " +
            "fi"
    )

    fun buildCommand(@NyaSettings.SOFT_REBOOT_METHOD method: Int): String {
        return when (method) {
            NyaSettings.SOFT_REBOOT_METHOD.SURFACEFLINGER ->
                "$RESCUE_PARTY_RESET_CMD; $SURFACEFLINGER_RESTART_CMD"

            NyaSettings.SOFT_REBOOT_METHOD.KERNELSU_EMULATED ->
                "$RESCUE_PARTY_RESET_CMD; $KSU_EMULATED_RESTART_CMD"

            else ->
                "$RESCUE_PARTY_RESET_CMD; $ZYGOTE_RESTART_CMD"
        }
    }
}
