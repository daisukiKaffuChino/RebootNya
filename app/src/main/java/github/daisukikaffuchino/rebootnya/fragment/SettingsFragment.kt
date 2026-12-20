package github.daisukikaffuchino.rebootnya.fragment

import android.app.UiModeManager
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.edit
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.TwoStatePreference
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import github.daisukikaffuchino.rebootnya.R
import github.daisukikaffuchino.rebootnya.SettingsActivity
import github.daisukikaffuchino.rebootnya.data.AppLocales
import github.daisukikaffuchino.rebootnya.preference.EditTextPreference
import github.daisukikaffuchino.rebootnya.preference.IntegerSimpleMenuPreference
import github.daisukikaffuchino.rebootnya.tile.LockScreenTileService
import github.daisukikaffuchino.rebootnya.tile.PowerMenuTileService
import github.daisukikaffuchino.rebootnya.utils.NyaSettings
import github.daisukikaffuchino.rebootnya.utils.ShizukuUtil
import github.daisukikaffuchino.rebootnya.utils.ShortcutHelper
import github.daisukikaffuchino.rebootnya.utils.openUrlLink
import github.daisukikaffuchino.rebootnya.utils.sendEmail
import github.daisukikaffuchino.rebootnya.utils.toHtml
import rikka.core.util.ResourceUtils
import rikka.material.app.LocaleDelegate
import rikka.recyclerview.addEdgeSpacing
import rikka.recyclerview.fixEdgeEffect
import rikka.shizuku.Shizuku
import rikka.widget.borderview.BorderRecyclerView
import java.util.Locale


class SettingsFragment : PreferenceFragmentCompat() {

    private lateinit var workModePreference: IntegerSimpleMenuPreference
    private lateinit var shellModePreference: IntegerSimpleMenuPreference
    private lateinit var userServiceInfoPreference: Preference
    private lateinit var softRebootMethodPreference: IntegerSimpleMenuPreference
    private lateinit var softRebootRelaunchDaemonsPreference: TwoStatePreference
    private lateinit var softRebootMethodInfoPreference: Preference
    private lateinit var devicePolicyPreference: Preference
    private lateinit var hideUnavailableOptionsPreference: TwoStatePreference
    private lateinit var dynamicColorPreference: TwoStatePreference
    private lateinit var blackThemePreference: TwoStatePreference
    private lateinit var nightModePreference: IntegerSimpleMenuPreference
    private lateinit var languagePreference: ListPreference
    private lateinit var editTextPreference: EditTextPreference
    private lateinit var quickAddTilePreference: Preference
    private lateinit var pinShortcutsPreference: Preference
    private lateinit var clearShortcutsPreference: Preference
    private lateinit var translationPreference: Preference
    private lateinit var developerPreference: Preference
    private lateinit var projectInfoPreference: Preference
    private lateinit var licensePreference: Preference

    private fun recreateActivityWithFade() {
        (activity as? SettingsActivity)?.recreateWithFade() ?: activity?.recreate()
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val context = requireContext()
        preferenceManager.setStorageDeviceProtected()
        preferenceManager.sharedPreferencesName = NyaSettings.NAME
        preferenceManager.sharedPreferencesMode = Context.MODE_PRIVATE
        setPreferencesFromResource(R.xml.preference_settings, null)

        workModePreference = findPreference("work_mode")!!
        shellModePreference = findPreference("shizuku_shell_mode")!!
        userServiceInfoPreference = findPreference("user_service_mode_info")!!
        softRebootMethodPreference = findPreference("soft_reboot_method")!!
        softRebootRelaunchDaemonsPreference = findPreference("soft_reboot_relaunch_daemons")!!
        softRebootMethodInfoPreference = findPreference("soft_reboot_method_info")!!
        devicePolicyPreference = findPreference("device_policy")!!
        hideUnavailableOptionsPreference = findPreference("hide_unavailable_options")!!
        dynamicColorPreference = findPreference("dynamic_color")!!
        blackThemePreference = findPreference("black_theme")!!
        nightModePreference = findPreference("night_mode")!!
        languagePreference = findPreference("language")!!
        editTextPreference = findPreference("edit_text")!!
        quickAddTilePreference = findPreference("quick_add_tile")!!
        pinShortcutsPreference = findPreference("pin_shortcuts")!!
        clearShortcutsPreference = findPreference("clear_shortcuts")!!
        translationPreference = findPreference("translation")!!
        developerPreference = findPreference("developer")!!
        projectInfoPreference = findPreference("repo")!!
        licensePreference = findPreference("licenses")!!

        val work = NyaSettings.getWorkMode()
        workModePreference.onPreferenceChangeListener =
            Preference.OnPreferenceChangeListener { _: Preference?, value: Any? ->
                if (value is Int && work != value)
                    recreateActivityWithFade()
                true
            }

        if (work == NyaSettings.MODE.ROOT) {
            shellModePreference.isVisible = false
            userServiceInfoPreference.isVisible = false
            hideUnavailableOptionsPreference.isVisible = false
        }

        userServiceInfoPreference.onPreferenceClickListener = Preference.OnPreferenceClickListener {
            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.about_user_service)
                .setMessage(R.string.about_user_service_content)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            true
        }

