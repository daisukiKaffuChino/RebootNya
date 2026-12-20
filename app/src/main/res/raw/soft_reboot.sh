# RebootNya soft reboot script (POSIX sh / Android mksh compatible).
# Usage: soft_reboot.sh [zygote|surfaceflinger|ksu_emulated|zygote_staged] [0|1]
#
# Environment variables (optional, overridable by unit tests):
#   SR_CGROUP_ROOTS  Space-separated cgroup roots (default: "/acct /dev/cg2_bpf /sys/fs/cgroup")
#   SR_MEMCG_PROCS   App memcg cgroup.procs path (default: "/dev/memcg/apps/cgroup.procs")
#   SR_MODULES_DIR   Root modules directory (default: "/data/adb/modules")
#   SR_KSU_BIN_DIR   KernelSU bin directory (default: "/data/adb/ksu/bin")
#   SR_AP_BIN_DIR    APatch bin directory (default: "/data/adb/ap/bin")
#   SR_MAGISK_DIR    Magisk data directory (default: "/data/adb/magisk")
#   SR_KSU_DAEMON    Fallback ksud path (default: "/data/adb/ksud")
#   SR_INIT_HW_DIR   Init hw rc directory (default: "/system/etc/init/hw")
#   SR_INIT_ROOT_DIR Init root rc directory (default: "/")
#   SR_POLL_SLEEP    Poll sleep interval in seconds (default: "0.1")
#   SR_SETTLE_SLEEP  Settle sleep before zygote start in staged mode (default: "1")

escape_cgroups() {
    for _cg in ${SR_CGROUP_ROOTS:-/acct /dev/cg2_bpf /sys/fs/cgroup}; do
        if [ -f "$_cg/cgroup.procs" ]; then
            printf '%s\n' "$$" >> "$_cg/cgroup.procs" 2>/dev/null || true
        fi
    done
    if [ "$(getprop ro.config.per_app_memcg 2>/dev/null)" != "false" ]; then
        _memcg="${SR_MEMCG_PROCS:-/dev/memcg/apps/cgroup.procs}"
        if [ -f "$_memcg" ]; then
            printf '%s\n' "$$" >> "$_memcg" 2>/dev/null || true
        fi
    fi
}

has_zygote_secondary() {
    case "$(getprop ro.zygote 2>/dev/null)" in
        zygote64_32|zygote32_64) return 0 ;;
        *) return 1 ;;
    esac
}

wait_zygote_progress() {
    _max="${1:-25}"
    _i=0
    while [ "$_i" -lt "$_max" ]; do
        _st="$(getprop init.svc.zygote 2>/dev/null)"
        if [ "$_st" = "running" ] || [ "$_st" = "restarting" ]; then
            return 0
        fi
        sleep "${SR_POLL_SLEEP:-0.1}"
        _i=$((_i + 1))
    done
    return 1
}

ensure_zygote_secondary() {
    if has_zygote_secondary && [ "$(getprop init.svc.zygote_secondary 2>/dev/null)" = "stopped" ]; then
        setprop ctl.start zygote_secondary 2>/dev/null || true
    fi
}

has_enabled_hook_modules() {
    _mods="${SR_MODULES_DIR:-/data/adb/modules}"
    for _name in zygisk_vector zygisk_lsposed zygisksu neozygisk rezygisk; do
        _d="$_mods/$_name"
        if [ -d "$_d" ] && [ ! -f "$_d/disable" ] && [ ! -f "$_d/remove" ]; then
            return 0
        fi
    done
    return 1
}

