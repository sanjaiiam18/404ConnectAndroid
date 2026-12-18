package com.os404.connect.continuity

import android.Manifest
import android.app.role.RoleManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

data class CallsSmsEligibilitySnapshot(
    val phoneStatePermissionGranted: Boolean,
    val smsReceivePermissionGranted: Boolean,
    val notificationListenerGranted: Boolean,
    val dialerRoleHeld: Boolean,
    val smsRoleHeld: Boolean,
    val callScreeningRoleHeld: Boolean
)

/**
 * Inspects real Android runtime permissions and default-app RoleManager eligibility
 * without bypassing any Android role restrictions.
 */
object CallsSmsStatusHelper {
    fun inspect(context: Context, notificationListenerGranted: Boolean): CallsSmsEligibilitySnapshot {
        val phoneGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
        val smsGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECEIVE_SMS
        ) == PackageManager.PERMISSION_GRANTED

        var dialerRole = false
        var smsRole = false
        var screeningRole = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val rm = context.getSystemService(Context.ROLE_SERVICE) as? RoleManager
            if (rm != null) {
                dialerRole = runCatching { rm.isRoleHeld(RoleManager.ROLE_DIALER) }.getOrDefault(false)
                smsRole = runCatching { rm.isRoleHeld(RoleManager.ROLE_SMS) }.getOrDefault(false)
                screeningRole = runCatching { rm.isRoleHeld(RoleManager.ROLE_CALL_SCREENING) }.getOrDefault(false)
            }
        }

        return CallsSmsEligibilitySnapshot(
            phoneStatePermissionGranted = phoneGranted,
            smsReceivePermissionGranted = smsGranted,
            notificationListenerGranted = notificationListenerGranted,
            dialerRoleHeld = dialerRole,
            smsRoleHeld = smsRole,
            callScreeningRoleHeld = screeningRole
        )
    }
}
