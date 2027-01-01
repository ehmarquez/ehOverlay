package com.ehmarquez.ehoverlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager

/**
 * Auto-start recording when charging, so a plug-in is never missed just because the overlay
 * service wasn't running.
 *
 * Mechanism: a persisted one-shot JobScheduler job with setRequiresCharging(true) fires when
 * charging starts, even if the process is dead, and survives reboots. When the auto-started
 * service stops (unplug), it re-arms the job for the next plug-in. A persisted 15-minute
 * periodic job is the safety net: it re-arms the charging job if it was consumed (e.g. the
 * user manually stopped recording while plugged in) and starts recording if the phone is
 * plugged in, not recording, and not suppressed. A boot receiver re-arms everything and
 * starts recording immediately if the phone boots while plugged in.
 *
 * Starting a foreground service from the background needs an exemption (battery-optimization
 * exemption is the one the user can grant in settings; boot is exempt by itself). If the
 * start is refused, we post a tap-to-record notification instead of failing silently.
 */
object AutoStart {
    private const val CHARGING_JOB = 1001
    private const val REARM_JOB = 1002
    private const val NOTIF_ID = 2
    private const val CHANNEL = "autostart"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("autostart", Context.MODE_PRIVATE)

    fun isSuppressed(ctx: Context): Boolean = prefs(ctx).getBoolean("suppressed", false)

    fun setSuppressed(ctx: Context, v: Boolean) =
        prefs(ctx).edit().putBoolean("suppressed", v).apply()

    fun isPlugged(ctx: Context): Boolean {
        val intent = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        return (intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
    }

    /**
     * Arms (or cancels) the jobs to match the setting. Safe to call repeatedly: jobs that
     * are already pending are left alone. Re-scheduling the periodic rearm job from inside
     * itself (or on every sync) can make it fire again immediately, looping forever and
     * taking the app down — that was the 1.10.0 launch crash.
     */
    fun sync(ctx: Context) {
        runCatching {
            val js = ctx.getSystemService(JobScheduler::class.java) ?: return
            if (!Settings(ctx).autoStartCharging) {
                js.cancel(CHARGING_JOB)
                js.cancel(REARM_JOB)
                return
            }
            if (js.getPendingJob(CHARGING_JOB) == null) {
                js.schedule(
                    JobInfo.Builder(CHARGING_JOB, ComponentName(ctx, ChargingJobService::class.java))
                        .setRequiresCharging(true)
                        .setPersisted(true)
                        .build()
                )
            }
            if (js.getPendingJob(REARM_JOB) == null) {
                js.schedule(
                    JobInfo.Builder(REARM_JOB, ComponentName(ctx, RearmJobService::class.java))
                        .setPeriodic(15 * 60_000L)
                        .setPersisted(true)
                        .build()
                )
            }
        }
    }

    /**
     * Starts the recording service hidden (no pill), marked auto-started so it stops itself
     * on unplug. Returns false when Android refuses the background FGS start, in which case
     * a tap-to-record notification is posted.
     */
    fun startRecording(ctx: Context): Boolean {
        if (OverlayService.running) return true
        val intent = Intent(ctx, OverlayService::class.java).setAction(OverlayService.ACTION_START_AUTO)
        return try {
            ctx.startForegroundService(intent)
            true
        } catch (e: Exception) {
            // ForegroundServiceStartNotAllowedException (API 31+) or similar: ask the user.
            notifyTapToRecord(ctx)
            false
        }
    }

    private fun notifyTapToRecord(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Charging recording", NotificationManager.IMPORTANCE_HIGH)
        )
        val start = PendingIntent.getForegroundService(
            ctx, 0,
            Intent(ctx, OverlayService::class.java).setAction(OverlayService.ACTION_START_AUTO),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(android.graphics.drawable.Icon.createWithBitmap(Style.thermometerBitmap(ctx)))
            .setContentTitle("Charging detected — not recording")
            .setContentText("Tap to start recording this charging session. " +
                "Allow unrestricted battery use for ehOverlay to make this automatic.")
            .setContentIntent(start)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(NOTIF_ID, n) }
    }
}

/** Fires when charging starts (persisted job, survives reboot and process death). */
class ChargingJobService : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        runCatching {
            if (Settings(this).autoStartCharging && !AutoStart.isSuppressed(this)) {
                AutoStart.startRecording(this)
            }
        }
        // Not re-armed here: re-scheduling while still charging would fire again at once.
        // The service re-arms on unplug; the periodic rearm job covers the other paths.
        return false
    }

    override fun onStopJob(params: JobParameters?): Boolean = false
}

/** Periodic safety net: re-arm the charging job, clear suppression on unplug, catch misses. */
class RearmJobService : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        runCatching {
        if (Settings(this).autoStartCharging) {
            val plugged = AutoStart.isPlugged(this)
            if (!plugged) AutoStart.setSuppressed(this, false)
            AutoStart.sync(this)
            if (plugged && !OverlayService.running && !AutoStart.isSuppressed(this)) {
                AutoStart.startRecording(this)
            }
        }
        }
        return false
    }

    override fun onStopJob(params: JobParameters?): Boolean = false
}

/** Re-arms the jobs after reboot and starts recording if booted while plugged in. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        runCatching {
            if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
            if (!Settings(context).autoStartCharging) return
            AutoStart.setSuppressed(context, false)
            AutoStart.sync(context)
            if (AutoStart.isPlugged(context)) AutoStart.startRecording(context)
        }
    }
}
