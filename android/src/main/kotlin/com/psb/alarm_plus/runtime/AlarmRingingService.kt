package com.psb.alarm_plus.runtime

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.edit
import coil.ImageLoader
import coil.request.ErrorResult
import coil.request.ImageRequest
import kotlinx.coroutines.runBlocking
import com.psb.alarm_plus.R
import com.psb.alarm_plus.core.AlarmConstants
import com.psb.alarm_plus.core.AlarmEventDispatcher
import com.psb.alarm_plus.core.AlarmIds
import com.psb.alarm_plus.core.AlarmLog
import com.psb.alarm_plus.core.AlarmScheduler
import com.psb.alarm_plus.core.notificationSettings
import com.psb.alarm_plus.core.ringDurationMs
import com.psb.alarm_plus.data.AlarmRepository
import com.psb.alarm_plus.core.AlarmJson
import com.psb.alarm_plus.data.AlarmEntity
import io.flutter.FlutterInjector
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class AlarmRingingService : Service() {
    private lateinit var repository: AlarmRepository
    private lateinit var scheduler: AlarmScheduler
    private lateinit var notificationManager: NotificationManager
    private lateinit var audioManager: AudioManager
    private val flutterLoader = FlutterInjector.instance().flutterLoader()

    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val imageExecutor: ExecutorService = Executors.newCachedThreadPool()
    private var mediaPlayer: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var activeAlarmId: String? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private var volumeEnforcementRunnable: Runnable? = null
    private var originalSystemVolume: Int = -1
    private var targetVolume: Float = 1.0f

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        repository = AlarmRepository.getInstance(applicationContext)
        scheduler = AlarmScheduler(applicationContext)
        notificationManager =
            getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        flutterLoader.startInitialization(applicationContext)
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            stopSelf(startId)
            return START_STICKY
        }
        val action = intent.action
        val alarmId = intent.getStringExtra(AlarmConstants.EXTRA_ALARM_ID)
        if (action != null) {
            ensureForeground(alarmId, null)
        }
        runLocked(action, alarmId) { handle(action, intent, alarmId, startId) }
        return START_STICKY
    }

    private fun runLocked(action: String?, alarmId: String?, block: () -> Unit) {
        executor.execute {
            try {
                synchronized(AlarmScheduler.LOCK) { block() }
            } catch (error: Throwable) {
                AlarmLog.e("service", "Error handling action=$action", error)
                emitError(
                    id = alarmId,
                    code = AlarmConstants.ERROR_TRIGGER_FAILED,
                    message = error.message ?: "Unknown error"
                )
            }
        }
    }

    private fun handle(action: String?, intent: Intent, alarmId: String?, startId: Int) {
        when (action) {
            AlarmConstants.ACTION_TRIGGER -> onTrigger(intent, startId)
            AlarmConstants.ACTION_STOP -> onStopAction(alarmId, startId)
            AlarmConstants.ACTION_SNOOZE -> onSnoozeAction(
                alarmId = alarmId,
                minutes = intent.getIntExtra(
                    AlarmConstants.EXTRA_SNOOZE_MINUTES,
                    AlarmConstants.DEFAULT_SNOOZE_MINUTES
                ),
                startId = startId
            )

            else -> AlarmLog.w("service", "Unknown action=$action")
        }
    }

    private fun onTrigger(intent: Intent, startId: Int) {
        val alarmId = intent.getStringExtra(AlarmConstants.EXTRA_ALARM_ID) ?: return
        val alarm = repository.getById(alarmId)
        if (alarm == null) {
            AlarmLog.w("trigger", "Alarm not found id=$alarmId")
            emitError(
                id = alarmId,
                code = AlarmConstants.ERROR_ALARM_NOT_FOUND,
                message = "Alarm record missing at trigger time"
            )
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
            return
        }

        val now = System.currentTimeMillis()
        val driftMs = now - intent.getLongExtra(
            AlarmConstants.EXTRA_SCHEDULED_UTC_MS,
            alarm.scheduledTimeUtcMs
        )
        val retryCount = intent.getIntExtra(
            AlarmConstants.EXTRA_RETRY_COUNT,
            alarm.retryCount
        )

        val replacedAlarmId = activeAlarmId?.takeIf { it != alarm.id && mediaPlayer != null }
        replacedAlarmId?.let { id -> bookSafely(alarm) { finishUnanswered(id) } }

        repository.markTriggered(
            id = alarm.id,
            actualTriggeredAtMs = now,
            driftMs = driftMs,
            retryCount = retryCount,
            nextRetryAtMs = null,
            platformMeta = AlarmJson.withAlarmSettings(
                alarm.platformMetaJson,
                mapOf("source" to "receiver")
            )
        )
        setLaunchAlarmId(alarm.id)
        // Survives the process being killed while the alarm rings.
        bookSafely(alarm) { scheduler.bookNextRing(alarm.copy(lastTriggeredAtMs = now)) }

        try {
            ensureForeground(alarm.id, alarm)
            startAlarmAudio(alarm)
            activeAlarmId = alarm.id
            limitRinging(alarm, startId)
            val updated = repository.getById(alarm.id) ?: alarm
            AlarmEventDispatcher.emit(
                event(
                    type = AlarmConstants.EVENT_TYPE_TRIGGERED,
                    id = updated.id,
                    alarm = repository.toPlatformMap(updated),
                    meta = mapOf("driftMs" to driftMs)
                )
            )
            AlarmLog.i("trigger", "Triggered id=${alarm.id} driftMs=$driftMs")
            showImagesWhenLoaded(alarm)
        } catch (error: Throwable) {
            AlarmLog.e("trigger", "Audio start failed id=${alarm.id}", error)
            stopPlayback()
            activeAlarmId = alarm.id
            scheduleRetry(alarm.id, retryCount, error)
        }
    }

    private fun limitRinging(alarm: AlarmEntity, startId: Int) {
        val ringDurationMs = alarm.ringDurationMs() ?: return
        val player = mediaPlayer
        mainHandler.postDelayed({
            runLocked("auto_snooze", alarm.id) {
                if (mediaPlayer !== player) return@runLocked
                if (!scheduler.canScheduleExactAlarms()) {
                    AlarmLog.w("service", "Rings on, exact alarms are off id=${alarm.id}")
                    return@runLocked
                }
                finishUnanswered(alarm.id)
                stopRinging(startId)
            }
        }, ringDurationMs)
    }

    private fun finishUnanswered(id: String) {
        val alarm = repository.getById(id)
        val hasRingDuration = alarm?.ringDurationMs() != null
        if (hasRingDuration &&
            alarm?.status == AlarmConstants.STATUS_TRIGGERED &&
            scheduler.canScheduleExactAlarms()
        ) {
            snooze(alarm, AlarmConstants.DEFAULT_SNOOZE_MINUTES)
        } else {
            markStopped(id, isMissed = hasRingDuration)
        }
    }

    private fun stopRinging(startId: Int) {
        stopPlayback()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    private fun onStopAction(alarmId: String?, startId: Int) {
        (alarmId ?: activeAlarmId)?.let { markStopped(it) }
        stopRinging(startId)
    }

    private fun markStopped(id: String, isMissed: Boolean = false) {
        val alarm = repository.getById(id)
        // The app may have scheduled or canceled the same id again while it was ringing.
        val hasRung = alarm?.status in RUNG_STATUSES
        if (hasRung) {
            scheduler.cancel(id)
            if (isMissed) repository.markMissed(id) else repository.markStopped(id)
        }
        val stopped = repository.getById(id)
        if (hasRung && stopped != null) {
            bookSafely(stopped) { scheduler.moveToNextOccurrence(stopped, repository) }
        }
        clearLaunchAlarmId(id)
        AlarmEventDispatcher.emit(
            event(
                type = AlarmConstants.EVENT_TYPE_STOPPED,
                id = id,
                alarm = stopped?.let(repository::toPlatformMap)
            )
        )
        AlarmLog.i("service", "Stopped id=$id")
    }

    private fun bookSafely(alarm: AlarmEntity, book: () -> Unit) {
        try {
            book()
        } catch (error: Throwable) {
            AlarmLog.e("service", "Next occurrence not scheduled id=${alarm.id}", error)
            emitError(
                id = alarm.id,
                code = AlarmConstants.ERROR_SCHEDULE_FAILED,
                message = error.message ?: "Unknown error"
            )
        }
    }

    private fun onSnoozeAction(alarmId: String?, minutes: Int, startId: Int) {
        val id = alarmId ?: activeAlarmId
        val existing = id?.let(repository::getById)
        if (existing != null) {
            snooze(existing, minutes)
        } else if (id != null) {
            emitError(
                id = id,
                code = AlarmConstants.ERROR_ALARM_NOT_FOUND,
                message = "Cannot snooze missing alarm"
            )
        }
        stopRinging(startId)
    }

    private fun snooze(existing: AlarmEntity, minutes: Int) {
        val id = existing.id
        val nextTimeMs = System.currentTimeMillis() + minutes.coerceAtLeast(1) * 60_000L
        val snoozed = scheduler.snoozeUntil(nextTimeMs, existing, repository, minutes)
        scheduler.schedule(snoozed)
        clearLaunchAlarmId(id)
        AlarmEventDispatcher.emit(
            event(
                type = AlarmConstants.EVENT_TYPE_SNOOZED,
                id = id,
                alarm = repository.toPlatformMap(snoozed),
                meta = mapOf("minutes" to minutes)
            )
        )
        AlarmLog.i("service", "Snoozed id=$id minutes=$minutes")
    }

    private fun scheduleRetry(alarmId: String, currentRetryCount: Int, cause: Throwable) {
        val nextRetryCount = currentRetryCount + 1
        if (nextRetryCount > AlarmConstants.MAX_RETRY_COUNT) {
            repository.markError(alarmId, retryCount = nextRetryCount, nextRetryAtMs = null)
            emitError(
                id = alarmId,
                code = AlarmConstants.ERROR_TRIGGER_FAILED,
                message = "Retry exhausted: ${cause.message}"
            )
            return
        }

        val delayMs = AlarmConstants.RETRY_DELAYS_MS.getOrElse(nextRetryCount - 1) { 60_000L }
        val nextAtMs = System.currentTimeMillis() + delayMs
        val existing = repository.getById(alarmId)
        if (existing == null) {
            emitError(
                id = alarmId,
                code = AlarmConstants.ERROR_ALARM_NOT_FOUND,
                message = "Retry failed because alarm record disappeared"
            )
            return
        }
        val retryRecord = repository.upsertScheduled(
            id = existing.id,
            scheduledTimeUtcMs = nextAtMs,
            scheduledTimeLocalIso = AlarmRepository.localIsoFromUtcMillis(nextAtMs),
            payloadJson = existing.payloadJson,
            status = AlarmConstants.STATUS_SCHEDULED,
            retryCount = nextRetryCount,
            nextRetryAtMs = nextAtMs,
            platformMeta = AlarmJson.withAlarmSettings(
                existing.platformMetaJson,
                mapOf(
                    "retryReason" to (cause.message ?: "trigger_failure"),
                    "retryCount" to nextRetryCount
                )
            )
        )
        scheduler.schedule(retryRecord)
        repository.markError(alarmId, retryCount = nextRetryCount, nextRetryAtMs = nextAtMs)
        emitError(
            id = alarmId,
            code = AlarmConstants.ERROR_TRIGGER_FAILED,
            message = "Retry scheduled in ${delayMs}ms"
        )
        AlarmLog.w("trigger", "Retry scheduled id=$alarmId retryCount=$nextRetryCount")
    }

    private fun startAlarmAudio(alarm: AlarmEntity) {
        stopPlayback()
        acquireWakeLock(alarm.ringDurationMs() ?: 0)

        val settings = alarm.notificationSettings()
        val soundAsset = settings?.get("soundAsset") as? String
        
        @Suppress("UNCHECKED_CAST")
        val volumeSettings = settings?.get("volumeSettings") as? Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        val vibrationSettings = settings?.get("vibrationSettings") as? Map<String, Any?>

        val defaultUri =
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)

        val player = MediaPlayer()
        mediaPlayer = player
        player.apply {
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            isLooping = true

            var sourceSet = false
            if (!soundAsset.isNullOrEmpty()) {
                try {
                    val assetKey = flutterLoader.getLookupKeyForAsset(soundAsset)
                    applicationContext.assets.openFd(assetKey).use { fd ->
                        setDataSource(fd.fileDescriptor, fd.startOffset, fd.length)
                    }
                    sourceSet = true
                } catch (e: Exception) {
                    AlarmLog.e("service", "Failed to load custom sound, falling back to default", e)
                }
            }

            if (!sourceSet) {
                setDataSource(applicationContext, defaultUri)
            }

            prepare()
        }

        applyVolumeSettings(volumeSettings)
        applyVibrationSettings(vibrationSettings)
        
        player.start()
    }

    private fun applyVolumeSettings(settings: Map<String, Any?>?) {
        val player = mediaPlayer ?: return
        
        val vol = (settings?.get("volume") as? Number)?.toFloat()
        val fadeDurationMs = (settings?.get("fadeDurationMs") as? Number)?.toLong()
        @Suppress("UNCHECKED_CAST")
        val fadeSteps = settings?.get("fadeSteps") as? List<Map<String, Any?>>
        val volumeEnforced = settings?.get("volumeEnforced") as? Boolean ?: false

        targetVolume = vol ?: 1.0f

        if (vol != null) {
            originalSystemVolume = audioManager.getStreamVolume(AudioManager.STREAM_ALARM)
            val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            val targetSystemVol = (vol * maxVol).toInt()
            audioManager.setStreamVolume(AudioManager.STREAM_ALARM, targetSystemVol, 0)
        }

        if (fadeSteps != null && fadeSteps.isNotEmpty()) {
            player.setVolume(0f, 0f)
            fadeSteps.sortedBy { (it["atMs"] as? Number)?.toLong() ?: 0L }.forEach { step ->
                val stepVol = (step["volume"] as? Number)?.toFloat() ?: 1.0f
                val atMs = (step["atMs"] as? Number)?.toLong() ?: 0L
                mainHandler.postDelayed({
                    mediaPlayer?.setVolume(stepVol, stepVol)
                }, atMs)
            }
        } else if (fadeDurationMs != null && fadeDurationMs > 0) {
            player.setVolume(0f, 0f)
            val startTime = System.currentTimeMillis()
            val fadeRunnable = object : Runnable {
                override fun run() {
                    val currentMillis = System.currentTimeMillis() - startTime
                    if (currentMillis < fadeDurationMs) {
                        val currentVol = (currentMillis.toFloat() / fadeDurationMs) * targetVolume
                        mediaPlayer?.setVolume(currentVol, currentVol)
                        mainHandler.postDelayed(this, 50)
                    } else {
                        mediaPlayer?.setVolume(targetVolume, targetVolume)
                    }
                }
            }
            mainHandler.post(fadeRunnable)
        } else {
            player.setVolume(targetVolume, targetVolume)
        }

        if (volumeEnforced) {
            val enforceRunnable = object : Runnable {
                override fun run() {
                    val currentVol = audioManager.getStreamVolume(AudioManager.STREAM_ALARM)
                    val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM)
                    val targetSystemVol = (targetVolume * maxVol).toInt()
                    if (currentVol != targetSystemVol) {
                        audioManager.setStreamVolume(AudioManager.STREAM_ALARM, targetSystemVol, 0)
                    }
                    mainHandler.postDelayed(this, 1000)
                }
            }
            volumeEnforcementRunnable = enforceRunnable
            mainHandler.post(enforceRunnable)
        }
    }

    private fun applyVibrationSettings(settings: Map<String, Any?>?) {
        val enabled = settings?.get("enabled") as? Boolean ?: true
        if (!enabled) return

        val preset = settings?.get("preset") as? String ?: "medium"
        val continuous = settings?.get("continuous") as? Boolean ?: true
        @Suppress("UNCHECKED_CAST")
        val customPattern = settings?.get("customPattern") as? List<Number>

        val v = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vibratorManager = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
            vibratorManager.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(VIBRATOR_SERVICE) as Vibrator
        }
        vibrator = v

        val pattern = when (preset) {
            "custom" -> {
                if (customPattern != null && customPattern.isNotEmpty()) {
                    customPattern.map { it.toLong() }.toLongArray()
                } else {
                    longArrayOf(0, 500, 500, 500) // fallback to medium
                }
            }
            "strong" -> longArrayOf(0, 1000, 200, 1000)
            "light" -> longArrayOf(0, 200, 500, 200)
            "heartbeat" -> longArrayOf(0, 100, 100, 100, 500, 100, 100, 100)
            else -> longArrayOf(0, 500, 500, 500) // medium
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val effect = VibrationEffect.createWaveform(pattern, if (continuous) 0 else -1)
            v.vibrate(effect)
        } else {
            @Suppress("DEPRECATION")
            v.vibrate(pattern, if (continuous) 0 else -1)
        }
    }

    private fun stopPlayback() {
        mainHandler.removeCallbacksAndMessages(null)
        volumeEnforcementRunnable = null
        
        if (originalSystemVolume != -1) {
            audioManager.setStreamVolume(AudioManager.STREAM_ALARM, originalSystemVolume, 0)
            originalSystemVolume = -1
        }

        try {
            mediaPlayer?.stop()
        } catch (_: Throwable) {
        }
        try {
            mediaPlayer?.release()
        } catch (_: Throwable) {
        }
        mediaPlayer = null

        try {
            vibrator?.cancel()
        } catch (_: Throwable) {
        }
        vibrator = null

        activeAlarmId = null
        releaseWakeLock()
    }

    private fun acquireWakeLock(ringDurationMs: Long) {
        if (wakeLock?.isHeld == true) {
            return
        }
        val powerManager = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock =
            powerManager.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                AlarmConstants.SERVICE_WAKELOCK_TAG
            ).apply {
                setReferenceCounted(false)
                acquire(ringDurationMs + AlarmConstants.SERVICE_WAKELOCK_TIMEOUT_MS)
            }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (_: Throwable) {
        }
        wakeLock = null
    }

    private fun ensureForeground(
        alarmId: String?,
        alarm: AlarmEntity?
    ) {
        val notification = buildRingingNotification(alarmId, alarm)
        ServiceCompat.startForeground(
            this,
            AlarmConstants.RINGING_NOTIFICATION_ID,
            notification,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            } else {
                0
            }
        )
    }

    private fun showImagesWhenLoaded(alarm: AlarmEntity) {
        val settings = alarm.notificationSettings() ?: return
        val largeIconSource = imageSource(settings, "largeIcon")
        val bigPictureSource = imageSource(settings, "bigPicture")
        if (largeIconSource == null && bigPictureSource == null) return

        imageExecutor.execute {
            try {
                val largeIcon = largeIconSource?.let(::loadImage)
                val bigPicture = if (bigPictureSource == largeIconSource) {
                    largeIcon
                } else {
                    bigPictureSource?.let(::loadImage)
                }
                if (largeIcon == null && bigPicture == null) return@execute
                executor.execute { showImages(alarm, largeIcon, bigPicture) }
            } catch (e: Exception) {
                AlarmLog.e("service", "Failed to show notification images", e)
            }
        }
    }

    private fun showImages(alarm: AlarmEntity, largeIcon: Bitmap?, bigPicture: Bitmap?) {
        if (activeAlarmId != alarm.id) return
        try {
            notificationManager.notify(
                AlarmConstants.RINGING_NOTIFICATION_ID,
                buildRingingNotification(alarm.id, alarm, largeIcon, bigPicture)
            )
        } catch (e: Exception) {
            AlarmLog.e("service", "Failed to show notification images", e)
        }
    }

    private fun imageSource(settings: Map<String, Any?>, name: String): ImageSource? {
        val asset = settings["${name}Asset"] as? String
        if (!asset.isNullOrEmpty()) return ImageSource.Asset(asset)
        val url = settings["${name}Url"] as? String
        return if (url.isNullOrEmpty()) null else ImageSource.Url(url)
    }

    private fun loadImage(source: ImageSource): Bitmap? = try {
        when (source) {
            is ImageSource.Asset ->
                applicationContext.assets
                    .open(flutterLoader.getLookupKeyForAsset(source.path))
                    .use(BitmapFactory::decodeStream)

            is ImageSource.Url -> {
                val request = ImageRequest.Builder(applicationContext).data(source.url).build()
                val imageLoader = ImageLoader.Builder(applicationContext).build()
                val result = runBlocking { imageLoader.execute(request) }
                if (result is ErrorResult) throw result.throwable
                (result.drawable as? BitmapDrawable)?.bitmap
            }
        }
    } catch (e: Throwable) {
        AlarmLog.e("service", "Failed to load notification image $source", e)
        null
    }

    private fun buildRingingNotification(
        alarmId: String?,
        alarm: AlarmEntity?,
        largeIcon: Bitmap? = null,
        bigPicture: Bitmap? = null
    ): Notification {
        val settings = alarm?.notificationSettings()
        val title =
            settings?.get("title") as? String ?: getString(R.string.alarm_plus_notification_title)
        val body =
            settings?.get("body") as? String ?: getString(R.string.alarm_plus_notification_body)
        val stopText =
            settings?.get("stopButtonText") as? String ?: getString(R.string.alarm_plus_action_stop)
        val snoozeText = settings?.get("snoozeButtonText") as? String
            ?: getString(R.string.alarm_plus_action_snooze)
        val smallIconName = settings?.get("icon") as? String

        var smallIconRes = android.R.drawable.ic_lock_idle_alarm
        if (!smallIconName.isNullOrEmpty()) {
            val resId = resources.getIdentifier(smallIconName, "drawable", packageName)
            if (resId != 0) smallIconRes = resId
        }

        val launchIntent =
            (packageManager.getLaunchIntentForPackage(packageName) ?: Intent()).apply {
                action = AlarmConstants.ACTION_LAUNCH_FROM_NOTIFICATION
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra(AlarmConstants.EXTRA_ALARM_ID, alarmId)
                putExtra(
                    AlarmConstants.EXTRA_ACTION_ID,
                    AlarmConstants.ACTION_LAUNCH_FROM_NOTIFICATION
                )
                putExtra(
                    AlarmConstants.EXTRA_NOTIFICATION_RESPONSE_TYPE,
                    AlarmConstants.NOTIFICATION_RESPONSE_SELECTED_NOTIFICATION
                )
            }
        val launchPendingIntent =
            PendingIntent.getActivity(
                this,
                alarmId?.let { AlarmIds.requestCodeFor(it) } ?: 90111,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

        val stopIntent = Intent(this, AlarmActionReceiver::class.java).apply {
            action = AlarmConstants.ACTION_STOP
            putExtra(AlarmConstants.EXTRA_ALARM_ID, alarmId)
            putExtra(AlarmConstants.EXTRA_ACTION_ID, AlarmConstants.ACTION_STOP)
            putExtra(
                AlarmConstants.EXTRA_NOTIFICATION_RESPONSE_TYPE,
                AlarmConstants.NOTIFICATION_RESPONSE_SELECTED_ACTION
            )
        }
        val snoozeIntent = Intent(this, AlarmActionReceiver::class.java).apply {
            action = AlarmConstants.ACTION_SNOOZE
            putExtra(AlarmConstants.EXTRA_ALARM_ID, alarmId)
            putExtra(AlarmConstants.EXTRA_SNOOZE_MINUTES, AlarmConstants.DEFAULT_SNOOZE_MINUTES)
            putExtra(AlarmConstants.EXTRA_ACTION_ID, AlarmConstants.ACTION_SNOOZE)
            putExtra(
                AlarmConstants.EXTRA_NOTIFICATION_RESPONSE_TYPE,
                AlarmConstants.NOTIFICATION_RESPONSE_SELECTED_ACTION
            )
        }
        val stopPendingIntent =
            PendingIntent.getBroadcast(
                this,
                90211,
                stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        val snoozePendingIntent =
            PendingIntent.getBroadcast(
                this,
                90212,
                snoozeIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

        val builder = NotificationCompat.Builder(this, AlarmConstants.NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(smallIconRes)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setContentIntent(launchPendingIntent)
            .setFullScreenIntent(launchPendingIntent, true)
            .addAction(
                android.R.drawable.ic_media_pause,
                stopText,
                stopPendingIntent
            )
            .addAction(
                android.R.drawable.ic_media_next,
                snoozeText,
                snoozePendingIntent
            )

        largeIcon?.let(builder::setLargeIcon)
        bigPicture?.let {
            builder.setStyle(NotificationCompat.BigPictureStyle().bigPicture(it))
        }
        builder.setOnlyAlertOnce(largeIcon != null || bigPicture != null)

        return builder.build()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return
        }
        val channel = NotificationChannel(
            AlarmConstants.NOTIFICATION_CHANNEL_ID,
            AlarmConstants.NOTIFICATION_CHANNEL_NAME,
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = AlarmConstants.NOTIFICATION_CHANNEL_DESC
            lockscreenVisibility = NotificationCompat.VISIBILITY_PUBLIC
            setBypassDnd(true)
            setSound(null, null)
            enableVibration(true)
        }
        notificationManager.createNotificationChannel(channel)
    }

    private fun setLaunchAlarmId(id: String) {
        val prefs = getSharedPreferences(AlarmConstants.PREFS_NAME, MODE_PRIVATE)
        prefs.edit {
            putString(AlarmConstants.PREF_LAST_LAUNCH_ALARM_ID, id)
                .putBoolean(AlarmConstants.PREF_LAUNCH_CONSUMED, false)
        }
    }

    private fun clearLaunchAlarmId(id: String) {
        val prefs = getSharedPreferences(AlarmConstants.PREFS_NAME, MODE_PRIVATE)
        if (prefs.getString(AlarmConstants.PREF_LAST_LAUNCH_ALARM_ID, null) != id) return
        prefs.edit {
            remove(AlarmConstants.PREF_LAST_LAUNCH_ALARM_ID)
                .putBoolean(AlarmConstants.PREF_LAUNCH_CONSUMED, true)
        }
    }

    private fun emitError(id: String?, code: String, message: String) {
        AlarmEventDispatcher.emit(
            event(
                type = AlarmConstants.EVENT_TYPE_ERROR,
                id = id,
                alarm = id?.let { repository.getById(it) }?.let { repository.toPlatformMap(it) },
                errorCode = code,
                errorMessage = message
            )
        )
    }

    private fun event(
        type: String,
        id: String?,
        alarm: Map<String, Any?>? = null,
        errorCode: String? = null,
        errorMessage: String? = null,
        meta: Map<String, Any?> = emptyMap()
    ): Map<String, Any?> {
        return mapOf(
            "type" to type,
            "atMs" to System.currentTimeMillis(),
            "id" to id,
            "alarm" to alarm,
            "errorCode" to errorCode,
            "errorMessage" to errorMessage,
            "meta" to meta
        )
    }

    override fun onDestroy() {
        isRunning = false
        stopPlayback()
        executor.shutdownNow()
        imageExecutor.shutdownNow()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        @Volatile
        internal var isRunning = false
            private set

        private val RUNG_STATUSES = setOf(
            AlarmConstants.STATUS_TRIGGERED,
            AlarmConstants.STATUS_SNOOZED,
            AlarmConstants.STATUS_ERROR
        )
    }

    private sealed interface ImageSource {
        data class Asset(val path: String) : ImageSource
        data class Url(val url: String) : ImageSource
    }
}
