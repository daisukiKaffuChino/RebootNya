package github.daisukikaffuchino.rebootnya

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import com.topjohnwu.superuser.Shell
import github.daisukikaffuchino.rebootnya.databinding.ActivitySettingsBinding
import github.daisukikaffuchino.rebootnya.fragment.DevicePolicyFragment
import github.daisukikaffuchino.rebootnya.fragment.LicenseFragment
import github.daisukikaffuchino.rebootnya.fragment.SettingsFragment
import github.daisukikaffuchino.rebootnya.utils.NyaSettings
import github.daisukikaffuchino.rebootnya.utils.RootUtil
import github.daisukikaffuchino.rebootnya.utils.ShizukuUtil
import github.daisukikaffuchino.rebootnya.utils.getAppVer
import rikka.shizuku.Shizuku
import rikka.shizuku.Shizuku.OnRequestPermissionResultListener
import rikka.sui.Sui


class SettingsActivity : BaseActivity() {
    companion object {
        const val SHIZUKU_REQUEST_CODE: Int = 1000
        private const val STATE_PLAY_FADE_IN = "state_play_fade_in"
        private const val RECREATE_FADE_DURATION_MS = 240L
    }

    lateinit var binding: ActivitySettingsBinding
    private var chromeInitialized = false
    private var playFadeInOnNextCreate = false
    private var isRecreatingWithFade = false
    private val requestPermissionResultListener =
        OnRequestPermissionResultListener { requestCode: Int, grantResult: Int ->
            this.onRequestPermissionsResult(
                requestCode,
                grantResult
            )
        }

    lateinit var context: Context

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        playFadeInOnNextCreate = savedInstanceState?.getBoolean(STATE_PLAY_FADE_IN, false) == true
        this.theme.applyStyle(
            rikka.material.preference.R.style.ThemeOverlay_Rikka_Material3_Preference,
            true
        )
        applyBlackThemeOverlayIfNeeded()

