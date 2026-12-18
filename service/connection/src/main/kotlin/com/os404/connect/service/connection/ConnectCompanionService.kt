package com.os404.connect.service.connection

import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.CompanionDeviceManager
import android.companion.CompanionDeviceService
import android.content.Context
import android.content.IntentSender
import android.os.Build
import androidx.annotation.RequiresApi
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * CompanionDeviceService integration for Android 12+ (`API 31+`) device presence callbacks.
 */
@RequiresApi(Build.VERSION_CODES.S)
@AndroidEntryPoint
class ConnectCompanionService : CompanionDeviceService() {

    @Inject
    lateinit var coordinator: DeviceConnectionCoordinator

    override fun onDeviceAppeared(associationInfo: AssociationInfo) {
        coordinator.onCompanionDeviceAppeared()
    }

    override fun onDeviceDisappeared(associationInfo: AssociationInfo) {
        coordinator.onCompanionDeviceDisappeared()
    }
}

object CompanionAssociationHelper {
    fun isSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O

    fun getAssociationsCount(context: Context): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return 0
        val cdm = context.getSystemService(Context.COMPANION_DEVICE_SERVICE) as? CompanionDeviceManager
            ?: return 0
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            cdm.myAssociations.size
        } else {
            @Suppress("DEPRECATION")
            cdm.associations.size
        }
    }

    fun requestAssociation(
        context: Context,
        onIntentReady: (IntentSender) -> Unit,
        onError: (String) -> Unit
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            onError("Companion Device Manager requires Android 8.0+")
            return
        }
        val cdm = context.getSystemService(Context.COMPANION_DEVICE_SERVICE) as? CompanionDeviceManager
        if (cdm == null) {
            onError("CompanionDeviceManager unavailable on this device")
            return
        }

        val requestBuilder = AssociationRequest.Builder()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestBuilder.setSelfManaged(true)
            requestBuilder.setDisplayName("404OS Computer")
        }
        val request = requestBuilder.build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            cdm.associate(
                request,
                context.mainExecutor,
                object : CompanionDeviceManager.Callback() {
                    override fun onAssociationPending(intentSender: IntentSender) {
                        onIntentReady(intentSender)
                    }

                    override fun onFailure(error: CharSequence?) {
                        onError(error?.toString() ?: "Companion association failed")
                    }
                }
            )
        } else {
            @Suppress("DEPRECATION")
            cdm.associate(
                request,
                object : CompanionDeviceManager.Callback() {
                    override fun onDeviceFound(chooserLauncher: IntentSender) {
                        onIntentReady(chooserLauncher)
                    }

                    override fun onFailure(error: CharSequence?) {
                        onError(error?.toString() ?: "Companion association failed")
                    }
                },
                null
            )
        }
    }
}