rearm_zygisk_ctl() {
    _mods="${SR_MODULES_DIR:-/data/adb/modules}"
    _ksu_bin="${SR_KSU_BIN_DIR:-/data/adb/ksu/bin}"
    _ap_bin="${SR_AP_BIN_DIR:-/data/adb/ap/bin}"
    _zsu="$_mods/zygisksu"

    if [ -d "$_zsu" ] && [ ! -f "$_zsu/disable" ] && [ ! -f "$_zsu/remove" ] &&
        [ ! -x "$_zsu/bin/zygisk-ptrace64" ] && [ ! -x "$_zsu/bin/zygisk-ptrace32" ]; then
        _zn_cmd=""
        for _cand in "$_ksu_bin/znctl" "$_ap_bin/znctl" "$_zsu/bin/znctl" "$_zsu/bin/zygiskd"; do
            if [ -x "$_cand" ]; then
                _zn_cmd="$_cand"
                break
            fi
        done
        if [ -z "$_zn_cmd" ]; then
            _zn_cmd="$(command -v znctl 2>/dev/null || true)"
        fi
        if [ -n "$_zn_cmd" ]; then
            "$_zn_cmd" start >/dev/null 2>&1 || true
        fi
    fi

    for _mod in "$_mods/zygisksu" "$_mods/neozygisk" "$_mods/rezygisk"; do
        if [ -d "$_mod" ] && [ ! -f "$_mod/disable" ] && [ ! -f "$_mod/remove" ]; then
            for _tr in "$_mod/bin/zygisk-ptrace64" "$_mod/bin/zygisk-ptrace32"; do
                if [ -x "$_tr" ]; then
                    "$_tr" ctl start >/dev/null 2>&1 || true
                    break
                fi
            done
        fi
    done
}

resolve_nsenter() {
    _ksu_bin="${SR_KSU_BIN_DIR:-/data/adb/ksu/bin}"
    _magisk_dir="${SR_MAGISK_DIR:-/data/adb/magisk}"
    _ap_bin="${SR_AP_BIN_DIR:-/data/adb/ap/bin}"
    _ns="$(command -v nsenter 2>/dev/null || true)"
    if [ -n "$_ns" ]; then
        _NS_BIN="$_ns"
        _NS_SUB=""
        return 0
    fi
    for _bb in "$_ksu_bin/busybox" "$_magisk_dir/busybox" "$_ap_bin/busybox"; do
        if [ -x "$_bb" ] && "$_bb" nsenter --help >/dev/null 2>&1; then
            _NS_BIN="$_bb"
            _NS_SUB="nsenter"
            return 0
        fi
    done
    return 1
}

run_global_ns_timed() {
    _dir="$1"
    _script="$2"
    _bg="$3"
    if ! resolve_nsenter; then
        return 1
    fi
    if [ "$_bg" = "1" ]; then
        if [ -n "$_NS_SUB" ]; then
            (cd "$_dir" && "$_NS_BIN" "$_NS_SUB" -t 1 -m -- sh "$_script" </dev/null >/dev/null 2>&1 &)
        else
            (cd "$_dir" && "$_NS_BIN" -t 1 -m -- sh "$_script" </dev/null >/dev/null 2>&1 &)
        fi
        return 0
    fi

    if command -v timeout >/dev/null 2>&1; then
        if [ -n "$_NS_SUB" ]; then
            (cd "$_dir" && timeout 2 "$_NS_BIN" "$_NS_SUB" -t 1 -m -- sh "$_script" </dev/null >/dev/null 2>&1) || true
        else
            (cd "$_dir" && timeout 2 "$_NS_BIN" -t 1 -m -- sh "$_script" </dev/null >/dev/null 2>&1) || true
        fi
    else
        if [ -n "$_NS_SUB" ]; then
            (cd "$_dir" && "$_NS_BIN" "$_NS_SUB" -t 1 -m -- sh "$_script" </dev/null >/dev/null 2>&1) &
        else
            (cd "$_dir" && "$_NS_BIN" -t 1 -m -- sh "$_script" </dev/null >/dev/null 2>&1) &
        fi
        _pid=$!
        _t=0
        while [ "$_t" -lt 20 ] && kill -0 "$_pid" 2>/dev/null; do
            sleep "${SR_POLL_SLEEP:-0.1}"
            _t=$((_t + 1))
        done
        if kill -0 "$_pid" 2>/dev/null; then
            kill -9 "$_pid" 2>/dev/null || true
        fi
        wait "$_pid" 2>/dev/null || true
    fi
    return 0
}