        context = this
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.settingsToolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.settings_fragment_container, SettingsFragment())
                .commitNow()
        }

        supportFragmentManager.addOnBackStackChangedListener { updateChrome() }
        updateChrome()
        applyPendingFadeIn()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(STATE_PLAY_FADE_IN, playFadeInOnNextCreate)
        super.onSaveInstanceState(outState)
    }

    @SuppressLint("SetTextI18n")
    override fun onStart() {
        super.onStart()
        Shizuku.addRequestPermissionResultListener(requestPermissionResultListener)

        val workingMode = NyaSettings.getWorkMode()
        val isPermitted = when (workingMode) {
            NyaSettings.MODE.ROOT -> Shell.isAppGrantedRoot() != false
            NyaSettings.MODE.SHIZUKU -> ShizukuUtil(context).checkShizukuPermission()
            else -> false
        }
        if (isPermitted)
            setWorkingStatus(workingMode)
        else {
            binding.run {
                textVerInfo.text =
                    "RebootNya ${getAppVer(context)}\n${getString(R.string.click_request_pm)}"
                textWorkStatus.text = getString(R.string.not_working)
                taffy.setImageResource(R.drawable.taffy_no)

                cardStatus.setOnClickListener {
                    when (workingMode) {
                        NyaSettings.MODE.ROOT -> RootUtil(context).requestRoot()
                        NyaSettings.MODE.SHIZUKU -> {
                            if (!Shizuku.pingBinder()) {
                                Toast.makeText(
                                    context,
                                    R.string.shizuku_not_run,
                                    Toast.LENGTH_SHORT
                                ).show()
                                return@setOnClickListener
                            }
                            Shizuku.requestPermission(SHIZUKU_REQUEST_CODE)
                        }
                    }
                }
            }
        }

    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            if (supportFragmentManager.backStackEntryCount > 0) {
                supportFragmentManager.popBackStack()
            } else {
                finish()
            }
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    fun openLicenseFragment() {
        showSubPage(R.string.open_source_license)
        supportFragmentManager.beginTransaction()
            .setReorderingAllowed(true)
            .setCustomAnimations(
                R.anim.fragment_slide_in_right,
                R.anim.fragment_slide_out_left,
                R.anim.fragment_slide_in_left,
                R.anim.fragment_slide_out_right
            )
            .replace(R.id.settings_fragment_container, LicenseFragment())
            .addToBackStack(LicenseFragment::class.java.name)
            .commit()
    }

    fun openDevicePolicyFragment() {
        showSubPage(R.string.device_policy)
        supportFragmentManager.beginTransaction()
            .setReorderingAllowed(true)
            .setCustomAnimations(
                R.anim.fragment_slide_in_right,
                R.anim.fragment_slide_out_left,
                R.anim.fragment_slide_in_left,
                R.anim.fragment_slide_out_right
            )
            .replace(R.id.settings_fragment_container, DevicePolicyFragment())
            .addToBackStack(DevicePolicyFragment::class.java.name)
            .commit()
    }

    fun recreateWithFade() {
        if (isRecreatingWithFade) return
        isRecreatingWithFade = true
        playFadeInOnNextCreate = true
        recreate()
    }

    private fun onRequestPermissionsResult(requestCode: Int, grantResult: Int) {
        val granted = grantResult == PackageManager.PERMISSION_GRANTED
        if (granted && NyaSettings.getWorkMode() == NyaSettings.MODE.SHIZUKU
            && requestCode == SHIZUKU_REQUEST_CODE
        ) {
            setWorkingStatus(NyaSettings.MODE.SHIZUKU)
        }
    }

    @SuppressLint("SetTextI18n")
    private fun setWorkingStatus(workingMode: Int) {

        val statusText = when (workingMode) {
            NyaSettings.MODE.SHIZUKU -> {
                val shizukuVersion = Shizuku.getVersion()
                if (Sui.init(context.packageName)) {
                    "${getString(R.string.working)} <Sui - $shizukuVersion>"
                } else {
                    "${getString(R.string.working)} <Shizuku - $shizukuVersion>"
                }
            }

            else -> "${getString(R.string.working)} <Root>"
        }

        binding.apply {
            textWorkStatus.text = statusText
            textVerInfo.text = "RebootNya ${getAppVer(context)}"
            taffy.setImageResource(R.drawable.taffy_ok)
            cardStatus.setOnClickListener(null)
        }
    }

    private fun updateChrome() {
        when (supportFragmentManager.findFragmentById(R.id.settings_fragment_container)) {
            is LicenseFragment -> {
                setStatusCardVisible(false)
                supportActionBar?.title = getString(R.string.open_source_license)
            }

            is DevicePolicyFragment -> {
                setStatusCardVisible(false)
                supportActionBar?.title = getString(R.string.device_policy)
            }

            else -> {
                setStatusCardVisible(true)
                supportActionBar?.title = getString(R.string.setting)
            }
        }
        chromeInitialized = true
        invalidateOptionsMenu()
    }

    private fun showSubPage(titleResId: Int) {
        setStatusCardVisible(false)
        supportActionBar?.setTitle(titleResId)
    }

    private fun setStatusCardVisible(visible: Boolean) {
        val card = binding.cardStatus
        val shouldAnimate = chromeInitialized && card.isShown != visible
        card.animate().cancel()

        if (!shouldAnimate) {
            card.visibility = if (visible) View.VISIBLE else View.GONE
            card.alpha = 1f
            card.translationY = 0f
            return
        }

        val offset = resources.displayMetrics.density * 12f
        if (visible) {
            card.visibility = View.VISIBLE
            card.alpha = 0f
            card.translationY = -offset
            card.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(180L)
                .start()
        } else {
            card.animate()
                .alpha(0f)
                .translationY(-offset)
                .setDuration(140L)
                .withEndAction {
                    card.visibility = View.GONE
                    card.alpha = 1f
                    card.translationY = 0f
                }
                .start()
        }
    }

    private fun applyPendingFadeIn() {
        if (!playFadeInOnNextCreate) {
            binding.root.alpha = 1f
            return
        }

        binding.root.alpha = 0.5f
        binding.root.post {
            binding.root.animate().cancel()
            binding.root.animate()
                .alpha(1f)
                .setDuration(RECREATE_FADE_DURATION_MS)
                .withEndAction {
                    playFadeInOnNextCreate = false
                    isRecreatingWithFade = false
                }
                .start()
        }
    }

}
