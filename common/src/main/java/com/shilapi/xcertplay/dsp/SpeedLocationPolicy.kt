package com.shilapi.xcertplay.dsp

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/**
 * Single source of truth for when the CarPlay foreground service needs the location type.
 * The permission itself is only ever requested from the speed-compensation settings UI.
 */
internal object SpeedLocationPolicy {
    fun isRequested(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        return DspSpeedCompensationStore(context).load().active &&
            DspProfileRuntime.isEnabled(context)
    }

    fun canUse(context: Context): Boolean =
        isRequested(context) &&
            context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
}
