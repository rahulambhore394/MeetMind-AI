@file:OptIn(io.livekit.android.annotations.Beta::class)
package com.developer_rahul.meetmind_ai.feature.meetings.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.ScreenShare
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.developer_rahul.meetmind_ai.core.designsystem.*
import com.developer_rahul.meetmind_ai.core.ui.components.*
import io.livekit.android.annotations.Beta
import io.livekit.android.compose.ui.BarVisualizer

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MeetingPermissionsScreen(
    onBack: () -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Permissions", style = Typography.titleLarge, color = TextPrimary) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, null, tint = TextPrimary)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = BackgroundSurface)
            )
        },
        containerColor = BackgroundSurface
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = PaddingValues(vertical = 24.dp)
        ) {
            item {
                SectionHeader(title = "Participant Permissions")
                MeetMindCard {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        PermissionToggle(
                            title = "Allow Camera",
                            description = "Participants can share video",
                            isChecked = true,
                            icon = Icons.Default.Videocam,
                            color = ElectricIndigo
                        )
                        HorizontalDivider(color = BorderColor.copy(alpha = 0.5f), modifier = Modifier.padding(vertical = 4.dp))
                        PermissionToggle(
                            title = "Allow Microphone",
                            description = "Participants can speak",
                            isChecked = true,
                            icon = Icons.Default.Mic,
                            color = NeonCyan,
                            isMicPermission = true
                        )
                        HorizontalDivider(color = BorderColor.copy(alpha = 0.5f), modifier = Modifier.padding(vertical = 4.dp))
                        PermissionToggle(
                            title = "Allow Screen Sharing",
                            description = "Participants can present",
                            isChecked = false,
                            icon = Icons.Default.ScreenShare,
                            color = EmeraldGreen
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun PermissionToggle(
    title: String,
    description: String,
    isChecked: Boolean,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    color: androidx.compose.ui.graphics.Color,
    isMicPermission: Boolean = false
) {
    var checked by remember { mutableStateOf(isChecked) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(modifier = Modifier.size(40.dp), shape = MaterialTheme.shapes.medium, color = color.copy(alpha = 0.1f)) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(icon, null, tint = color, modifier = Modifier.size(20.dp))
                }
            }
            Spacer(Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = Typography.titleSmall, color = TextPrimary)
                Text(description, style = Typography.bodySmall, color = TextSecondary)
            }
            Switch(
                checked = checked,
                onCheckedChange = { checked = it },
                colors = SwitchDefaults.colors(checkedTrackColor = ElectricIndigo)
            )
        }

        if (isMicPermission && checked) {
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 56.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(color.copy(alpha = 0.08f))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    "Live Mic Amplitude Meter",
                    style = Typography.labelSmall.copy(fontSize = 11.sp),
                    color = color,
                    fontWeight = FontWeight.Medium
                )
                BarVisualizer(
                    amplitudes = floatArrayOf(0.2f, 0.65f, 0.45f, 0.85f, 0.7f, 0.35f, 0.9f, 0.4f),
                    modifier = Modifier
                        .width(52.dp)
                        .height(14.dp),
                    brush = Brush.horizontalGradient(listOf(color, ElectricIndigo)),
                    barWidth = 2.dp,
                    minHeight = 3f,
                    maxHeight = 14f
                )
            }
        }
    }
}
