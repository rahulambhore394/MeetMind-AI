package com.developer_rahul.meetmind_ai.feature.meetings.presentation

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.developer_rahul.meetmind_ai.MeetMindApplication
import com.developer_rahul.meetmind_ai.core.designsystem.*
import com.developer_rahul.meetmind_ai.core.media.audio.AudioDeviceManager
import com.developer_rahul.meetmind_ai.core.ui.ViewModelFactory
import com.developer_rahul.meetmind_ai.core.ui.components.*
import com.developer_rahul.meetmind_ai.feature.meetingroom.presentation.AvatarPlaceholder
import com.developer_rahul.meetmind_ai.feature.meetings.domain.model.ParticipantStatus
import io.livekit.android.compose.ui.CameraPreview
import io.livekit.android.compose.ui.BarVisualizer
import io.livekit.android.room.track.CameraPosition

private val LiveKitDark = Color(0xFF111215)
private val LiveKitSurface = Color(0xFF1E2024)
private val LiveKitBorder = Color(0xFF2E323B)
private val LiveKitBlue = Color(0xFF2563EB)
private val LiveKitControlDark = Color(0xFF2A2D35)
private val LiveKitGreen = Color(0xFF10B981)
private val LiveKitRed = Color(0xFFEF4444)

@OptIn(ExperimentalMaterial3Api::class, io.livekit.android.annotations.Beta::class)
@Composable
fun PreJoinMeetingScreen(
    meetingId: String,
    onBack: () -> Unit,
    onJoin: (String) -> Unit,
    viewModel: MeetingViewModel = viewModel(factory = ViewModelFactory)
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsState()
    val meeting = uiState.selectedMeeting

    var hasCameraPermission by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        hasCameraPermission = permissions[Manifest.permission.CAMERA] == true
    }

    LaunchedEffect(Unit) {
        val hasCamera = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val hasAudio = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        hasCameraPermission = hasCamera
        if (!hasCamera || !hasAudio) {
            permissionLauncher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
        }
    }

    LaunchedEffect(meetingId) {
        viewModel.loadMeetingDetails(meetingId)
    }

    val preferences = remember(context) { com.developer_rahul.meetmind_ai.core.preferences.MeetMindPreferences.getInstance(context) }
    var isMicOn by remember { mutableStateOf(!preferences.muteMicOnJoin.value) }
    var isCameraOn by remember { mutableStateOf(!preferences.turnOffCameraOnJoin.value) }
    var isFrontCamera by remember { mutableStateOf(true) }

    val availableAudioDevices = remember(context) { AudioDeviceManager.getAvailableAudioDevices(context) }
    var selectedAudioDevice by remember { mutableStateOf(availableAudioDevices.firstOrNull() ?: "Speaker") }

    LaunchedEffect(selectedAudioDevice) {
        AudioDeviceManager.selectAudioDevice(context, selectedAudioDevice)
    }

    val meetingTitle = meeting?.title ?: "Live AI Meeting"
    val meetingCode = meeting?.meetingCode ?: "mm-${meetingId}"
    val joinedParticipantCount = uiState.participants.count { it.status == ParticipantStatus.JOINED }
    val participantStatusText = when (joinedParticipantCount) {
        0 -> "No one has joined yet"
        1 -> "1 person in this meeting"
        else -> "$joinedParticipantCount people in this meeting"
    }


    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Pre-Join Setup", style = Typography.titleLarge, color = Color.White, fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.bounceClick()) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                    }
                },
                actions = {
                    Surface(
                        shape = CircleShape,
                        color = LiveKitBlue.copy(alpha = 0.15f),
                        border = androidx.compose.foundation.BorderStroke(1.dp, LiveKitBlue.copy(alpha = 0.4f)),
                        modifier = Modifier.padding(end = 12.dp)
                    ) {
                        Text(
                            text = meetingCode,
                            style = Typography.labelMedium,
                            color = Color(0xFF60A5FA),
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = LiveKitDark)
            )
        },
        containerColor = LiveKitDark,
        bottomBar = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 16.dp)
                    .navigationBarsPadding()
            ) {
                val isRejoin = meeting?.hasJoinedBefore == true || meeting?.userParticipantStatus == "LEFT"
                val joinButtonText = if (isRejoin) "Re-join Meeting Now" else "Join Meeting Now"
                val resolvedId = meeting?.id?.takeIf { it > 0L } ?: meetingId.toLongOrNull()
                val isReady = resolvedId != null && !uiState.isLoadingDetails
                Button(
                    onClick = {
                        val targetId = resolvedId?.toString() ?: meetingId
                        onJoin(targetId)
                    },
                    enabled = isReady,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .bounceClick(),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = LiveKitBlue,
                        disabledContainerColor = LiveKitBorder
                    )
                ) {
                    Icon(Icons.Default.VideoCall, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        joinButtonText,
                        style = Typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
            }
        }
    ) { padding ->
        ResponsiveContainer(maxWidth = 560.dp) { layout ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(horizontal = layout.horizontalPadding)
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Spacer(modifier = Modifier.height(12.dp))
            
            // LiveKit Video Preview Card
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1.18f),
                shape = RoundedCornerShape(20.dp),
                color = LiveKitSurface,
                border = androidx.compose.foundation.BorderStroke(1.dp, LiveKitBorder)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (isCameraOn && hasCameraPermission) {
                        val cameraPosition = if (isFrontCamera) CameraPosition.FRONT else CameraPosition.BACK
                        CameraPreview(
                            cameraPosition = cameraPosition,
                            mirror = isFrontCamera,
                            modifier = Modifier.fillMaxSize()
                        )

                        // Top-Start Live Mic & Status Badge
                        Surface(
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(12.dp),
                            shape = RoundedCornerShape(8.dp),
                            color = Color.Black.copy(alpha = 0.65f)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val previewAmplitudes = remember(isMicOn) {
                                    if (isMicOn) floatArrayOf(0.4f, 0.8f, 0.5f, 0.9f) else floatArrayOf(0f, 0f, 0f, 0f)
                                }
                                BarVisualizer(
                                    amplitudes = previewAmplitudes,
                                    modifier = Modifier.width(18.dp).height(10.dp),
                                    brush = androidx.compose.ui.graphics.SolidColor(if (isMicOn) LiveKitGreen else LiveKitRed),
                                    barWidth = 3.dp
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    if (isMicOn) "Mic Live" else "Muted",
                                    style = Typography.labelSmall,
                                    color = Color.White,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }

                        // Top-End Camera Flip Button
                        IconButton(
                            onClick = {
                                isFrontCamera = !isFrontCamera
                                Toast.makeText(context, if (isFrontCamera) "Front Camera Selected" else "Rear Camera Selected", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(12.dp)
                                .size(36.dp)
                                .background(Color.Black.copy(alpha = 0.6f), CircleShape)
                                .bounceClick()
                        ) {
                            Icon(Icons.Default.Cameraswitch, contentDescription = "Flip Camera", tint = Color.White, modifier = Modifier.size(18.dp))
                        }
                    } else {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(60.dp)
                                    .background(LiveKitRed.copy(alpha = 0.15f), CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.VideocamOff, contentDescription = null, tint = LiveKitRed, modifier = Modifier.size(28.dp))
                            }
                            Spacer(Modifier.height(10.dp))
                            Text("Camera is Off", style = Typography.titleMedium, color = Color.White, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(4.dp))
                            Text("Participants will see your avatar", style = Typography.bodySmall, color = Color(0xFF94A3B8))
                        }
                    }
                    
                    // LiveKit Floating Controls Dock (Mic & Camera Toggles)
                    Surface(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 16.dp),
                        shape = RoundedCornerShape(32.dp),
                        color = Color(0xE61E2025),
                        border = androidx.compose.foundation.BorderStroke(1.dp, LiveKitBorder)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // Mic Button
                            Surface(
                                onClick = {
                                    isMicOn = !isMicOn
                                    Toast.makeText(context, if (isMicOn) "Microphone Unmuted" else "Microphone Muted", Toast.LENGTH_SHORT).show()
                                },
                                shape = CircleShape,
                                color = if (isMicOn) LiveKitControlDark else LiveKitRed,
                                modifier = Modifier.size(42.dp).bounceClick()
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        if (isMicOn) Icons.Default.Mic else Icons.Default.MicOff,
                                        contentDescription = "Mic Toggle",
                                        tint = Color.White,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }

                            Box(modifier = Modifier.width(1.dp).height(24.dp).background(LiveKitBorder))

                            // Camera Button
                            Surface(
                                onClick = {
                                    isCameraOn = !isCameraOn
                                    Toast.makeText(context, if (isCameraOn) "Camera Enabled" else "Camera Disabled", Toast.LENGTH_SHORT).show()
                                },
                                shape = CircleShape,
                                color = if (isCameraOn) LiveKitControlDark else LiveKitRed,
                                modifier = Modifier.size(42.dp).bounceClick()
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        if (isCameraOn) Icons.Default.Videocam else Icons.Default.VideocamOff,
                                        contentDescription = "Camera Toggle",
                                        tint = Color.White,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
            
            Spacer(modifier = Modifier.height(16.dp))
            
            // Audio Output Device Selector Section (LiveKit Meet Style)
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = LiveKitSurface,
                border = androidx.compose.foundation.BorderStroke(1.dp, LiveKitBorder)
            ) {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = when(selectedAudioDevice) {
                                    "Headset" -> Icons.Default.Headset
                                    "Bluetooth" -> Icons.Default.Bluetooth
                                    "Earpiece" -> Icons.Default.PhoneInTalk
                                    else -> Icons.Default.VolumeUp
                                },
                                contentDescription = null,
                                tint = Color(0xFF60A5FA),
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Text("Audio Output", style = Typography.bodyMedium, color = Color.White, fontWeight = FontWeight.SemiBold)
                        }

                        // Live Mic Audio Meter Status (Pre-built LiveKit BarVisualizer)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val micAmplitudes = remember(isMicOn) {
                                if (isMicOn) floatArrayOf(0.3f, 0.7f, 1.0f, 0.6f, 0.4f) else floatArrayOf(0f, 0f, 0f, 0f, 0f)
                            }
                            BarVisualizer(
                                amplitudes = micAmplitudes,
                                modifier = Modifier.width(30.dp).height(12.dp),
                                brush = androidx.compose.ui.graphics.SolidColor(if (isMicOn) LiveKitGreen else LiveKitRed),
                                barWidth = 3.dp
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (isMicOn) "Mic Active" else "Muted",
                                style = Typography.labelSmall,
                                color = if (isMicOn) LiveKitGreen else LiveKitRed,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Spacer(Modifier.height(12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        availableAudioDevices.forEach { device ->
                            AudioChip(
                                label = device,
                                isSelected = selectedAudioDevice == device,
                                onClick = {
                                    selectedAudioDevice = device
                                    Toast.makeText(context, "Audio Output: $device", Toast.LENGTH_SHORT).show()
                                }
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Meeting Details Info Card (LiveKit Meet Style)
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = LiveKitSurface,
                border = androidx.compose.foundation.BorderStroke(1.dp, LiveKitBorder)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("Ready to join?", style = Typography.labelMedium, color = Color(0xFF94A3B8), fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        meetingTitle,
                        style = Typography.titleMedium,
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center
                    )

                    Spacer(modifier = Modifier.height(12.dp))
                    HorizontalDivider(color = LiveKitBorder)
                    Spacer(modifier = Modifier.height(12.dp))
                    
                    // Participants Counter Banner
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .background(if (joinedParticipantCount > 0) LiveKitGreen else Color(0xFF94A3B8), CircleShape)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            participantStatusText,
                            style = Typography.bodyMedium,
                            color = if (joinedParticipantCount > 0) LiveKitGreen else Color(0xFF94A3B8),
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
        }
    }
}

@Composable
fun PreJoinControlButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    isActive: Boolean,
    activeColor: Color,
    inactiveColor: Color,
    label: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .clickable { onClick() }
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            modifier = Modifier.size(36.dp),
            shape = CircleShape,
            color = if (isActive) activeColor.copy(alpha = 0.25f) else inactiveColor.copy(alpha = 0.25f),
            border = androidx.compose.foundation.BorderStroke(1.dp, if (isActive) activeColor else inactiveColor)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    icon, 
                    contentDescription = label, 
                    tint = if (isActive) activeColor else inactiveColor, 
                    modifier = Modifier.size(18.dp)
                )
            }
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            label,
            style = Typography.labelMedium,
            color = Color.White,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun AudioChip(
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = if (isSelected) LiveKitBlue else LiveKitControlDark,
        border = androidx.compose.foundation.BorderStroke(1.dp, if (isSelected) LiveKitBlue else LiveKitBorder),
        modifier = Modifier.bounceClick()
    ) {
        Text(
            text = label,
            style = Typography.labelSmall,
            color = if (isSelected) Color.White else Color(0xFF94A3B8),
            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
        )
    }
}
