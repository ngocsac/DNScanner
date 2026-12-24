package com.example.docscan.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.docscan.model.ScanFilterMode
import com.example.docscan.model.ScanPreferences
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    preferences: ScanPreferences,
    onUpdate: (ScanPreferences) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text("Cài đặt xử lý DocScan", style = MaterialTheme.typography.titleLarge)

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Bộ lọc mặc định", style = MaterialTheme.typography.titleSmall)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ScanFilterMode.entries.forEach { mode ->
                        FilterChip(
                            selected = preferences.defaultFilter == mode,
                            onClick = { onUpdate(preferences.copy(defaultFilter = mode)) },
                            label = { Text(mode.labelVi) }
                        )
                    }
                }
            }

            SettingToggleRow(
                title = "Tự nhận diện & cắt phẳng mép giấy",
                subtitle = "Dùng ảnh nhỏ để dò mép nhanh, cắt từ ảnh gốc",
                checked = preferences.defaultAutoFlatten,
                onChecked = { onUpdate(preferences.copy(defaultAutoFlatten = it)) }
            )

            SettingToggleRow(
                title = "Căn chuẩn khổ giấy A4",
                subtitle = "Đồng nhất kích thước khi xuất nhiều trang",
                checked = preferences.defaultForceA4,
                onChecked = { onUpdate(preferences.copy(defaultForceA4 = it)) }
            )

            SettingToggleRow(
                title = "Tự động chụp khi khóa 4 góc",
                subtitle = "Trong chế độ CameraX",
                checked = preferences.autoCaptureEnabled,
                onChecked = { onUpdate(preferences.copy(autoCaptureEnabled = it)) }
            )

            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Chất lượng JPEG", style = MaterialTheme.typography.titleSmall)
                    Text("${preferences.jpegQuality}%", style = MaterialTheme.typography.labelSmall)
                }
                Slider(
                    value = preferences.jpegQuality.toFloat(),
                    onValueChange = { onUpdate(preferences.copy(jpegQuality = it.roundToInt().coerceIn(65, 96))) },
                    valueRange = 65f..96f
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Số tác vụ xử lý nền đồng thời", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    listOf(1 to "1 tác vụ (Tiết kiệm RAM)", 2 to "2 tác vụ (Khuyến nghị)").forEach { (count, label) ->
                        FilterChip(
                            selected = preferences.maxConcurrency == count,
                            onClick = { onUpdate(preferences.copy(maxConcurrency = count)) },
                            label = { Text(label) }
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onChecked: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChecked)
    }
}
