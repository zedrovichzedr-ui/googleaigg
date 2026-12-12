package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BatteryStd
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FlashlightOff
import androidx.compose.material.icons.rounded.FlashlightOn
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ai.PendingToolConfirmation
import com.example.ai.ToolExecutionStep
import com.example.data.AutomationRoutine
import com.example.data.UiState
import com.example.device.DeviceStatus
import com.example.ui.PilotChatMessage
import com.example.ui.PilotViewModel
import com.example.ui.theme.AmberTelemetry
import com.example.ui.theme.CoralAlert
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.EmeraldSignal
import com.example.ui.theme.NeuralViolet
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.ObsidianBorder
import com.example.ui.theme.ObsidianCard
import com.example.ui.theme.ObsidianSurfaceVariant

@Composable
fun PilotConsoleScreen(
    viewModel: PilotViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val isExecuting by viewModel.isExecuting.collectAsStateWithLifecycle()
    val liveToolSteps by viewModel.liveToolSteps.collectAsStateWithLifecycle()
    val deviceStatus by viewModel.deviceStatus.collectAsStateWithLifecycle()
    val attachedBitmap by viewModel.attachedBitmap.collectAsStateWithLifecycle()
    val inputDraft by viewModel.inputDraft.collectAsStateWithLifecycle()
    val isListeningVoice by viewModel.isListeningVoice.collectAsStateWithLifecycle()
    val partialTranscript by viewModel.partialTranscript.collectAsStateWithLifecycle()
    val voiceRms by viewModel.voiceRms.collectAsStateWithLifecycle()
    val routinesState by viewModel.routines.collectAsStateWithLifecycle()

    val listState = rememberLazyListState()

    LaunchedEffect(messages.size, isExecuting, liveToolSteps.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size - 1)
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            try {
                val bmp: Bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    val src = ImageDecoder.createSource(context.contentResolver, uri)
                    ImageDecoder.decodeBitmap(src) { decoder, _, _ ->
                        decoder.isMutableRequired = true
                    }
                } else {
                    @Suppress("DEPRECATION")
                    MediaStore.Images.Media.getBitmap(context.contentResolver, uri)
                }
                viewModel.attachBitmap(bmp)
            } catch (e: Exception) {
                viewModel.setBanner("Не удалось открыть изображение: ${e.localizedMessage ?: "ошибка"}")
            }
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            viewModel.startVoiceInput()
        } else {
            viewModel.setBanner("Доступ к микрофону отклонён. Введите команду текстом или разрешите микрофон в настройках.")
        }
    }

    val quickSuggestions = listOf(
        "Проверь статус телефона",
        "Включи фонарик",
        "Поставь таймер на 5 минут",
        "Громкость медиа на 40%",
        "Открой настройки Wi-Fi",
        "Покажи список приложений"
    )

    val pinnedRoutines = (routinesState as? UiState.Success)?.data?.filter { it.pinned }.orEmpty()

    Column(
        modifier = modifier
            .fillMaxSize()
            .imePadding()
    ) {
        // Live Telemetry Strip
        TelemetryHeaderStrip(
            status = deviceStatus,
            onToggleTorch = { viewModel.toggleTorch() },
            onRefresh = { viewModel.refreshDeviceAndApps() }
        )

        // Quick Commands & Pinned Routines Strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            pinnedRoutines.forEach { routine ->
                PinnedRoutineChip(
                    routine = routine,
                    enabled = !isExecuting,
                    onClick = { viewModel.runRoutine(routine) }
                )
            }
            quickSuggestions.forEach { suggestion ->
                Surface(
                    color = ObsidianSurfaceVariant,
                    shape = RoundedCornerShape(50),
                    border = BorderStroke(1.dp, ObsidianBorder),
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable(enabled = !isExecuting) {
                            viewModel.sendCommand(suggestion)
                        }
                ) {
                    Text(
                        text = suggestion,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                    )
                }
            }
        }

        // Chat Timeline
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(messages, key = { it.id }) { msg ->
                ChatMessageCard(
                    message = msg,
                    onConfirmAction = { conf -> viewModel.confirmPendingAction(msg.id, conf) },
                    onDismissAction = { confId -> viewModel.dismissPendingAction(msg.id, confId) }
                )
            }

            if (isExecuting) {
                item(key = "live_execution") {
                    LiveExecutionCard(steps = liveToolSteps)
                }
            }
        }

        // Voice Listening Banner
        AnimatedVisibility(visible = isListeningVoice) {
            Surface(
                color = NeuralViolet.copy(alpha = 0.18f),
                border = BorderStroke(1.dp, NeuralViolet.copy(alpha = 0.5f)),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val scale by animateFloatAsState(1f + (voiceRms * 0.3f), label = "mic_pulse")
                    Box(
                        modifier = Modifier
                            .size(12.dp)
                            .scale(scale)
                            .clip(CircleShape)
                            .background(ElectricCyan)
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = partialTranscript.ifBlank { "Слушаю голосовую команду..." },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    IconButton(onClick = { viewModel.stopVoiceInput() }) {
                        Icon(
                            imageVector = Icons.Rounded.Stop,
                            contentDescription = "Остановить запись",
                            tint = CoralAlert
                        )
                    }
                }
            }
        }

        // Attached Screenshot Preview
        AnimatedVisibility(visible = attachedBitmap != null) {
            attachedBitmap?.let { bmp ->
                Surface(
                    color = ObsidianCard,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "Прикреплённый скриншот",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(54.dp)
                                .clip(RoundedCornerShape(10.dp))
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Скриншот готов к анализу",
                                style = MaterialTheme.typography.titleMedium,
                                color = ElectricCyan
                            )
                            Text(
                                text = "Напишите задачу или сразу нажмите Отправить",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = { viewModel.attachBitmap(null) }) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Убрать скриншот",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // Command Input Dock
        Surface(
            color = ObsidianCard,
            tonalElevation = 4.dp,
            border = BorderStroke(1.dp, ObsidianBorder),
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = {
                        photoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("pick_screenshot_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Image,
                        contentDescription = "Выбрать скриншот или фото",
                        tint = ElectricCyan
                    )
                }

                IconButton(
                    onClick = {
                        if (isListeningVoice) {
                            viewModel.stopVoiceInput()
                        } else {
                            val granted = ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.RECORD_AUDIO
                            ) == PackageManager.PERMISSION_GRANTED
                            if (granted) {
                                viewModel.startVoiceInput()
                            } else {
                                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        }
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("voice_command_button")
                ) {
                    Icon(
                        imageVector = if (isListeningVoice) Icons.Rounded.Stop else Icons.Rounded.Mic,
                        contentDescription = "Голосовая команда",
                        tint = if (isListeningVoice) CoralAlert else NeuralViolet
                    )
                }

                OutlinedTextField(
                    value = inputDraft,
                    onValueChange = { viewModel.updateInputDraft(it) },
                    placeholder = {
                        Text(
                            text = "Приказ телефону...",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    singleLine = false,
                    maxLines = 3,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { viewModel.sendCommand() }),
                    shape = RoundedCornerShape(18.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = ElectricCyan,
                        unfocusedBorderColor = ObsidianBorder,
                        focusedContainerColor = ObsidianBg,
                        unfocusedContainerColor = ObsidianBg
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("command_input")
                )

                Spacer(Modifier.width(8.dp))

                Surface(
                    color = if (!isExecuting && (inputDraft.isNotBlank() || attachedBitmap != null)) {
                        ElectricCyan
                    } else {
                        ObsidianSurfaceVariant
                    },
                    shape = CircleShape,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(
                            enabled = !isExecuting && (inputDraft.isNotBlank() || attachedBitmap != null)
                        ) {
                            viewModel.sendCommand()
                        }
                        .testTag("send_command_button")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (isExecuting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                color = ElectricCyan,
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Send,
                                contentDescription = "Отправить команду",
                                tint = if (inputDraft.isNotBlank() || attachedBitmap != null) {
                                    ObsidianBg
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TelemetryHeaderStrip(
    status: DeviceStatus,
    onToggleTorch: () -> Unit,
    onRefresh: () -> Unit
) {
    Surface(
        color = ObsidianCard,
        border = BorderStroke(1.dp, ObsidianBorder),
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clickable { onRefresh() }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.weight(1f)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = if (status.isCharging) Icons.Rounded.BatteryChargingFull else Icons.Rounded.BatteryStd,
                        contentDescription = "Батарея",
                        tint = if (status.batteryPercent > 20) EmeraldSignal else AmberTelemetry,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "${status.batteryPercent}%",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.Wifi,
                        contentDescription = "Сеть",
                        tint = ElectricCyan,
                        modifier = Modifier.size(17.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = status.networkType,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                        contentDescription = "Медиа громкость",
                        tint = NeuralViolet,
                        modifier = Modifier.size(17.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "${status.mediaVolumePercent}%",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            Surface(
                color = if (status.torchOn) ElectricCyan.copy(alpha = 0.22f) else ObsidianSurfaceVariant,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(
                    1.dp,
                    if (status.torchOn) ElectricCyan else ObsidianBorder
                ),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onToggleTorch() }
                    .testTag("telemetry_torch_toggle")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (status.torchOn) Icons.Rounded.FlashlightOn else Icons.Rounded.FlashlightOff,
                        contentDescription = "Переключить фонарик",
                        tint = if (status.torchOn) ElectricCyan else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun PinnedRoutineChip(
    routine: AutomationRoutine,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Surface(
        color = ElectricCyan.copy(alpha = 0.14f),
        shape = RoundedCornerShape(50),
        border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.45f)),
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .clickable(enabled = enabled, onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.Bolt,
                contentDescription = null,
                tint = ElectricCyan,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = routine.title,
                style = MaterialTheme.typography.labelLarge,
                color = ElectricCyan
            )
        }
    }
}

@Composable
private fun ChatMessageCard(
    message: PilotChatMessage,
    onConfirmAction: (PendingToolConfirmation) -> Unit,
    onDismissAction: (String) -> Unit
) {
    val alignment = if (message.isUser) Alignment.End else Alignment.Start
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = alignment
    ) {
        Surface(
            color = when {
                message.isError -> CoralAlert.copy(alpha = 0.16f)
                message.isUser -> NeuralViolet.copy(alpha = 0.28f)
                else -> ObsidianCard
            },
            border = BorderStroke(
                1.dp,
                when {
                    message.isError -> CoralAlert.copy(alpha = 0.55f)
                    message.isUser -> NeuralViolet.copy(alpha = 0.55f)
                    else -> ObsidianBorder
                }
            ),
            shape = RoundedCornerShape(
                topStart = 20.dp,
                topEnd = 20.dp,
                bottomStart = if (message.isUser) 20.dp else 6.dp,
                bottomEnd = if (message.isUser) 6.dp else 20.dp
            ),
            modifier = Modifier.widthIn(max = 520.dp)
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                message.attachedBitmap?.let { bmp ->
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "Отправленный скриншот",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(140.dp)
                            .clip(RoundedCornerShape(12.dp))
                    )
                    Spacer(Modifier.height(8.dp))
                }

                if (message.executedSteps.isNotEmpty()) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(bottom = 10.dp)
                    ) {
                        message.executedSteps.forEach { step ->
                            ToolStepBadge(step = step)
                        }
                    }
                }

                Text(
                    text = message.text,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (message.isError) CoralAlert else MaterialTheme.colorScheme.onSurface
                )

                if (message.pendingConfirmations.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        message.pendingConfirmations.forEach { conf ->
                            Surface(
                                color = ObsidianBg,
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(1.dp, AmberTelemetry.copy(alpha = 0.5f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Text(
                                        text = "Требует подтверждения: ${conf.humanLabel}",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = AmberTelemetry
                                    )
                                    Spacer(Modifier.height(8.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(
                                            onClick = { onConfirmAction(conf) },
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = ElectricCyan,
                                                contentColor = ObsidianBg
                                            ),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Text("Выполнить", fontWeight = FontWeight.SemiBold)
                                        }
                                        OutlinedButton(
                                            onClick = { onDismissAction(conf.id) },
                                            border = BorderStroke(1.dp, ObsidianBorder),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Text("Отмена")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolStepBadge(step: ToolExecutionStep) {
    val accent = if (step.success) EmeraldSignal else AmberTelemetry
    Surface(
        color = accent.copy(alpha = 0.12f),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (step.success) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(8.dp))
            Column {
                Text(
                    text = step.displayTitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = accent
                )
                Text(
                    text = step.summary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

@Composable
private fun LiveExecutionCard(steps: List<ToolExecutionStep>) {
    Surface(
        color = ObsidianCard,
        border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.45f)),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    color = ElectricCyan,
                    strokeWidth = 2.dp
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = if (steps.isEmpty()) "PhonePilot планирует действия..." else "Выполняю шаги на устройстве...",
                    style = MaterialTheme.typography.labelLarge,
                    color = ElectricCyan
                )
            }
            if (steps.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    steps.forEach { ToolStepBadge(it) }
                }
            }
        }
    }
}
