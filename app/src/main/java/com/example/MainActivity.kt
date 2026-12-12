package com.example

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.ai.PilotAgentService
import com.example.data.PilotRepository
import com.example.device.DeviceController
import com.example.device.VoiceManager
import com.example.firebase.configureAppCheck
import com.example.ui.PilotViewModel
import com.example.ui.screens.AuthScreen
import com.example.ui.screens.DeviceHubScreen
import com.example.ui.screens.LogProfileScreen
import com.example.ui.screens.PilotConsoleScreen
import com.example.ui.screens.RoutinesScreen
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.ObsidianCard
import com.example.ui.theme.PhonePilotTheme
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore

const val ROUTE_PILOT = "pilot_console"
const val ROUTE_ROUTINES = "routines"
const val ROUTE_HUB = "device_hub"
const val ROUTE_LOG = "log_profile"

data class PilotNavItem(
    val route: String,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
)

data class SharedIncomingPayload(
    val bitmap: Bitmap? = null,
    val text: String? = null
)

class MainActivity : ComponentActivity() {
    private val sharedPayload = mutableStateOf<SharedIncomingPayload?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // STEP 1: Configure Firebase App Check with launch Intent before any UI or ViewModels
        configureAppCheck(this, intent)
        enableEdgeToEdge()

        sharedPayload.value = extractSharedPayload(intent)

        setContent {
            PhonePilotTheme(darkTheme = true) {
                PhonePilotRoot(
                    sharedPayload = sharedPayload.value,
                    onConsumeSharedPayload = { sharedPayload.value = null }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val payload = extractSharedPayload(intent)
        if (payload != null) {
            sharedPayload.value = payload
        }
    }

    private fun extractSharedPayload(intent: Intent?): SharedIncomingPayload? {
        if (intent?.action != Intent.ACTION_SEND) return null
        val mime = intent.type.orEmpty()
        return when {
            mime.startsWith("image/") -> {
                val uri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                val bmp = uri?.let { decodeUriBitmap(it) }
                val caption = intent.getStringExtra(Intent.EXTRA_TEXT)
                if (bmp != null || !caption.isNullOrBlank()) {
                    SharedIncomingPayload(bitmap = bmp, text = caption)
                } else null
            }
            mime == "text/plain" -> {
                val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
                if (!sharedText.isNullOrBlank()) SharedIncomingPayload(text = sharedText) else null
            }
            else -> null
        }
    }

    private fun decodeUriBitmap(uri: Uri): Bitmap? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val src = ImageDecoder.createSource(contentResolver, uri)
                ImageDecoder.decodeBitmap(src) { decoder, _, _ ->
                    decoder.isMutableRequired = true
                }
            } else {
                @Suppress("DEPRECATION")
                MediaStore.Images.Media.getBitmap(contentResolver, uri)
            }
        } catch (_: Exception) {
            null
        }
    }
}

@Composable
fun PhonePilotRoot(
    sharedPayload: SharedIncomingPayload?,
    onConsumeSharedPayload: () -> Unit
) {
    var currentUser by remember { mutableStateOf(Firebase.auth.currentUser) }

    DisposableEffect(Unit) {
        val listener = FirebaseAuth.AuthStateListener { auth ->
            currentUser = auth.currentUser
        }
        Firebase.auth.addAuthStateListener(listener)
        onDispose { Firebase.auth.removeAuthStateListener(listener) }
    }

    val user = currentUser
    if (user == null) {
        AuthScreen(onAuthSuccess = { currentUser = Firebase.auth.currentUser })
    } else {
        key(user.uid) {
            AuthenticatedPilotShell(
                currentUserId = user.uid,
                sharedPayload = sharedPayload,
                onConsumeSharedPayload = onConsumeSharedPayload,
                onSignedOut = { currentUser = null }
            )
        }
    }
}

