package io.github.dirak44.duplicatechecker

import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.core.content.IntentCompat

/** Empfängt, wie es nach dem Herunterladen eines Updates weitergeht. Nur Android selbst kann ihn erreichen. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val model = (context.applicationContext as DuplicateApp).model
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val question = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                try {
                    context.startActivity(question?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) ?: return)
                } catch (_: ActivityNotFoundException) {
                    model.updateEnded(PackageInstaller.STATUS_FAILURE)
                }
            }
            else -> model.updateEnded(status)
        }
    }
}
