package app.lumaia.app

import android.Manifest
import android.app.LocaleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.LocaleList
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import app.lumaia.app.system.LumaiaSystem
import app.lumaia.app.ui.MainScreen
import app.lumaia.app.ui.PermissionScreen
import app.lumaia.uikit.LumaiaTheme
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    private var permsOk by mutableStateOf(false)
    private var system by mutableStateOf<LumaiaSystem?>(null)

    private val requestPerms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refreshPerms() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        // Draw under the punch-hole in landscape too; the HUD keeps its controls inside the safe area.
        window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        refreshPerms()
        if (!permsOk) requestPerms.launch(wantedPermissions())
        setContent {
            LumaiaTheme {
                val sys = system
                if (!permsOk) PermissionScreen(missing = missingRequired(), onGrant = { requestPerms.launch(wantedPermissions()) }, onSettings = ::openAppSettings)
                else if (sys != null) MainScreen(sys, onQuit = ::quit, onLanguage = ::setLanguage, onDim = ::applyDim)
                LaunchedEffect(permsOk) {
                    if (permsOk) {
                        CaptureService.start(this@MainActivity)
                        while (system == null) { system = (application as LumaiaApp).system; if (system == null) delay(100) }
                        system?.onDimChanged = { on -> runOnUiThread { applyDim(on) } }
                    }
                }
            }
        }
    }

    override fun onResume() { super.onResume(); refreshPerms(); system?.let { applyDim(it.isDimmed()) } }

    private fun required() = listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
    private fun wantedPermissions(): Array<String> = buildList {
        addAll(required())
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= 31) { add(Manifest.permission.BLUETOOTH_SCAN); add(Manifest.permission.BLUETOOTH_CONNECT) }
    }.toTypedArray()
    private fun missingRequired() = required().filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
    private fun refreshPerms() { permsOk = missingRequired().isEmpty() }

    private fun openAppSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    }

    /** Dim mode: lowest backlight + black overlay; camera, stream and recording keep running. */
    private fun applyDim(on: Boolean) {
        val lp = window.attributes
        lp.screenBrightness = if (on) 0.01f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        window.attributes = lp
    }

    private fun setLanguage(tag: String?) {
        if (Build.VERSION.SDK_INT >= 33) {
            getSystemService(LocaleManager::class.java).applicationLocales = if (tag == null) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
        }
    }

    private fun quit() {
        CaptureService.stop(this)
        finishAndRemoveTask()
    }
}
