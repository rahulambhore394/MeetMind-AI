package com.developer_rahul.meetmind_ai

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.rememberNavController
import com.developer_rahul.meetmind_ai.core.designsystem.MeetMindTheme
import com.developer_rahul.meetmind_ai.core.navigation.AppNavigation
import com.developer_rahul.meetmind_ai.core.navigation.Screen
import com.developer_rahul.meetmind_ai.core.notifications.PushTokenRegistrar
import com.developer_rahul.meetmind_ai.core.preferences.MeetMindPreferences
import com.developer_rahul.meetmind_ai.core.security.AppLockManager
import com.developer_rahul.meetmind_ai.core.security.AppLockPolicy
import com.developer_rahul.meetmind_ai.core.security.AppLockScreen
import com.developer_rahul.meetmind_ai.core.ui.ViewModelFactory
import kotlinx.coroutines.launch

class MainActivity : FragmentActivity() {

    private val lockedState = mutableStateOf(false)
    private val lockMessageState = mutableStateOf<String?>(null)
    // Observed by Compose so a notification tap that re-delivers the intent while the
    // activity is already running still navigates.
    private val currentIntent = mutableStateOf<Intent?>(null)
    private var authenticatedThisSession = false
    private var authenticationInFlight = false
    private var notificationPermissionRequested = false
    private var pushRegistrationAttempted = false

