package app.tally.scratch

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.concurrent.TimeUnit

object Alerts {
    private const val CHANNEL = "daily"
    private const val WORK = "daily-check"

    fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Daily prize updates", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "Games that lost their last top prize, new games, and changes to games you watch"
                }
            )
        }
    }

    /** Runs the daily check around the chosen hour. */
    fun schedule(ctx: Context) {
        val repo = Repo(ctx)
        val wm = WorkManager.getInstance(ctx)
        if (!repo.alertsOn) { wm.cancelUniqueWork(WORK); return }
        val now = Calendar.getInstance()
        val next = (now.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, repo.alertHour); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0)
            if (!after(now)) add(Calendar.DAY_OF_MONTH, 1)
        }
        val req = PeriodicWorkRequestBuilder<DailyCheck>(24, TimeUnit.HOURS)
            .setInitialDelay(next.timeInMillis - now.timeInMillis, TimeUnit.MILLISECONDS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        wm.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, req)
    }

    /** Runs one check right away (the "Check now" button). */
    fun checkNow(ctx: Context) {
        WorkManager.getInstance(ctx).enqueueUniqueWork(
            "check-now", ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<DailyCheck>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
        )
    }

    fun canNotify(ctx: Context) = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun notify(ctx: Context, title: String, text: String, id: Int = 1) {
        if (!canNotify(ctx)) return
        ensureChannel(ctx)
        val open = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setColor(0xFF7CF3B0.toInt())
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try { NotificationManagerCompat.from(ctx).notify(id, n) } catch (_: SecurityException) {}
    }

    fun describe(c: Changes): Pair<String, String> {
        val parts = mutableListOf<String>()
        if (c.topGone.isNotEmpty()) parts += "Top prizes all claimed: " + c.topGone.joinToString(", ")
        if (c.watchedClaimed.isNotEmpty()) parts += "A top prize was claimed in " + c.watchedClaimed.joinToString(", ")
        if (c.newGames.isNotEmpty()) parts += "New: " + c.newGames.joinToString(", ")
        val title = when {
            c.topGone.size == 1 -> "1 game just lost its last top prize"
            c.topGone.size > 1 -> "${c.topGone.size} games just lost their last top prize"
            c.watchedClaimed.isNotEmpty() -> "A game you watch had a top prize claimed"
            c.newGames.size == 1 -> "1 new scratch-off game"
            else -> "${c.newGames.size} new scratch-off games"
        }
        return title to parts.joinToString("\n")
    }
}

class DailyCheck(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val repo = Repo(applicationContext)
        try {
            val snap = repo.fetch()
            val changes = repo.diffAndRemember(snap)
            if (repo.alertsOn) {
                if (changes != null && !changes.isEmpty) {
                    val (title, text) = Alerts.describe(changes)
                    Alerts.notify(applicationContext, title, text)
                } else if (repo.dailySummary) {
                    val live = snap.games.filter { !it.topGone && !it.notStarted }
                    val best = live.filter { it.returnNow != null }.maxByOrNull { it.returnNow!! }
                    val text = buildString {
                        append("No game lost its last top prize since the last check. ")
                        append("${live.size} games still have top prizes left.")
                        if (best != null) append(" Best estimated value: ${best.name} (${Fmt.money(best.price)}).")
                    }
                    Alerts.notify(applicationContext, "Your daily scratch-off check", text)
                }
            }
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }
}
