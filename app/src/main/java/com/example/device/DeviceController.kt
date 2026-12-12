package com.example.device

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.Settings
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val TAG = "DeviceController"

data class DeviceStatus(
    val batteryPercent: Int = 0,
    val isCharging: Boolean = false,
    val networkType: String = "Нет сети",
    val freeStorageGb: Double = 0.0,
    val totalStorageGb: Double = 0.0,
    val mediaVolumePercent: Int = 0,
    val ringVolumePercent: Int = 0,
    val torchOn: Boolean = false,
    val hasFlashlight: Boolean = false
)

data class InstalledAppInfo(
    val label: String,
    val packageName: String
)

data class ActionResult(
    val success: Boolean,
    val summary: String,
    val details: Map<String, String> = emptyMap()
)

class DeviceController(context: Context) {
    private val appContext = context.applicationContext
    private val cameraManager = appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val clipboardManager = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    private val connectivityManager = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val packageManager: PackageManager = appContext.packageManager

    private val _torchEnabled = MutableStateFlow(false)
    val torchEnabled: StateFlow<Boolean> = _torchEnabled.asStateFlow()

    private val _status = MutableStateFlow(DeviceStatus())
    val status: StateFlow<DeviceStatus> = _status.asStateFlow()

    private var torchCameraId: String? = null

    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (cameraId == torchCameraId || torchCameraId == null) {
                _torchEnabled.value = enabled
                refreshStatus()
            }
        }
    }

    init {
        torchCameraId = findFlashCameraId()
        try {
            cameraManager?.registerTorchCallback(torchCallback, Handler(Looper.getMainLooper()))
        } catch (e: Exception) {
            Log.w(TAG, "Unable to register torch callback", e)
        }
        refreshStatus()
    }

    private fun findFlashCameraId(): String? {
        return try {
            cameraManager?.cameraIdList?.firstOrNull { id ->
                val chars = cameraManager.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                hasFlash && facing == CameraCharacteristics.LENS_FACING_BACK
            } ?: cameraManager?.cameraIdList?.firstOrNull { id ->
                cameraManager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to query camera flash", e)
            null
        }
    }

    fun refreshStatus(): DeviceStatus {
        val batteryIntent = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val batteryPct = if (level >= 0 && scale > 0) ((level * 100f) / scale).toInt() else 0
        val statusCode = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = statusCode == BatteryManager.BATTERY_STATUS_CHARGING ||
            statusCode == BatteryManager.BATTERY_STATUS_FULL

        val networkLabel = detectNetworkLabel()

        val stat = StatFs(Environment.getDataDirectory().path)
        val freeBytes = stat.availableBytes
        val totalBytes = stat.totalBytes
        val freeGb = (freeBytes / (1024.0 * 1024.0 * 1024.0))
        val totalGb = (totalBytes / (1024.0 * 1024.0 * 1024.0))

        val mediaPct = streamPercent(AudioManager.STREAM_MUSIC)
        val ringPct = streamPercent(AudioManager.STREAM_RING)

        val current = DeviceStatus(
            batteryPercent = batteryPct,
            isCharging = isCharging,
            networkType = networkLabel,
            freeStorageGb = (freeGb * 10).toInt() / 10.0,
            totalStorageGb = (totalGb * 10).toInt() / 10.0,
            mediaVolumePercent = mediaPct,
            ringVolumePercent = ringPct,
            torchOn = _torchEnabled.value,
            hasFlashlight = torchCameraId != null
        )
        _status.value = current
        return current
    }

    private fun detectNetworkLabel(): String {
        val cm = connectivityManager ?: return "Неизвестно"
        val network = cm.activeNetwork ?: return "Офлайн"
        val caps = cm.getNetworkCapabilities(network) ?: return "Офлайн"
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Мобильная сеть"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            else -> "Подключено"
        }
    }

    private fun streamPercent(stream: Int): Int {
        val am = audioManager ?: return 0
        val max = am.getStreamMaxVolume(stream).coerceAtLeast(1)
        val cur = am.getStreamVolume(stream)
        return ((cur * 100f) / max).toInt()
    }

    fun getDeviceStatusAction(): ActionResult {
        val s = refreshStatus()
        val chargeText = if (s.isCharging) "заряжается" else "от батареи"
        val torchText = if (s.torchOn) "включен" else "выключен"
        return ActionResult(
            success = true,
            summary = "Батарея ${s.batteryPercent}% ($chargeText), ${s.networkType}, свободно ${s.freeStorageGb} ГБ, медиа ${s.mediaVolumePercent}%, фонарик $torchText",
            details = mapOf(
                "batteryPercent" to s.batteryPercent.toString(),
                "isCharging" to s.isCharging.toString(),
                "network" to s.networkType,
                "freeStorageGb" to s.freeStorageGb.toString(),
                "totalStorageGb" to s.totalStorageGb.toString(),
                "mediaVolumePercent" to s.mediaVolumePercent.toString(),
                "ringVolumePercent" to s.ringVolumePercent.toString(),
                "torchOn" to s.torchOn.toString(),
                "hasFlashlight" to s.hasFlashlight.toString()
            )
        )
    }

    fun setFlashlight(enabled: Boolean): ActionResult {
        val camId = torchCameraId
        if (camId == null || cameraManager == null) {
            return ActionResult(
                success = false,
                summary = "На этом устройстве или эмуляторе не найдена вспышка-фонарик."
            )
        }
        return try {
            cameraManager.setTorchMode(camId, enabled)
            _torchEnabled.value = enabled
            refreshStatus()
            ActionResult(
                success = true,
                summary = if (enabled) "Фонарик включён." else "Фонарик выключен.",
                details = mapOf("torchOn" to enabled.toString())
            )
        } catch (e: Exception) {
            Log.e(TAG, "Torch error", e)
            ActionResult(
                success = false,
                summary = "Не удалось переключить фонарик: ${e.localizedMessage ?: "ошибка камеры"}"
            )
        }
    }

    fun setVolume(streamName: String, percent: Int): ActionResult {
        val am = audioManager ?: return ActionResult(false, "Аудиосервис недоступен.")
        val clampedPct = percent.coerceIn(0, 100)
        val (stream, label) = when (streamName.lowercase().trim()) {
            "ring", "звонок", "ringer" -> AudioManager.STREAM_RING to "звонка"
            "alarm", "будильник" -> AudioManager.STREAM_ALARM to "будильника"
            "notification", "уведомления" -> AudioManager.STREAM_NOTIFICATION to "уведомлений"
            else -> AudioManager.STREAM_MUSIC to "медиа"
        }
        return try {
            val max = am.getStreamMaxVolume(stream)
            val target = ((clampedPct / 100f) * max).toInt().coerceIn(0, max)
            am.setStreamVolume(stream, target, AudioManager.FLAG_SHOW_UI)
            refreshStatus()
            ActionResult(
                success = true,
                summary = "Громкость $label установлена на $clampedPct%.",
                details = mapOf("stream" to streamName, "percent" to clampedPct.toString())
            )
        } catch (e: SecurityException) {
            ActionResult(
                success = false,
                summary = "Система ограничила изменение громкости $label из-за режима «Не беспокоить»."
            )
        } catch (e: Exception) {
            ActionResult(
                success = false,
                summary = "Не удалось изменить громкость: ${e.localizedMessage ?: "ошибка"}"
            )
        }
    }

    fun vibrateDevice(pattern: String = "short"): ActionResult {
        return try {
            val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = appContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                appContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }

            if (vibrator == null || !vibrator.hasVibrator()) {
                return ActionResult(false, "Вибромотор недоступен на этом устройстве.")
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val effect = when (pattern.lowercase().trim()) {
                    "double", "двойная" -> VibrationEffect.createWaveform(longArrayOf(0, 160, 100, 180), -1)
                    "sos", "long", "длинная" -> VibrationEffect.createWaveform(
                        longArrayOf(0, 150, 90, 150, 90, 150, 200, 350, 90, 350, 90, 350),
                        -1
                    )
                    else -> VibrationEffect.createOneShot(200, VibrationEffect.DEFAULT_AMPLITUDE)
                }
                vibrator.vibrate(effect)
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(200L)
            }

            ActionResult(
                success = true,
                summary = "Выполнен вибросигнал ($pattern)."
            )
        } catch (e: Exception) {
            ActionResult(false, "Ошибка вибрации: ${e.localizedMessage ?: "неизвестно"}")
        }
    }

    fun copyToClipboard(text: String, label: String = "PhonePilot"): ActionResult {
        val cm = clipboardManager ?: return ActionResult(false, "Буфер обмена недоступен.")
        return try {
            cm.setPrimaryClip(ClipData.newPlainText(label.ifBlank { "PhonePilot" }, text))
            ActionResult(
                success = true,
                summary = "Текст скопирован в буфер обмена (${text.length} симв.).",
                details = mapOf("length" to text.length.toString())
            )
        } catch (e: Exception) {
            ActionResult(false, "Не удалось скопировать текст: ${e.localizedMessage ?: "ошибка"}")
        }
    }

    fun getLaunchableApps(): List<InstalledAppInfo> {
        return try {
            val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val resolveInfos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.queryIntentActivities(mainIntent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                packageManager.queryIntentActivities(mainIntent, 0)
            }
            resolveInfos
                .map { info ->
                    val label = info.loadLabel(packageManager).toString().trim()
                    val pkg = info.activityInfo?.packageName.orEmpty()
                    InstalledAppInfo(label = label.ifEmpty { pkg }, packageName = pkg)
                }
                .filter { it.packageName.isNotBlank() && it.packageName != appContext.packageName }
                .distinctBy { it.packageName }
                .sortedBy { it.label.lowercase() }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to query launchable apps", e)
            emptyList()
        }
    }

    fun listInstalledAppsAction(filter: String = ""): ActionResult {
        val apps = getLaunchableApps()
        val q = filter.trim().lowercase()
        val matched = if (q.isEmpty()) apps else apps.filter {
            it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q)
        }
        val topNames = matched.take(35).joinToString(", ") { "${it.label} (${it.packageName})" }
        return ActionResult(
            success = true,
            summary = "Найдено ${matched.size} приложений: $topNames",
            details = mapOf("count" to matched.size.toString(), "apps" to topNames)
        )
    }

    fun launchApp(appQuery: String): ActionResult {
        val query = appQuery.trim().lowercase()
        if (query.isEmpty()) {
            return ActionResult(false, "Укажите название или пакет приложения.")
        }
        val apps = getLaunchableApps()
        val aliases = mapOf(
            "ютуб" to listOf("youtube"),
            "телеграм" to listOf("telegram", "org.telegram"),
            "вотсап" to listOf("whatsapp"),
            "ватсап" to listOf("whatsapp"),
            "хром" to listOf("chrome"),
            "браузер" to listOf("chrome", "browser", "firefox", "opera", "yandex"),
            "камера" to listOf("camera"),
            "часы" to listOf("clock", "deskclock", "alarm"),
            "будильник" to listOf("clock", "deskclock"),
            "калькулятор" to listOf("calculator"),
            "календарь" to listOf("calendar"),
            "карты" to listOf("maps"),
            "настройки" to listOf("settings"),
            "почта" to listOf("gmail", "mail"),
            "галерея" to listOf("photos", "gallery"),
            "фото" to listOf("photos", "gallery"),
            "музыка" to listOf("music", "spotify", "ytmusic"),
            "контакты" to listOf("contacts"),
            "телефон" to listOf("dialer", "phone")
        )
        val searchTerms = buildList {
            add(query)
            aliases.entries.forEach { (ru, engList) ->
                if (query.contains(ru)) addAll(engList)
            }
        }

        val target = apps.firstOrNull { app ->
            val l = app.label.lowercase()
            val p = app.packageName.lowercase()
            searchTerms.any { term -> l == term || p == term }
        } ?: apps.firstOrNull { app ->
            val l = app.label.lowercase()
            val p = app.packageName.lowercase()
            searchTerms.any { term -> l.contains(term) || p.contains(term) }
        }

        if (target == null) {
            return ActionResult(
                success = false,
                summary = "Приложение «$appQuery» не найдено среди доступных на устройстве."
            )
        }

        return try {
            val launchIntent = packageManager.getLaunchIntentForPackage(target.packageName)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            } ?: return ActionResult(false, "Не удалось получить точку запуска для ${target.label}.")
            appContext.startActivity(launchIntent)
            ActionResult(
                success = true,
                summary = "Открываю приложение «${target.label}».",
                details = mapOf("label" to target.label, "packageName" to target.packageName)
            )
        } catch (e: Exception) {
            ActionResult(false, "Не удалось открыть ${target.label}: ${e.localizedMessage ?: "ошибка"}")
        }
    }

    fun setAlarm(hour: Int, minute: Int, message: String = ""): ActionResult {
        val h = hour.coerceIn(0, 23)
        val m = minute.coerceIn(0, 59)
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, h)
            putExtra(AlarmClock.EXTRA_MINUTES, m)
            if (message.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, message.take(80))
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return startIntentSafely(
            intent,
            successMessage = "Будильник установлен на %02d:%02d%s.".format(
                h, m, if (message.isNotBlank()) " («$message»)" else ""
            ),
            errorMessage = "На устройстве не найдено приложение «Часы» для установки будильника."
        )
    }

    fun setTimer(seconds: Int, message: String = ""): ActionResult {
        val sec = seconds.coerceIn(1, 86400)
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, sec)
            if (message.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, message.take(80))
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val formatted = if (sec >= 60) "${sec / 60} мин ${sec % 60} сек".replace(" 0 сек", "") else "$sec сек"
        return startIntentSafely(
            intent,
            successMessage = "Таймер запущен на $formatted${if (message.isNotBlank()) " («$message»)" else ""}.",
            errorMessage = "На устройстве не найдено приложение «Часы» для запуска таймера."
        )
    }

    fun openSettings(section: String = "main"): ActionResult {
        val (action, label) = when (section.lowercase().trim()) {
            "wifi", "wi-fi", "вайфай" -> Settings.ACTION_WIFI_SETTINGS to "Wi-Fi"
            "bluetooth", "блютуз" -> Settings.ACTION_BLUETOOTH_SETTINGS to "Bluetooth"
            "display", "экран", "brightness", "яркость" -> Settings.ACTION_DISPLAY_SETTINGS to "Экрана"
            "sound", "звук", "volume" -> Settings.ACTION_SOUND_SETTINGS to "Звука"
            "battery", "батарея", "питание" -> Settings.ACTION_BATTERY_SAVER_SETTINGS to "Энергосбережения"
            "location", "геолокация", "gps" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS to "Геолокации"
            "apps", "приложения" -> Settings.ACTION_APPLICATION_SETTINGS to "Приложений"
            else -> Settings.ACTION_SETTINGS to "Системы"
        }
        return startIntentSafely(
            Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            successMessage = "Открыты настройки: $label.",
            errorMessage = "Не удалось открыть раздел настроек ($label)."
        )
    }

    fun openUrl(rawUrl: String): ActionResult {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return ActionResult(false, "Пустой URL.")
        val normalized = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            trimmed
        } else {
            "https://$trimmed"
        }
        return startIntentSafely(
            Intent(Intent.ACTION_VIEW, Uri.parse(normalized)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            successMessage = "Открыта ссылка: $normalized",
            errorMessage = "Нет браузера для открытия ссылки."
        )
    }

    fun webSearch(query: String): ActionResult {
        val q = query.trim()
        if (q.isEmpty()) return ActionResult(false, "Пустой поисковый запрос.")
        val searchIntent = Intent(Intent.ACTION_WEB_SEARCH).apply {
            putExtra("query", q)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            appContext.startActivity(searchIntent)
            ActionResult(true, "Запущен поиск: «$q».")
        } catch (_: ActivityNotFoundException) {
            val googleUrl = "https://www.google.com/search?q=${Uri.encode(q)}"
            openUrl(googleUrl)
        } catch (e: Exception) {
            ActionResult(false, "Ошибка поиска: ${e.localizedMessage ?: "неизвестно"}")
        }
    }

    fun openMaps(query: String, navigate: Boolean = false): ActionResult {
        val q = query.trim()
        if (q.isEmpty()) return ActionResult(false, "Укажите адрес или место.")
        val primaryUri = if (navigate) {
            Uri.parse("google.navigation:q=${Uri.encode(q)}")
        } else {
            Uri.parse("geo:0,0?q=${Uri.encode(q)}")
        }
        return try {
            appContext.startActivity(Intent(Intent.ACTION_VIEW, primaryUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            ActionResult(
                true,
                if (navigate) "Запущена навигация к: $q" else "Открыты карты: $q"
            )
        } catch (_: ActivityNotFoundException) {
            try {
                val fallbackGeo = Uri.parse("geo:0,0?q=${Uri.encode(q)}")
                appContext.startActivity(Intent(Intent.ACTION_VIEW, fallbackGeo).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                ActionResult(true, "Открыта точка на карте: $q")
            } catch (_: ActivityNotFoundException) {
                openUrl("https://www.google.com/maps/search/?api=1&query=${Uri.encode(q)}")
            }
        }
    }

    fun dialNumber(phoneNumber: String): ActionResult {
        val clean = phoneNumber.trim().filter { it.isDigit() || it == '+' || it == '*' || it == '#' }
        if (clean.isEmpty()) return ActionResult(false, "Некорректный номер телефона.")
        return startIntentSafely(
            Intent(Intent.ACTION_DIAL, Uri.parse("tel:$clean")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            successMessage = "Открыт набор номера: $clean (нажмите вызов для подтверждения).",
            errorMessage = "Приложение «Телефон» не найдено."
        )
    }

    fun draftMessage(recipient: String, body: String, channel: String = "sms"): ActionResult {
        val cleanBody = body.trim()
        val cleanRecipient = recipient.trim()
        return when (channel.lowercase().trim()) {
            "email", "почта" -> {
                val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:${Uri.encode(cleanRecipient)}")).apply {
                    putExtra(Intent.EXTRA_TEXT, cleanBody)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startIntentSafely(
                    intent,
                    successMessage = "Подготовлен черновик письма${if (cleanRecipient.isNotEmpty()) " для $cleanRecipient" else ""}.",
                    errorMessage = "Почтовое приложение не найдено."
                )
            }
            "share", "поделиться", "messenger", "мессенджер" -> {
                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, cleanBody)
                }
                val chooser = Intent.createChooser(sendIntent, "Отправить сообщение").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startIntentSafely(
                    chooser,
                    successMessage = "Открыто меню выбора мессенджера с подготовленным текстом.",
                    errorMessage = "Нет приложений для отправки сообщения."
                )
            }
            else -> {
                val smsUri = Uri.parse("smsto:${Uri.encode(cleanRecipient)}")
                val intent = Intent(Intent.ACTION_SENDTO, smsUri).apply {
                    putExtra("sms_body", cleanBody)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startIntentSafely(
                    intent,
                    successMessage = "Открыт черновик SMS${if (cleanRecipient.isNotEmpty()) " для $cleanRecipient" else ""}.",
                    errorMessage = "Приложение сообщений не найдено."
                )
            }
        }
    }

    fun createCalendarEvent(
        title: String,
        description: String = "",
        location: String = "",
        startMinutesFromNow: Int = 60,
        durationMinutes: Int = 30
    ): ActionResult {
        val startMs = System.currentTimeMillis() + (startMinutesFromNow.coerceAtLeast(1) * 60_000L)
        val endMs = startMs + (durationMinutes.coerceIn(5, 1440) * 60_000L)
        val intent = Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            putExtra(CalendarContract.Events.TITLE, title.ifBlank { "Событие PhonePilot" }.take(100))
            if (description.isNotBlank()) putExtra(CalendarContract.Events.DESCRIPTION, description.take(500))
            if (location.isNotBlank()) putExtra(CalendarContract.Events.EVENT_LOCATION, location.take(200))
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMs)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endMs)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return startIntentSafely(
            intent,
            successMessage = "Открыто создание события «$title» в календаре.",
            errorMessage = "Календарь на устройстве не найден."
        )
    }

    private fun startIntentSafely(
        intent: Intent,
        successMessage: String,
        errorMessage: String
    ): ActionResult {
        return try {
            appContext.startActivity(intent)
            ActionResult(success = true, summary = successMessage)
        } catch (_: ActivityNotFoundException) {
            ActionResult(success = false, summary = errorMessage)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to launch intent", e)
            ActionResult(success = false, summary = "Ошибка запуска действия: ${e.localizedMessage ?: "неизвестно"}")
        }
    }

    fun release() {
        try {
            cameraManager?.unregisterTorchCallback(torchCallback)
        } catch (_: Exception) {
        }
    }
}
