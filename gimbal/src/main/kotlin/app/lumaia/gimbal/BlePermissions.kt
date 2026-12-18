package app.lumaia.gimbal

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

object BlePermissions {
    /** Runtime permissions needed for scanning and connecting on this Android version. */
    fun required(): Array<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
        arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    fun granted(ctx: Context): Boolean = required().all { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    fun adapterEnabled(ctx: Context): Boolean =
        (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter?.isEnabled == true

    fun hasBle(ctx: Context): Boolean = ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)
}
