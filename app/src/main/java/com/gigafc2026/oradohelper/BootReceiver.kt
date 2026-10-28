package com.gigafc2026.oradohelper

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val wanted = context.getSharedPreferences("orado", Context.MODE_PRIVATE)
            .getBoolean("scheduler_wanted", false)
        if (wanted) SchedulerService.start(context)
    }
}
