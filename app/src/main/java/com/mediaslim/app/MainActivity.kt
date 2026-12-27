package com.mediaslim.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val db = HistoryDb(this)
        setContent {
            MaterialTheme {
                MediaSlimScreen(
                    db = db,
                    onKeepScreenOn = { keep ->
                        if (keep) {
                            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        } else {
                            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        }
                    }
                )
            }
        }
    }
}

@Composable
private fun MediaSlimScreen(
    db: HistoryDb,
    onKeepScreenOn: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var hasAccess by remember { mutableStateOf(hasAllFilesAccess()) }
    var entries by remember { mutableStateOf<List<MediaEntry>>(emptyList()) }
    var isScanning by remember { mutableStateOf(false) }
    var isCompressing by remember { mutableStateOf(false) }
    var skippedRemembered by remember { mutableIntStateOf(0) }
    var statusText by remember { mutableStateOf("Sẵn sàng quét kho ảnh & video") }
    var progressCurrent by remember { mutableIntStateOf(0) }
    var progressTotal by remember { mutableIntStateOf(0) }
    var sessionSavedBytes by remember { mutableLongStateOf(0L) }

    var minPhotoMb by remember { mutableStateOf(1.5) }
    var minVideoMb by remember { mutableStateOf(20.0) }

    var rememberedCount by remember { mutableIntStateOf(db.totalRemembered()) }
    var totalSavedBytes by remember { mutableLongStateOf(db.stats().second) }

    fun refreshStats() {
        rememberedCount = db.totalRemembered()
        totalSavedBytes = db.stats().second
    }

    LaunchedEffect(Unit) {
        hasAccess = hasAllFilesAccess()
    }

    Scaffold { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
        ) {
            Text(
                text = "MediaSlim",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Nén tại chỗ • Giữ nguyên đường dẫn, EXIF & ngày chụp • Video → 1080p 24fps",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(Modifier.height(12.dp))

            // Memory ledger summary
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "Đã ghi nhớ: $rememberedCount file",
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Tổng đã giảm: ${formatBytes(totalSavedBytes)}",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    if (!isCompressing && rememberedCount > 0) {
                        TextButton(onClick = {
                            db.clearAll()
                            refreshStats()
                            statusText = "Đã xóa lịch sử ghi nhớ"
                        }) {
                            Text("Xóa lịch sử")
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            if (!hasAccess) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = "Cần quyền Quản lý tất cả tệp để ghi đè đúng file gốc và giữ nguyên ngày sửa file.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = {
                                val intent = Intent(
                                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                    Uri.parse("package:${context.packageName}")
                                )
                                context.startActivity(intent)
                            }) {
                                Text("Cấp quyền")
                            }
                            OutlinedButton(onClick = { hasAccess = hasAllFilesAccess() }) {
                                Text("Kiểm tra lại")
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }

            // Threshold filters
            Text("Chỉ hiện file lớn hơn:", style = MaterialTheme.typography.labelMedium)
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(vertical = 4.dp)
            ) {
                listOf(1.0, 1.5, 3.0).forEach { mb ->
                    FilterChip(
                        selected = minPhotoMb == mb,
                        onClick = { minPhotoMb = mb },
                        label = { Text("Ảnh >${mb}MB") },
                        enabled = !isScanning && !isCompressing
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(10.0, 20.0, 50.0).forEach { mb ->
                    FilterChip(
                        selected = minVideoMb == mb,
                        onClick = { minVideoMb = mb },
                        label = { Text("Video >${mb.toInt()}MB") },
                        enabled = !isScanning && !isCompressing
                    )
                }
            }

            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    modifier = Modifier.weight(1f),
                    enabled = hasAccess && !isScanning && !isCompressing,
                    onClick = {
                        scope.launch {
                            isScanning = true
                            statusText = "Đang quét DCIM, Pictures, Movies..."
                            val (found, skipped) = MediaCompressor.scanMedia(
                                db = db,
                                minPhotoBytes = (minPhotoMb * 1024 * 1024).toLong(),
                                minVideoBytes = (minVideoMb * 1024 * 1024).toLong()
                            )
                            entries = found
                            skippedRemembered = skipped
                            val totalMb = formatBytes(found.sumOf { it.sizeBytes })
                            statusText = "Tìm thấy ${found.size} file ($totalMb) • Bỏ qua $skipped file đã nhớ"
                            isScanning = false
                        }
                    }
                ) {
                    Text(if (isScanning) "Đang quét..." else "Quét kho ảnh/video")
                }

                if (entries.isNotEmpty() && !isCompressing) {
                    OutlinedButton(onClick = {
                        val allSelected = entries.all { it.selected }
                        entries = entries.map { it.copy(selected = !allSelected) }
                    }) {
                        Text(if (entries.all { it.selected }) "Bỏ chọn" else "Chọn hết")
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            Text(statusText, style = MaterialTheme.typography.bodySmall)

            if (isCompressing && progressTotal > 0) {
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { progressCurrent.toFloat() / progressTotal.toFloat() },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Spacer(Modifier.height(8.dp))

            // Candidate list
            LazyColumn(modifier = Modifier.weight(1f)) {
                itemsIndexed(entries, key = { _, item -> item.file.absolutePath }) { idx, item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = item.selected,
                            enabled = !isCompressing,
                            onCheckedChange = { checked ->
                                entries = entries.toMutableList().also { list ->
                                    list[idx] = item.copy(selected = checked)
                                }
                            }
                        )
                        Spacer(Modifier.width(4.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = item.file.name,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "${if (item.kind == MediaKind.VIDEO) "VIDEO 1080p/24" else "ẢNH"} • ${item.file.parentFile?.name.orEmpty()}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            text = formatBytes(item.sizeBytes),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            val selectedEntries = entries.filter { it.selected }
            Spacer(Modifier.height(8.dp))
            Button(
                modifier = Modifier.fillMaxWidth(),
                enabled = hasAccess && selectedEntries.isNotEmpty() && !isScanning && !isCompressing,
                onClick = {
                    scope.launch {
                        isCompressing = true
                        onKeepScreenOn(true)
                        sessionSavedBytes = 0L
                        progressCurrent = 0
                        progressTotal = selectedEntries.size
                        var okCount = 0
                        var skipCount = 0
                        var failCount = 0
                        val donePaths = mutableSetOf<String>()

                        for (entry in selectedEntries) {
                            statusText = "Đang nén ${progressCurrent + 1}/$progressTotal: ${entry.file.name}"
                            when (val outcome = MediaCompressor.compressInPlace(context, entry, db)) {
                                is CompressOutcome.Compressed -> {
                                    okCount++
                                    sessionSavedBytes += outcome.savedBytes
                                    donePaths += entry.file.absolutePath
                                }
                                is CompressOutcome.Skipped -> {
                                    skipCount++
                                    donePaths += entry.file.absolutePath
                                }
                                is CompressOutcome.Failed -> {
                                    failCount++
                                }
                            }
                            progressCurrent++
                            refreshStats()
                        }

                        entries = entries.filterNot { it.file.absolutePath in donePaths }
                        statusText = "Xong: nén $okCount (giảm ${formatBytes(sessionSavedBytes)}), bỏ qua $skipCount, lỗi $failCount"
                        isCompressing = false
                        onKeepScreenOn(false)
                    }
                }
            ) {
                Text(
                    if (isCompressing) {
                        "Đang nén $progressCurrent/$progressTotal..."
                    } else {
                        "Nén ${selectedEntries.size} file đã chọn (${formatBytes(selectedEntries.sumOf { it.sizeBytes })})"
                    }
                )
            }
        }
    }
}

private fun hasAllFilesAccess(): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Environment.isExternalStorageManager()
    } else {
        true
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 MB"
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1024.0) {
        String.format(Locale.US, "%.2f GB", mb / 1024.0)
    } else {
        String.format(Locale.US, "%.1f MB", mb)
    }
}