        softRebootRelaunchDaemonsPreference.isVisible =
            NyaSettings.getSoftRebootMethod() == NyaSettings.SOFT_REBOOT_METHOD.ZYGOTE_STAGED
        updateSoftRebootPreferencesState()
        hideUnavailableOptionsPreference.onPreferenceChangeListener =
            Preference.OnPreferenceChangeListener { _: Preference?, value: Any? ->
                if (value is Boolean) {
                    updateSoftRebootPreferencesState(hideUnavailable = value)
                }
                true
            }
        softRebootMethodPreference.onPreferenceChangeListener =
            Preference.OnPreferenceChangeListener { _: Preference?, value: Any? ->
                if (value is Int) {
                    softRebootRelaunchDaemonsPreference.isVisible =
                        value == NyaSettings.SOFT_REBOOT_METHOD.ZYGOTE_STAGED
                }
                true
            }

        softRebootMethodInfoPreference.onPreferenceClickListener =
            Preference.OnPreferenceClickListener {
                MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.about_soft_reboot_method)
                    .setMessage(R.string.about_soft_reboot_method_content)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
                true
            }

        devicePolicyPreference.onPreferenceClickListener = Preference.OnPreferenceClickListener {
            (activity as? SettingsActivity)?.openDevicePolicyFragment()
            true
        }

        nightModePreference.value = NyaSettings.getNightMode(context)
        blackThemePreference.isEnabled =
            NyaSettings.getNightMode(context) != AppCompatDelegate.MODE_NIGHT_NO
        nightModePreference.onPreferenceChangeListener =
            Preference.OnPreferenceChangeListener { _: Preference?, value: Any? ->
                if (value is Int) {
                    blackThemePreference.isEnabled = value != AppCompatDelegate.MODE_NIGHT_NO
                    if (NyaSettings.getNightMode(context) != value) {
                        AppCompatDelegate.setDefaultNightMode(value)
                        if (shouldRecreateForNightModeChange(context, value)) {
                            recreateActivityWithFade()
                        }
                    }
                }
                true
            }
        blackThemePreference.onPreferenceChangeListener =
            Preference.OnPreferenceChangeListener { _: Preference?, value: Any? ->
                if (value is Boolean &&
                    NyaSettings.isBlackThemeEnabled() != value &&
                    ResourceUtils.isNightMode(context.resources.configuration)
                ) {
                    recreateActivityWithFade()
                }
                true
            }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            dynamicColorPreference.onPreferenceChangeListener =
                Preference.OnPreferenceChangeListener { _: Preference?, value: Any? ->
                    if (value is Boolean && NyaSettings.isUsingSystemColor() != value) {
                        recreateActivityWithFade()
                    }
                    true
                }
        } else {
            dynamicColorPreference.isEnabled = false
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            quickAddTilePreference.onPreferenceClickListener =
                Preference.OnPreferenceClickListener {
                    showQuickAddTileDialog(context)
                    true
                }
        } else {
            quickAddTilePreference.isEnabled = false
            quickAddTilePreference.summary = getString(R.string.require_a13)
        }

        languagePreference.onPreferenceChangeListener =
            Preference.OnPreferenceChangeListener { _: Preference?, newValue: Any ->
                if (newValue is String) {
                    val locale: Locale = if ("SYSTEM" == newValue)
                        LocaleDelegate.systemLocale
                    else
                        Locale.forLanguageTag(newValue)
                    LocaleDelegate.defaultLocale = locale
                    recreateActivityWithFade()
                }
                true
            }
        setupLocalePreference()

        pinShortcutsPreference.onPreferenceClickListener = Preference.OnPreferenceClickListener {
            val shortcutHelper = ShortcutHelper(context)
            val shortcutItems = shortcutHelper.items
            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.request_pin_shortcuts)
                .setItems(shortcutItems.map { it.shortLabel }.toTypedArray()) { _, i ->
                    shortcutHelper.requestPinShortcut(shortcutItems[i])
                }
                .show()
            true
        }

        clearShortcutsPreference.onPreferenceClickListener = Preference.OnPreferenceClickListener {
            ShortcutManagerCompat.removeAllDynamicShortcuts(context)
            NyaSettings.preferences.edit {
                putBoolean("isShortcutCreated", false)
                putInt("shortcutVersion", 0)
            }
            Toast.makeText(context, R.string.cleared, Toast.LENGTH_SHORT).show()
            true
        }

        translationPreference.summary =
            context.getString(
                R.string.translation_summary, context.getString(R.string.app_name)
            )
        translationPreference.onPreferenceClickListener = Preference.OnPreferenceClickListener {
            openUrlLink(context, "https://crowdin.com/project/rebootnya")
            true
        }

        developerPreference.onPreferenceClickListener = Preference.OnPreferenceClickListener {
            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.contact_me)
                .setItems(
                    arrayOf(
                        getString(R.string.email),
                        getString(R.string.bilibili)
                    )
                ) { _, i ->
                    when (i) {
                        0 -> sendEmail(context)
                        1 -> openUrlLink(context, "https://space.bilibili.com/178423358")
                    }
                }
                .show()
            true
        }

        projectInfoPreference.onPreferenceClickListener = Preference.OnPreferenceClickListener {
            openUrlLink(context, "https://github.com/daisukiKaffuChino/RebootNya")
            true
        }

        licensePreference.onPreferenceClickListener = Preference.OnPreferenceClickListener {
            (activity as? SettingsActivity)?.openLicenseFragment()
            true
        }
    }

    override fun onResume() {
        super.onResume()
        updateSoftRebootPreferencesState()
    }

    private fun updateSoftRebootPreferencesState(
        hideUnavailable: Boolean = NyaSettings.getIsHideUnavailableOptions()
    ) {
        val disabled = hideUnavailable &&
            NyaSettings.getWorkMode() == NyaSettings.MODE.SHIZUKU &&
            Shizuku.pingBinder() &&
            !ShizukuUtil.isShizukuRoot()
        softRebootMethodPreference.isEnabled = !disabled
        softRebootMethodPreference.summary =
            if (disabled) getString(R.string.shizuku_permission_insufficient) else "%s"
        softRebootRelaunchDaemonsPreference.isEnabled = !disabled
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val rootView = requireActivity().window.decorView
        rootView.viewTreeObserver.addOnGlobalLayoutListener {
            val rect = Rect()
            rootView.getWindowVisibleDisplayFrame(rect)
            val screenHeight = rootView.rootView.height
            val keypadHeight = screenHeight - rect.bottom
            if (keypadHeight < screenHeight * 0.15)
                editTextPreference.getTextInputEditText()?.clearFocus()
        }
    }

    override fun onCreateRecyclerView(
        inflater: LayoutInflater,
        parent: ViewGroup,
        savedInstanceState: Bundle?
    ): RecyclerView {
        val recyclerView =
            super.onCreateRecyclerView(inflater, parent, savedInstanceState) as BorderRecyclerView
        recyclerView.fixEdgeEffect()
        recyclerView.addEdgeSpacing(bottom = 8f, unit = TypedValue.COMPLEX_UNIT_DIP)

        return recyclerView
    }

    private fun shouldRecreateForNightModeChange(context: Context, nightMode: Int): Boolean {
        val targetNightMode = resolveNightModeState(context, nightMode) ?: return true
        val currentNightMode =
            (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                    Configuration.UI_MODE_NIGHT_YES
        return currentNightMode != targetNightMode
    }

    private fun resolveNightModeState(context: Context, nightMode: Int): Boolean? {
        return when (nightMode) {
            AppCompatDelegate.MODE_NIGHT_YES -> true
            AppCompatDelegate.MODE_NIGHT_NO -> false
            AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM -> {
                val uiModeManager = context.getSystemService(UiModeManager::class.java)
                    ?: return null
                when (uiModeManager.nightMode) {
                    UiModeManager.MODE_NIGHT_YES -> true
                    UiModeManager.MODE_NIGHT_NO -> false
                    else -> null
                }
            }

            else -> null
        }

    }

    private fun setupLocalePreference() {
        val localeTags = AppLocales.LOCALES
        val displayLocaleTags = AppLocales.DISPLAY_LOCALES

        languagePreference.entries = displayLocaleTags
        languagePreference.entryValues = localeTags

        val currentLocaleTag = languagePreference.value
        val currentLocaleIndex = localeTags.indexOf(currentLocaleTag)
        val currentLocale = NyaSettings.getLocale()
        val localizedLocales = mutableListOf<CharSequence>()

        for ((index, displayLocale) in displayLocaleTags.withIndex()) {
            if (index == 0) {
                localizedLocales.add(getString(R.string.follow_system))
                continue
            }

            val locale = Locale.forLanguageTag(displayLocale.toString())
            val localeName = if (!TextUtils.isEmpty(locale.script))
                locale.getDisplayScript(locale)
            else
                locale.getDisplayName(locale)

            val localizedLocaleName = if (!TextUtils.isEmpty(locale.script))
                locale.getDisplayScript(currentLocale)
            else
                locale.getDisplayName(currentLocale)

            localizedLocales.add(
                if (index != currentLocaleIndex)
                    "$localeName<br><small>$localizedLocaleName<small>".toHtml()
                else
                    localizedLocaleName
            )
        }

        languagePreference.entries = localizedLocales.toTypedArray()

        languagePreference.summary = when {
            TextUtils.isEmpty(currentLocaleTag) || "SYSTEM" == currentLocaleTag ->
                getString(R.string.follow_system)

            currentLocaleIndex != -1 -> {
                val localizedLocale = localizedLocales[currentLocaleIndex]
                val newLineIndex = localizedLocale.indexOf('\n')
                if (newLineIndex == -1)
                    localizedLocale.toString()
                else
                    localizedLocale.subSequence(0, newLineIndex).toString()
            }

            else -> "Error"
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun showQuickAddTileDialog(context: Context) {
        val tileOptions = listOf(
            QuickTileOption(
                R.string.tile_power_menu,
                R.drawable.ic_tile_power_menu,
                PowerMenuTileService::class.java
            ),
            QuickTileOption(
                R.string.lock_screen,
                R.drawable.ic_tile_lock_screen,
                LockScreenTileService::class.java
            )
        )

        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.quick_add_tile)
            .setItems(tileOptions.map { getString(it.labelResId) }.toTypedArray()) { _, which ->
                requestAddTile(tileOptions[which])
            }
            .show()
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun requestAddTile(option: QuickTileOption) {
        val activity = activity ?: return
        val statusBarManager = activity.getSystemService(StatusBarManager::class.java)
        if (statusBarManager == null) {
            Toast.makeText(activity, R.string.not_support, Toast.LENGTH_SHORT).show()
            return
        }

        statusBarManager.requestAddTileService(
            ComponentName(activity, option.serviceClass),
            getString(option.labelResId),
            Icon.createWithResource(activity, option.iconResId),
            activity.mainExecutor
        ) { result ->
            val messageResId = when (result) {
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> R.string.tile_add_success
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> R.string.tile_already_added
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> R.string.tile_add_cancelled
                else -> R.string.tile_add_failed
            }
            Toast.makeText(activity, messageResId, Toast.LENGTH_SHORT).show()
        }
    }

    private data class QuickTileOption(
        val labelResId: Int,
        val iconResId: Int,
        val serviceClass: Class<*>
    )

}
