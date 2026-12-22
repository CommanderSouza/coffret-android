package local.coffret.android

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.os.PersistableBundle

/** Copies a value, marked as sensitive so Android does not show it, and clears it after 30 seconds. */
object Clip {
    private const val JOB = 1
    private const val LABEL = "Coffret"
    private const val AFTER_MS = 30_000L

    fun copy(context: Context, value: String) {
        val clip = ClipData.newPlainText(LABEL, value)
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        // A job still runs when Android has put Coffret to sleep in the background
        context.getSystemService(JobScheduler::class.java).schedule(
            JobInfo.Builder(JOB, ComponentName(context, Clear::class.java)).setMinimumLatency(AFTER_MS).setOverrideDeadline(AFTER_MS + 5_000).build(),
        )
    }

    class Clear : JobService() {
        override fun onStartJob(params: JobParameters): Boolean {
            val clipboard = getSystemService(ClipboardManager::class.java)
            // Android tells what is on the clipboard only to the app in front. Elsewhere, clear it to be sure.
            val now = clipboard.primaryClipDescription
            if (now == null || now.label == LABEL) clipboard.clearPrimaryClip()
            return false
        }

        override fun onStopJob(params: JobParameters) = true
    }
}
