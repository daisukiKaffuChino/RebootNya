package github.daisukikaffuchino.rebootnya

import android.content.Context
import android.graphics.Color
import android.os.Bundle
import androidx.core.content.edit
import androidx.core.graphics.drawable.toDrawable
import github.daisukikaffuchino.rebootnya.data.ListItemEnum
import github.daisukikaffuchino.rebootnya.databinding.ActivityMainBinding
import github.daisukikaffuchino.rebootnya.utils.NyaSettings
import github.daisukikaffuchino.rebootnya.utils.ShizukuUtil
import github.daisukikaffuchino.rebootnya.utils.ShortcutHelper
import rikka.shizuku.Shizuku
import kotlin.properties.Delegates

import android.content.Intent

import androidx.core.view.WindowCompat

class MainActivity : BaseActivity() {
    companion object {
        const val ACTION_LAUNCH = "github.daisukikaffuchino.rebootnya.action.LAUNCH"
        const val ACTION_CLOSE = "github.daisukikaffuchino.rebootnya.action.CLOSE"
        const val ACTION_TOGGLE = "github.daisukikaffuchino.rebootnya.action.TOGGLE"
        const val EXTRA_ACTION_ITEM = "extra"

        private const val EXTERNAL_LAUNCH_FLAGS =
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK

        fun createLaunchIntent(context: Context): Intent {
            return Intent(context, MainActivity::class.java).apply {
                action = ACTION_LAUNCH
                flags = EXTERNAL_LAUNCH_FLAGS
            }
        }

        fun createRunIntent(context: Context, item: ListItemEnum): Intent {
            return Intent(context, MainActivity::class.java).apply {
                action = Intent.ACTION_RUN
                flags = EXTERNAL_LAUNCH_FLAGS
                putExtra(EXTRA_ACTION_ITEM, item.displayName)
            }
        }

        var listFilterStatus by Delegates.notNull<Boolean>()
        fun checkListFilterStatus(): Boolean {
            return Shizuku.pingBinder()
                    && !ShizukuUtil.isShizukuRoot()
                    && NyaSettings.getWorkMode() == NyaSettings.MODE.SHIZUKU
                    && NyaSettings.getIsHideUnavailableOptions()
        }
    }

    var uiStyleChanged by Delegates.notNull<Int>()
    var workModeChanged by Delegates.notNull<Int>()
    var isActivityVisible = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        listFilterStatus = checkListFilterStatus()
        uiStyleChanged = NyaSettings.getMainInterfaceStyle()
        workModeChanged = NyaSettings.getWorkMode()

        val window = getWindow()
        window?.setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
        if (window != null) {
            WindowCompat.setDecorFitsSystemWindows(window, false)
        }

        val binding: ActivityMainBinding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.getRoot())

        val shortcutVersion = NyaSettings.preferences.getInt("shortcutVersion", 0)
        if (!NyaSettings.preferences.getBoolean("isShortcutCreated", false) ||
            shortcutVersion < ShortcutHelper.SHORTCUT_SCHEMA_VERSION
        ) {
            val shortcutHelper = ShortcutHelper(this)
            if (shortcutHelper.setDynamicShortcuts(shortcutHelper.items)) {
                NyaSettings.preferences.edit {
                    putBoolean("isShortcutCreated", true)
                    putInt("shortcutVersion", ShortcutHelper.SHORTCUT_SCHEMA_VERSION)
                }
            }
        }

        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            ACTION_LAUNCH -> {
                // Already launched, nothing specific needed as activity is brought to front
            }
            ACTION_CLOSE -> {
                finish()
            }
            ACTION_TOGGLE -> {
                if (isActivityVisible) {
                    finish()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        isActivityVisible = true
        if (listFilterStatus != checkListFilterStatus() ||
            uiStyleChanged != NyaSettings.getMainInterfaceStyle() ||
            workModeChanged != NyaSettings.getWorkMode()
        )
            recreate()
    }

    override fun onStop() {
        super.onStop()
        isActivityVisible = false
    }

}