    private val preferences: MeetMindPreferences by lazy { MeetMindPreferences.getInstance(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        currentIntent.value = intent
        setContent {
            // Settings > Appearance > Theme drives the app colour scheme.
            val themePreference by preferences.theme.collectAsState()
            val useDarkTheme = when (themePreference) {
                "Light" -> false
                "System Default" -> isSystemInDarkTheme()
                else -> true
            }

            MeetMindTheme(darkTheme = useDarkTheme) {
                if (lockedState.value) {
                    AppLockScreen(
                        errorMessage = lockMessageState.value,
                        onUnlock = { requestUnlock() }
                    )
                    return@MeetMindTheme
                }

                val navController = rememberNavController()
                val viewModel: MainViewModel = viewModel(factory = ViewModelFactory)

                // Handle Notification & Deep Link Intents
                LaunchedEffect(currentIntent.value) {
                    val intent = currentIntent.value ?: return@LaunchedEffect
                    // 1. Deep Link URI processing
                    val uri = intent.data
                    if (uri != null) {
                        val scheme = uri.scheme
                        val host = uri.host
                        val path = uri.path

                        var extractedCode: String? = null
                        if (scheme == "meetmind") {
                            if (host == "invite" || host == "join") {
                                extractedCode = uri.pathSegments?.firstOrNull() ?: uri.lastPathSegment
                            } else if (path != null) {
                                extractedCode = uri.lastPathSegment
                            }
                        } else if (scheme == "https" || scheme == "http") {
                            if (path != null && (path.contains("/invite/") || path.contains("/join/"))) {
                                extractedCode = uri.lastPathSegment
                            } else {
                                extractedCode = uri.getQueryParameter("code")
                            }
                        }

                        if (!extractedCode.isNullOrBlank()) {
                            navController.navigate(Screen.MeetingInvitation.createRoute(extractedCode))
                            currentIntent.value = null
                            intent.data = null
                            return@LaunchedEffect
                        }
                    }

                    // 2. Push Notification Extras
                    val meetingId = intent.getStringExtra("meetingId")
                    val type = intent.getStringExtra("type")
                    if (meetingId != null && meetingId.isNotBlank()) {
                        when (type) {
                            "MEETING_STARTED" -> navController.navigate(Screen.LiveMeeting.createRoute(meetingId))
                            "MEETING_INVITATION" -> navController.navigate(Screen.MeetingInvitation.createRoute(meetingId))
                            "MEETING_REMINDER" -> navController.navigate(Screen.MeetingDetails.createRoute(meetingId))
                            "AI_SUMMARY_READY" -> navController.navigate(Screen.MeetingIntelligence.createRoute(meetingId))
                            "TRANSCRIPT_READY" -> navController.navigate(Screen.Transcript.createRoute(meetingId))
                            "REPRESENTATIVE_REPORT_READY" -> {
                                val repId = intent.getStringExtra("representativeId")
                                if (repId != null) {
                                    val mId = try { java.lang.Long.parseLong(meetingId) } catch (e: Exception) { -1L }
                                    val rId = try { java.lang.Long.parseLong(repId) } catch (e: Exception) { -1L }
                                    navController.navigate(Screen.RepresentativeReport.createRoute(mId, rId))
                                } else {
                                    navController.navigate(Screen.AiRepresentativeDetails.createRoute(meetingId))
                                }
                            }
                            else -> navController.navigate(Screen.Notifications.route)
                        }
                    } else if (type != null) {
                        navController.navigate(Screen.Notifications.route)
                    }

                    // The intent has been consumed: drop it so an activity recreation
                    // (rotation, process restore) does not navigate a second time.
                    currentIntent.value = null
                }

                // Session expiry: the server rejected the token, so show the dedicated
                // session-expired screen instead of dumping the user on the welcome screen.
                LaunchedEffect(Unit) {
                    viewModel.unauthorizedEvent.collect {
                        navController.navigate(Screen.SessionExpired.route) {
                            popUpTo(0)
                        }
                    }
                }

                AppNavigation(navController = navController)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        applyAppLock()
        requestNotificationPermissionIfNeeded()
        registerForPushIfAuthenticated()
    }

    override fun onStop() {
        super.onStop()
        // Re-arm the lock when the app leaves the foreground, mirroring the
        // "Lock app when minimized" setting. Skipped while the system authentication
        // UI is on screen, which also stops this activity.
        if (!authenticationInFlight && AppLockPolicy.isEnabled(
                preferences.passcodeLockEnabled.value,
                preferences.biometricAuthEnabled.value
            )
        ) {
            authenticatedThisSession = false
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        currentIntent.value = intent
    }

    private fun applyAppLock() {
        val lockEnabled = AppLockPolicy.isEnabled(
            preferences.passcodeLockEnabled.value,
            preferences.biometricAuthEnabled.value
        )

        if (AppLockPolicy.shouldLock(lockEnabled, authenticatedThisSession)) {
            lockedState.value = true
            requestUnlock()
        } else {
            lockedState.value = false
            lockMessageState.value = null
        }
    }

    private fun requestUnlock() {
        if (authenticationInFlight) return

        if (!AppLockManager.canAuthenticate(this, preferences)) {
            // Never trap the user behind a lock the device cannot satisfy: fail open and
            // clear the switch so the next launch does not retry.
            Log.w("MainActivity", "App lock unavailable on this device — disabling it")
            preferences.setPasscodeLockEnabled(false)
            preferences.setBiometricAuthEnabled(false)
            authenticatedThisSession = true
            lockedState.value = false
            lockMessageState.value = null
            return
        }

        authenticationInFlight = true
        AppLockManager.prompt(
            activity = this,
            prefs = preferences,
            onUnlocked = {
                authenticationInFlight = false
                authenticatedThisSession = true
                lockedState.value = false
                lockMessageState.value = null
            },
            onFailure = { message ->
                authenticationInFlight = false
                lockMessageState.value = message
                lockedState.value = true
            }
        )
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (notificationPermissionRequested) return
        // Only ask once the user is signed in; the permission is meaningless on the
        // welcome/onboarding screens and asking early hurts opt-in rates.
        if (!hasSession()) return

        notificationPermissionRequested = true
        if (ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                REQUEST_NOTIFICATIONS
            )
        }
    }

    private fun registerForPushIfAuthenticated() {
        if (!hasSession()) return
        // One registration per process is enough: FCM rotates the token itself and
        // FirebaseMessagingService.onNewToken covers that case.
        if (pushRegistrationAttempted) return
        pushRegistrationAttempted = true
        val container = (application as MeetMindApplication).container
        lifecycleScope.launch {
            PushTokenRegistrar.registerIfAvailable(this@MainActivity, container.notificationRepository)
        }
    }

    private fun hasSession(): Boolean =
        (application as MeetMindApplication).container.tokenProvider.hasToken()

    companion object {
        private const val REQUEST_NOTIFICATIONS = 1001
    }
}