@Composable
private fun AuthenticatedPilotShell(
    currentUserId: String,
    sharedPayload: SharedIncomingPayload?,
    onConsumeSharedPayload: () -> Unit,
    onSignedOut: () -> Unit
) {
    val pilotViewModel: PilotViewModel = viewModel(
        key = currentUserId,
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY]) {
                    "APPLICATION_KEY missing from CreationExtras"
                }
                val databaseId = app.getString(R.string.firestore_database_id)
                val db = FirebaseFirestore.getInstance(databaseId)
                val repository = PilotRepository(db)
                val deviceController = DeviceController(app)
                val voiceManager = VoiceManager(app)
                val agentService = PilotAgentService(deviceController)
                PilotViewModel(
                    repository = repository,
                    agentService = agentService,
                    deviceController = deviceController,
                    voiceManager = voiceManager,
                    currentUserId = currentUserId
                )
            }
        }
    )

    val navController = rememberNavController()
    val snackbarHostState = remember { SnackbarHostState() }
    val bannerMessage by pilotViewModel.bannerMessage.collectAsStateWithLifecycle()

    LaunchedEffect(bannerMessage) {
        val msg = bannerMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            pilotViewModel.clearBanner()
        }
    }

    LaunchedEffect(sharedPayload) {
        if (sharedPayload != null) {
            sharedPayload.bitmap?.let { pilotViewModel.attachBitmap(it) }
            sharedPayload.text?.let { pilotViewModel.updateInputDraft(it) }
            navController.navigate(ROUTE_PILOT) {
                popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                launchSingleTop = true
                restoreState = true
            }
            onConsumeSharedPayload()
        }
    }

    val navItems = remember {
        listOf(
            PilotNavItem(ROUTE_PILOT, "Пилот", Icons.Rounded.SmartToy, Icons.Outlined.SmartToy),
            PilotNavItem(ROUTE_ROUTINES, "Сценарии", Icons.Rounded.Bolt, Icons.Outlined.Bolt),
            PilotNavItem(ROUTE_HUB, "Пульт", Icons.Rounded.Devices, Icons.Outlined.Devices),
            PilotNavItem(ROUTE_LOG, "Журнал", Icons.Rounded.History, Icons.Outlined.History)
        )
    }

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route ?: ROUTE_PILOT

    fun navigateTab(route: String) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianBg)
    ) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            containerColor = ObsidianBg,
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            bottomBar = {
                if (!useRail) {
                    NavigationBar(
                        containerColor = ObsidianCard,
                        windowInsets = WindowInsets.navigationBars
                    ) {
                        navItems.forEach { item ->
                            val selected = currentRoute == item.route
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateTab(item.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                                        contentDescription = item.label
                                    )
                                },
                                label = { Text(item.label, style = MaterialTheme.typography.labelSmall) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = ElectricCyan,
                                    selectedTextColor = ElectricCyan,
                                    indicatorColor = ElectricCyan.copy(alpha = 0.16f),
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                ),
                                modifier = Modifier.testTag("nav_${item.route}")
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useRail) {
                    NavigationRail(containerColor = ObsidianCard) {
                        navItems.forEach { item ->
                            val selected = currentRoute == item.route
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateTab(item.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                                        contentDescription = item.label
                                    )
                                },
                                label = { Text(item.label) },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = ElectricCyan,
                                    selectedTextColor = ElectricCyan,
                                    indicatorColor = ElectricCyan.copy(alpha = 0.16f)
                                ),
                                modifier = Modifier.testTag("rail_${item.route}")
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    NavHost(
                        navController = navController,
                        startDestination = ROUTE_PILOT,
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 840.dp)
                    ) {
                        composable(ROUTE_PILOT) {
                            PilotConsoleScreen(viewModel = pilotViewModel)
                        }
                        composable(ROUTE_ROUTINES) {
                            RoutinesScreen(
                                viewModel = pilotViewModel,
                                onNavigateToPilot = { navigateTab(ROUTE_PILOT) }
                            )
                        }
                        composable(ROUTE_HUB) {
                            DeviceHubScreen(viewModel = pilotViewModel)
                        }
                        composable(ROUTE_LOG) {
                            LogProfileScreen(
                                viewModel = pilotViewModel,
                                onSignedOut = onSignedOut
                            )
                        }
                    }
                }
            }
        }
    }
}
