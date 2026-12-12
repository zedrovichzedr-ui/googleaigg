package com.example.ai

import android.graphics.Bitmap
import android.util.Log
import com.example.device.ActionResult
import com.example.device.DeviceController
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.FunctionCallPart
import com.google.firebase.ai.type.FunctionDeclaration
import com.google.firebase.ai.type.FunctionResponsePart
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.Tool
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

private const val TAG = "PilotAgentService"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L
private const val MAX_TOOL_ITERATIONS = 6

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded",
)

data class ToolExecutionStep(
    val toolName: String,
    val displayTitle: String,
    val success: Boolean,
    val summary: String
)

data class PendingToolConfirmation(
    val id: String,
    val toolName: String,
    val humanLabel: String,
    val args: Map<String, String>
)

data class AgentTurnOutcome(
    val replyText: String,
    val executedSteps: List<ToolExecutionStep>,
    val pendingConfirmations: List<PendingToolConfirmation> = emptyList(),
    val status: String = "completed"
)

class PilotAgentService(
    private val deviceController: DeviceController
) {

    private val deviceTools: List<Tool> by lazy {
        listOf(
            Tool.functionDeclarations(
                listOf(
                    FunctionDeclaration(
                        name = "get_device_status",
                        description = "Получить текущее состояние телефона: заряд батареи, тип сети, свободную память, громкость медиа и звонка, состояние фонарика.",
                        parameters = emptyMap()
                    ),
                    FunctionDeclaration(
                        name = "list_installed_apps",
                        description = "Найти и показать список установленных на телефоне приложений, которые можно открыть.",
                        parameters = mapOf(
                            "filter" to Schema.string("Необязательный фильтр по названию или пакету (например 'youtube', 'телеграм').")
                        ),
                        optionalParameters = listOf("filter")
                    ),
                    FunctionDeclaration(
                        name = "set_flashlight",
                        description = "Включить или выключить фонарик (вспышку камеры) на телефоне.",
                        parameters = mapOf(
                            "enabled" to Schema.boolean("true чтобы включить фонарик, false чтобы выключить.")
                        )
                    ),
                    FunctionDeclaration(
                        name = "set_volume",
                        description = "Изменить уровень громкости указанного аудиопотока от 0 до 100 процентов.",
                        parameters = mapOf(
                            "stream" to Schema.enumeration(
                                values = listOf("media", "ring", "alarm", "notification"),
                                description = "Канал громкости: media (медиа/видео/игры), ring (звонок), alarm (будильник), notification (уведомления)."
                            ),
                            "percent" to Schema.integer("Целевой процент громкости от 0 до 100.")
                        )
                    ),
                    FunctionDeclaration(
                        name = "vibrate_device",
                        description = "Подать вибросигнал на телефоне.",
                        parameters = mapOf(
                            "pattern" to Schema.enumeration(
                                values = listOf("short", "double", "sos"),
                                description = "Тип вибрации: short, double или sos."
                            )
                        )
                    ),
                    FunctionDeclaration(
                        name = "copy_to_clipboard",
                        description = "Скопировать важный текст, код, перевод, ответ или ссылку в буфер обмена телефона.",
                        parameters = mapOf(
                            "text" to Schema.string("Текст для копирования в буфер обмена."),
                            "label" to Schema.string("Короткая метка для буфера обмена.")
                        ),
                        optionalParameters = listOf("label")
                    ),
                    FunctionDeclaration(
                        name = "launch_app",
                        description = "Открыть установленное на телефоне приложение по названию или имени пакета.",
                        parameters = mapOf(
                            "app_name" to Schema.string("Название или пакет приложения, например YouTube, Telegram, WhatsApp, Настройки, Камера, Chrome.")
                        )
                    ),
                    FunctionDeclaration(
                        name = "set_alarm",
                        description = "Установить будильник в системных часах на заданное время.",
                        parameters = mapOf(
                            "hour" to Schema.integer("Час от 0 до 23."),
                            "minute" to Schema.integer("Минуты от 0 до 59."),
                            "message" to Schema.string("Необязательная подпись будильника.")
                        ),
                        optionalParameters = listOf("message")
                    ),
                    FunctionDeclaration(
                        name = "set_timer",
                        description = "Запустить таймер обратного отсчёта в системных часах.",
                        parameters = mapOf(
                            "seconds" to Schema.integer("Длительность таймера в секундах."),
                            "message" to Schema.string("Необязательная подпись таймера.")
                        ),
                        optionalParameters = listOf("message")
                    ),
                    FunctionDeclaration(
                        name = "open_settings",
                        description = "Открыть нужный раздел системных настроек Android.",
                        parameters = mapOf(
                            "section" to Schema.enumeration(
                                values = listOf("wifi", "bluetooth", "display", "sound", "battery", "location", "apps", "main"),
                                description = "Раздел настроек."
                            )
                        )
                    ),
                    FunctionDeclaration(
                        name = "open_url",
                        description = "Открыть веб-ссылку в браузере телефона.",
                        parameters = mapOf(
                            "url" to Schema.string("URL веб-страницы, начинающийся с https://")
                        )
                    ),
                    FunctionDeclaration(
                        name = "web_search",
                        description = "Выполнить поиск информации в интернете через системный поиск.",
                        parameters = mapOf(
                            "query" to Schema.string("Поисковый запрос.")
                        )
                    ),
                    FunctionDeclaration(
                        name = "open_maps",
                        description = "Найти место на карте или сразу запустить навигацию.",
                        parameters = mapOf(
                            "query" to Schema.string("Адрес, название места или маршрут."),
                            "navigate" to Schema.boolean("true чтобы сразу запустить навигацию, false чтобы показать на карте.")
                        )
                    ),
                    FunctionDeclaration(
                        name = "dial_number",
                        description = "Открыть экран набора номера с подставленным номером телефона.",
                        parameters = mapOf(
                            "phone_number" to Schema.string("Номер телефона, например +79991234567.")
                        )
                    ),
                    FunctionDeclaration(
                        name = "draft_message",
                        description = "Подготовить черновик SMS, email или сообщения для мессенджера с готовым текстом.",
                        parameters = mapOf(
                            "recipient" to Schema.string("Получатель (номер телефона или email, можно пустую строку для выбора контакта)."),
                            "body" to Schema.string("Текст сообщения."),
                            "channel" to Schema.enumeration(
                                values = listOf("sms", "email", "share"),
                                description = "Канал: sms, email или share (открыть выбор любого мессенджера)."
                            )
                        )
                    ),
                    FunctionDeclaration(
                        name = "create_calendar_event",
                        description = "Создать событие или напоминание в системном календаре.",
                        parameters = mapOf(
                            "title" to Schema.string("Название события."),
                            "description" to Schema.string("Описание события."),
                            "location" to Schema.string("Место проведения."),
                            "start_minutes_from_now" to Schema.integer("Через сколько минут от текущего момента начинается событие."),
                            "duration_minutes" to Schema.integer("Длительность события в минутах.")
                        ),
                        optionalParameters = listOf("description", "location", "start_minutes_from_now", "duration_minutes")
                    )
                )
            )
        )
    }

    private val systemInstructionContent: Content by lazy {
        content {
            text(
                """
                Ты — PhonePilot, интеллектуальный AI-оператор Android-смартфона.
                Твоя задача — выполнять команды пользователя на его телефоне, используя доступные инструменты (функции).
                
                Правила поведения:
                1. Если пользователь просит что-то сделать на телефоне (включить фонарик, поменять громкость, проверить батарею, открыть приложение, поставить таймер/будильник, открыть настройки, проложить маршрут, набрать номер, скопировать текст, подготовить сообщение, создать событие), ВСЕГДА вызывай соответствующие функции! Не придумывай результаты вместо вызова инструментов.
                2. Ты можешь вызывать несколько функций подряд или одновременно для сложных сценариев (например, "включи фонарик, убавь звук до 20% и поставь таймер на 10 минут").
                3. Если пользователь прикрепил скриншот или фото экрана: внимательно проанализируй изображение, извлеки полезные данные (телефон, адрес, ссылку, код, текст на иностранном языке, ошибку) и предложи или сразу выполни нужные действия (например, скопировать код/текст в буфер обмена или открыть ссылку/карту/набор номера).
                4. Будь честен относительно ограничений Android: ты не можешь кликать внутри чужих приложений или читать скрытые данные банковских экранов без прав специальных возможностей, но всё, что доступно через системные инструменты и интенты, делаешь чётко и быстро.
                5. Отвечай кратко, по-русски (или на языке пользователя), структурированно и дружелюбно. После выполнения инструментов перечисли, что именно сделано.
                """.trimIndent()
            )
        }
    }

    private fun createModel(modelName: String, level: ThinkingLevel): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            },
            systemInstruction = systemInstructionContent,
            tools = deviceTools
        )

    private val primaryModel by lazy {
        createModel(modelName = "gemini-4-hydrogen", level = ThinkingLevel.LOW)
    }

    private val fallbackModel by lazy {
        createModel(modelName = "gemini-3.5-flash-lite", level = ThinkingLevel.MINIMAL)
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        block: suspend (GenerativeModel) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primaryModel) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                throw e
            }
            Log.w(TAG, "Primary model hit transient error; falling back", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallbackModel) }
    }

    suspend fun executeCommand(
        userPrompt: String,
        attachedImage: Bitmap? = null,
        chatHistory: List<Content> = emptyList(),
        autoExecuteActions: Boolean = true,
        onToolStep: (ToolExecutionStep) -> Unit = {}
    ): AgentTurnOutcome {
        val scaledBitmap = attachedImage?.let { scaleBitmapSafely(it) }

        return runWithFallback { model ->
            val chat = model.startChat(history = chatHistory)
            val initialContent = content("user") {
                if (scaledBitmap != null) {
                    image(scaledBitmap)
                }
                text(userPrompt.ifBlank { "Проанализируй это изображение экрана и предложи или выполни подходящие действия." })
            }

            val executedSteps = mutableListOf<ToolExecutionStep>()
            val pendingConfirmations = mutableListOf<PendingToolConfirmation>()

            var response = chat.sendMessage(initialContent)
            var iterations = 0

            while (response.functionCalls.isNotEmpty() && iterations < MAX_TOOL_ITERATIONS) {
                iterations++
                val calls = response.functionCalls
                val functionResponses = mutableListOf<FunctionResponsePart>()

                for (call in calls) {
                    val isReadOnly = call.name == "get_device_status" || call.name == "list_installed_apps"
                    if (!autoExecuteActions && !isReadOnly) {
                        val argsMap = call.args.mapValues { (_, v) ->
                            v.jsonPrimitive.contentOrNull ?: v.toString()
                        }
                        val confirmation = PendingToolConfirmation(
                            id = "${call.name}_${System.nanoTime()}",
                            toolName = call.name,
                            humanLabel = describePendingAction(call.name, argsMap),
                            args = argsMap
                        )
                        pendingConfirmations.add(confirmation)
                        val deferredJson = JsonObject(
                            mapOf(
                                "status" to JsonPrimitive("awaiting_user_confirmation"),
                                "message" to JsonPrimitive("Действие «${confirmation.humanLabel}» поставлено в очередь на подтверждение пользователем в интерфейсе.")
                            )
                        )
                        functionResponses.add(FunctionResponsePart(call.name, deferredJson))
                    } else {
                        val result = executeToolCall(call)
                        val step = ToolExecutionStep(
                            toolName = call.name,
                            displayTitle = friendlyToolTitle(call.name),
                            success = result.success,
                            summary = result.summary
                        )
                        executedSteps.add(step)
                        onToolStep(step)

                        val jsonPayload = JsonObject(
                            buildMap {
                                put("success", JsonPrimitive(result.success))
                                put("summary", JsonPrimitive(result.summary))
                                result.details.forEach { (k, v) ->
                                    put(k, JsonPrimitive(v))
                                }
                            }
                        )
                        functionResponses.add(FunctionResponsePart(call.name, jsonPayload))
                    }
                }

                val responseContent = content("user") {
                    functionResponses.forEach { part(it) }
                }
                response = chat.sendMessage(responseContent)
            }

            val finalReply = response.text?.trim().orEmpty().ifBlank {
                if (executedSteps.isNotEmpty()) {
                    executedSteps.joinToString("\n") { "• ${it.summary}" }
                } else if (pendingConfirmations.isNotEmpty()) {
                    "Подготовлены действия для вашего подтверждения."
                } else {
                    "Команда обработана."
                }
            }

            val finalStatus = when {
                pendingConfirmations.isNotEmpty() -> "needs_confirmation"
                executedSteps.any { !it.success } && executedSteps.any { it.success } -> "partial"
                executedSteps.isNotEmpty() && executedSteps.all { !it.success } -> "error"
                else -> "completed"
            }

            AgentTurnOutcome(
                replyText = finalReply,
                executedSteps = executedSteps,
                pendingConfirmations = pendingConfirmations,
                status = finalStatus
            )
        }
    }

    fun executeConfirmedAction(confirmation: PendingToolConfirmation): ActionResult {
        val args = confirmation.args
        return when (confirmation.toolName) {
            "set_flashlight" -> deviceController.setFlashlight(args["enabled"]?.toBooleanStrictOrNull() ?: true)
            "set_volume" -> deviceController.setVolume(args["stream"] ?: "media", args["percent"]?.toIntOrNull() ?: 50)
            "vibrate_device" -> deviceController.vibrateDevice(args["pattern"] ?: "short")
            "copy_to_clipboard" -> deviceController.copyToClipboard(args["text"].orEmpty(), args["label"] ?: "PhonePilot")
            "launch_app" -> deviceController.launchApp(args["app_name"].orEmpty())
            "set_alarm" -> deviceController.setAlarm(
                args["hour"]?.toIntOrNull() ?: 8,
                args["minute"]?.toIntOrNull() ?: 0,
                args["message"].orEmpty()
            )
            "set_timer" -> deviceController.setTimer(args["seconds"]?.toIntOrNull() ?: 60, args["message"].orEmpty())
            "open_settings" -> deviceController.openSettings(args["section"] ?: "main")
            "open_url" -> deviceController.openUrl(args["url"].orEmpty())
            "web_search" -> deviceController.webSearch(args["query"].orEmpty())
            "open_maps" -> deviceController.openMaps(args["query"].orEmpty(), args["navigate"]?.toBooleanStrictOrNull() ?: false)
            "dial_number" -> deviceController.dialNumber(args["phone_number"].orEmpty())
            "draft_message" -> deviceController.draftMessage(
                args["recipient"].orEmpty(),
                args["body"].orEmpty(),
                args["channel"] ?: "sms"
            )
            "create_calendar_event" -> deviceController.createCalendarEvent(
                title = args["title"].orEmpty(),
                description = args["description"].orEmpty(),
                location = args["location"].orEmpty(),
                startMinutesFromNow = args["start_minutes_from_now"]?.toIntOrNull() ?: 60,
                durationMinutes = args["duration_minutes"]?.toIntOrNull() ?: 30
            )
            else -> ActionResult(false, "Неизвестное действие: ${confirmation.toolName}")
        }
    }

    private fun executeToolCall(call: FunctionCallPart): ActionResult {
        val args = call.args
        return when (call.name) {
            "get_device_status" -> deviceController.getDeviceStatusAction()
            "list_installed_apps" -> deviceController.listInstalledAppsAction(args.str("filter"))
            "set_flashlight" -> deviceController.setFlashlight(args.bool("enabled", true))
            "set_volume" -> deviceController.setVolume(args.str("stream", "media"), args.int("percent", 50))
            "vibrate_device" -> deviceController.vibrateDevice(args.str("pattern", "short"))
            "copy_to_clipboard" -> deviceController.copyToClipboard(args.str("text"), args.str("label", "PhonePilot"))
            "launch_app" -> deviceController.launchApp(args.str("app_name"))
            "set_alarm" -> deviceController.setAlarm(args.int("hour", 8), args.int("minute", 0), args.str("message"))
            "set_timer" -> deviceController.setTimer(args.int("seconds", 60), args.str("message"))
            "open_settings" -> deviceController.openSettings(args.str("section", "main"))
            "open_url" -> deviceController.openUrl(args.str("url"))
            "web_search" -> deviceController.webSearch(args.str("query"))
            "open_maps" -> deviceController.openMaps(args.str("query"), args.bool("navigate", false))
            "dial_number" -> deviceController.dialNumber(args.str("phone_number"))
            "draft_message" -> deviceController.draftMessage(
                args.str("recipient"),
                args.str("body"),
                args.str("channel", "sms")
            )
            "create_calendar_event" -> deviceController.createCalendarEvent(
                title = args.str("title"),
                description = args.str("description"),
                location = args.str("location"),
                startMinutesFromNow = args.int("start_minutes_from_now", 60),
                durationMinutes = args.int("duration_minutes", 30)
            )
            else -> ActionResult(false, "Инструмент ${call.name} не поддерживается.")
        }
    }

    private fun Map<String, kotlinx.serialization.json.JsonElement>.str(key: String, default: String = ""): String {
        return try {
            this[key]?.jsonPrimitive?.contentOrNull ?: default
        } catch (_: Exception) {
            default
        }
    }

    private fun Map<String, kotlinx.serialization.json.JsonElement>.bool(key: String, default: Boolean = false): Boolean {
        return try {
            this[key]?.jsonPrimitive?.booleanOrNull ?: default
        } catch (_: Exception) {
            default
        }
    }

    private fun Map<String, kotlinx.serialization.json.JsonElement>.int(key: String, default: Int = 0): Int {
        return try {
            this[key]?.jsonPrimitive?.intOrNull ?: default
        } catch (_: Exception) {
            default
        }
    }

    private fun friendlyToolTitle(toolName: String): String = when (toolName) {
        "get_device_status" -> "Телеметрия устройства"
        "list_installed_apps" -> "Поиск приложений"
        "set_flashlight" -> "Фонарик"
        "set_volume" -> "Громкость"
        "vibrate_device" -> "Вибросигнал"
        "copy_to_clipboard" -> "Буфер обмена"
        "launch_app" -> "Запуск приложения"
        "set_alarm" -> "Будильник"
        "set_timer" -> "Таймер"
        "open_settings" -> "Настройки Android"
        "open_url" -> "Веб-ссылка"
        "web_search" -> "Поиск в сети"
        "open_maps" -> "Карты и маршрут"
        "dial_number" -> "Набор номера"
        "draft_message" -> "Черновик сообщения"
        "create_calendar_event" -> "Событие календаря"
        else -> toolName
    }

    private fun describePendingAction(toolName: String, args: Map<String, String>): String = when (toolName) {
        "set_flashlight" -> if (args["enabled"] == "true") "Включить фонарик" else "Выключить фонарик"
        "set_volume" -> "Громкость ${args["stream"] ?: "media"} -> ${args["percent"] ?: "50"}%"
        "vibrate_device" -> "Вибросигнал (${args["pattern"] ?: "short"})"
        "copy_to_clipboard" -> "Скопировать в буфер"
        "launch_app" -> "Открыть ${args["app_name"].orEmpty()}"
        "set_alarm" -> "Будильник на ${args["hour"] ?: "8"}:${args["minute"] ?: "00"}"
        "set_timer" -> "Таймер на ${args["seconds"] ?: "60"} сек"
        "open_settings" -> "Настройки (${args["section"] ?: "main"})"
        "open_url" -> "Открыть ${args["url"].orEmpty()}"
        "web_search" -> "Найти: ${args["query"].orEmpty()}"
        "open_maps" -> "Карты: ${args["query"].orEmpty()}"
        "dial_number" -> "Набрать ${args["phone_number"].orEmpty()}"
        "draft_message" -> "Сообщение (${args["channel"] ?: "sms"})"
        "create_calendar_event" -> "Календарь: ${args["title"].orEmpty()}"
        else -> toolName
    }

    private fun scaleBitmapSafely(source: Bitmap, maxDim: Int = 1280): Bitmap {
        val w = source.width
        val h = source.height
        if (w <= maxDim && h <= maxDim) return source
        val ratio = minOf(maxDim.toFloat() / w, maxDim.toFloat() / h)
        val newW = (w * ratio).toInt().coerceAtLeast(1)
        val newH = (h * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(source, newW, newH, true)
    }
}