relaunch_dead_daemons() {
    _mods="${SR_MODULES_DIR:-/data/adb/modules}"

    for _lsp in "$_mods/zygisk_vector" "$_mods/zygisk_lsposed"; do
        if [ -d "$_lsp" ] && [ ! -f "$_lsp/disable" ] && [ ! -f "$_lsp/remove" ] && [ -f "$_lsp/service.sh" ]; then
            if ! pidof lspd >/dev/null 2>&1; then
                if run_global_ns_timed "$_lsp" "./service.sh" 1; then
                    _w=0
                    while [ "$_w" -lt 20 ] && ! pidof lspd >/dev/null 2>&1; do
                        sleep "${SR_POLL_SLEEP:-0.1}"
                        _w=$((_w + 1))
                    done
                fi
            fi
            break
        fi
    done

    _zsu="$_mods/zygisksu"
    if [ -d "$_zsu" ] && [ ! -f "$_zsu/disable" ] && [ ! -f "$_zsu/remove" ] &&
        [ ! -x "$_zsu/bin/zygisk-ptrace64" ] && [ ! -x "$_zsu/bin/zygisk-ptrace32" ] &&
        [ -f "$_zsu/post-fs-data.sh" ]; then
        if ! pidof zn-daemon >/dev/null 2>&1 && ! pidof zygiskd >/dev/null 2>&1; then
            if run_global_ns_timed "$_zsu" "./post-fs-data.sh" 0; then
                _z=0
                while [ "$_z" -lt 10 ] && ! pidof zn-daemon >/dev/null 2>&1 && ! pidof zygiskd >/dev/null 2>&1; do
                    sleep "${SR_POLL_SLEEP:-0.1}"
                    _z=$((_z + 1))
                done
            fi
        fi
    fi
}

replay_zygote_onrestart_fallback() {
    vdc volume abort_fuse >/dev/null 2>&1 || true
    for _svc in audioserver cameraserver media netd wificond; do
        setprop ctl.restart "$_svc" 2>/dev/null || true
    done
}

replay_zygote_onrestart() {
    _rz="$(getprop ro.zygote 2>/dev/null)"
    _rc=""
    if [ -n "$_rz" ]; then
        _hw="${SR_INIT_HW_DIR:-/system/etc/init/hw}"
        _root="${SR_INIT_ROOT_DIR:-/}"
        if [ -f "$_hw/init.${_rz}.rc" ]; then
            _rc="$_hw/init.${_rz}.rc"
        elif [ -f "${_root%/}/init.${_rz}.rc" ]; then
            _rc="${_root%/}/init.${_rz}.rc"
        fi
    fi

    if [ -z "$_rc" ]; then
        replay_zygote_onrestart_fallback
        return 0
    fi

    _cr="$(printf '\r')"
    _in_zygote=0
    _handled=0
    while IFS= read -r _line || [ -n "$_line" ]; do
        _line="${_line%"$_cr"}"
        _trim="${_line#"${_line%%[! 	]*}"}"
        case "$_trim" in
            ""|"#"*) continue ;;
            "service zygote "*)
                _in_zygote=1
                continue
                ;;
            "service "*|"on "*|"import "*)
                if [ "$_in_zygote" -eq 1 ]; then
                    _in_zygote=0
                fi
                continue
                ;;
        esac

        if [ "$_in_zygote" -ne 1 ]; then
            continue
        fi

        case "$_trim" in
            "onrestart restart --only-if-running "*)
                _svc="${_trim#onrestart restart --only-if-running }"
                _svc="${_svc%%[ 	]*}"
                if [ -n "$_svc" ]; then
                    _handled=1
                    if [ "$(getprop "init.svc.${_svc}" 2>/dev/null)" = "running" ]; then
                        setprop ctl.restart "$_svc" 2>/dev/null || true
                    fi
                fi
                ;;
            "onrestart restart "*)
                _svc="${_trim#onrestart restart }"
                _svc="${_svc%%[ 	]*}"
                if [ -n "$_svc" ]; then
                    _handled=1
                    setprop ctl.restart "$_svc" 2>/dev/null || true
                fi
                ;;
            "onrestart write "*)
                _rest="${_trim#onrestart write }"
                _path="${_rest%%[ 	]*}"
                _val="${_rest#"$_path"}"
                _val="${_val#"${_val%%[! 	]*}"}"
                if [ -n "$_path" ] && [ -n "$_val" ]; then
                    _handled=1
                    if [ -w "$_path" ]; then
                        printf '%s\n' "$_val" > "$_path" 2>/dev/null || true
                    fi
                fi
                ;;
            "onrestart exec_background "*|"onrestart exec "*)
                case "$_trim" in
                    *"/vdc "*)
                        _vdc_args="${_trim#*/vdc }"
                        if [ -n "$_vdc_args" ]; then
                            _handled=1
                            # shellcheck disable=SC2086
                            vdc $_vdc_args >/dev/null 2>&1 || true
                        fi
                        ;;
                esac
                ;;
        esac
    done < "$_rc"

    if [ "$_handled" -eq 0 ]; then
        replay_zygote_onrestart_fallback
    fi
}

do_zygote_default() {
    rearm_zygisk_ctl
    setprop ctl.restart zygote
    if has_zygote_secondary; then
        wait_zygote_progress 20 || true
        ensure_zygote_secondary
    fi
}

do_surfaceflinger() {
    rearm_zygisk_ctl
    if [ "$(getprop init.svc.surfaceflinger 2>/dev/null)" = "running" ]; then
        _old_pid="$(pidof zygote64 2>/dev/null || pidof zygote 2>/dev/null || true)"
        setprop ctl.restart surfaceflinger
        _cascaded=0
        _i=0
        while [ "$_i" -lt 25 ]; do
            _st="$(getprop init.svc.zygote 2>/dev/null)"
            if [ "$_st" = "restarting" ] || [ "$_st" = "stopped" ]; then
                _cascaded=1
                break
            fi
            _cur_pid="$(pidof zygote64 2>/dev/null || pidof zygote 2>/dev/null || true)"
            if [ -n "$_cur_pid" ] && [ "$_cur_pid" != "$_old_pid" ]; then
                _cascaded=1
                break
            fi
            sleep "${SR_POLL_SLEEP:-0.1}"
            _i=$((_i + 1))
        done
        if [ "$_cascaded" -eq 0 ]; then
            setprop ctl.restart zygote
        else
            wait_zygote_progress 25 || setprop ctl.restart zygote
        fi
        ensure_zygote_secondary
    else
        do_zygote_default
    fi
}

do_ksu_emulated() {
    _ksu_bin="${SR_KSU_BIN_DIR:-/data/adb/ksu/bin}"
    _ksu_daemon="${SR_KSU_DAEMON:-/data/adb/ksud}"
    _ksud=""
    for _k in "$_ksu_bin/ksud" "$_ksu_daemon"; do
        if [ -x "$_k" ] && "$_k" soft-reboot --help >/dev/null 2>&1; then
            _ksud="$_k"
            break
        fi
    done

    if [ -n "$_ksud" ]; then
        if "$_ksud" soft-reboot >/dev/null 2>&1; then
            _active=0
            _i=0
            while [ "$_i" -lt 50 ]; do
                if [ "$(getprop sys.boot_completed 2>/dev/null)" = "0" ] ||
                    [ "$(getprop init.svc.zygote 2>/dev/null)" != "running" ]; then
                    _active=1
                    break
                fi
                sleep "${SR_POLL_SLEEP:-0.1}"
                _i=$((_i + 1))
            done
            if [ "$_active" -eq 1 ]; then
                return 0
            fi
        fi
        if [ "$(getprop init.svc.surfaceflinger 2>/dev/null)" != "running" ] ||
            [ "$(getprop init.svc.netd 2>/dev/null)" != "running" ]; then
            start >/dev/null 2>&1 || true
        fi
    fi

    do_zygote_default
}

do_zygote_staged() {
    setprop ctl.stop zygote
    if has_zygote_secondary; then
        setprop ctl.stop zygote_secondary 2>/dev/null || true
    fi
    _ss="$(pidof system_server 2>/dev/null || true)"
    if [ -n "$_ss" ]; then
        # shellcheck disable=SC2086
        kill -9 $_ss 2>/dev/null || true
    fi
    _i=0
    while [ "$_i" -lt 30 ] && [ -n "$(pidof system_server 2>/dev/null)" ]; do
        sleep "${SR_POLL_SLEEP:-0.1}"
        _i=$((_i + 1))
    done

    replay_zygote_onrestart

    if [ "$RELAUNCH_DAEMONS" = "1" ]; then
        relaunch_dead_daemons
    fi
    if has_enabled_hook_modules; then
        sleep "${SR_SETTLE_SLEEP:-1}"
    fi
    rearm_zygisk_ctl

    setprop ctl.start zygote
    wait_zygote_progress 20 || setprop ctl.restart zygote
    ensure_zygote_secondary
}

METHOD="${1:-zygote}"
RELAUNCH_DAEMONS="${2:-0}"

escape_cgroups

case "$METHOD" in
    surfaceflinger) do_surfaceflinger ;;
    ksu_emulated) do_ksu_emulated ;;
    zygote_staged) do_zygote_staged ;;
    *) do_zygote_default ;;
esac
