package de.mightycoco.fm1flasher

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

enum class FlashRegion {
    BOOTLOADER, FIRMWARE, DATA, USER_DATA, RESERVED, UNKNOWN
}

enum class FlashSectorStatus {
    UNTOUCHED, READING, READ, ERASE_PENDING, ERASING, WRITE_PENDING, WRITING, VERIFYING, VERIFIED, FAILED
}

data class FlashSector(
    val index: Int,
    val region: FlashRegion,
    val status: FlashSectorStatus = FlashSectorStatus.UNTOUCHED
)

data class FlashProgress(
    val operation: String,
    val phase: String,
    val currentSector: Int?,
    val completedSectors: Int,
    val totalSectors: Int
) {
    val percent: Int
        get() = if (totalSectors <= 0) 0 else
            ((completedSectors.coerceIn(0, totalSectors) * 100f) / totalSectors).toInt()
}

data class FlashMapSnapshot(
    val chipName: String,
    val capacityBytes: Long,
    val sectorSizeBytes: Int,
    val sectors: List<FlashSector>,
    val progress: FlashProgress? = null,
    val savedAtMillis: Long? = null,
    val bootloaderInfo: BootloaderInfo? = null
)

@Composable
fun FlashMapPanel(snapshot: FlashMapSnapshot?) {
    if (snapshot == null) return
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Flash sectors", fontWeight = FontWeight.SemiBold)
                if (snapshot.savedAtMillis != null) {
                    Text("Saved map · stale", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                }
                Spacer(Modifier.weight(1f))
                snapshot.progress?.let { progress ->
                    Text(
                        "${progress.percent}%",
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            Text(
                "${snapshot.chipName} · ${formatFlashBytes(snapshot.capacityBytes)} · ${snapshot.sectors.size} × ${snapshot.sectorSizeBytes / 1024} KiB",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall
            )
            snapshot.bootloaderInfo?.let { info ->
                Text("Bootloader · " + info.displayName,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelSmall)
            }
            LazyVerticalGrid(
                columns = GridCells.Fixed(16),
                modifier = Modifier.fillMaxWidth().height(224.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                userScrollEnabled = false
            ) {
                items(snapshot.sectors, key = { it.index }) { sector ->
                    val color = when (sector.status) {
                        FlashSectorStatus.READING, FlashSectorStatus.ERASING, FlashSectorStatus.WRITING, FlashSectorStatus.VERIFYING -> MaterialTheme.colorScheme.tertiary
                FlashSectorStatus.READ -> MaterialTheme.colorScheme.secondary
                        FlashSectorStatus.VERIFIED -> MaterialTheme.colorScheme.primary
                        FlashSectorStatus.FAILED -> MaterialTheme.colorScheme.error
                        FlashSectorStatus.ERASE_PENDING, FlashSectorStatus.WRITE_PENDING -> MaterialTheme.colorScheme.secondary
                        FlashSectorStatus.UNTOUCHED -> flashRegionColor(sector.region)
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(12.dp)
                            .background(color, RoundedCornerShape(2.dp))
                    )
                }
            }
            snapshot.progress?.let { progress ->
                Text(
                    progress.currentSector?.let {
                        "${progress.phase} · sector 0x${(it * snapshot.sectorSizeBytes).toString(16).uppercase().padStart(5, '0')} · ${progress.completedSectors}/${progress.totalSectors}"
                    } ?: "${progress.phase} · ${progress.completedSectors}/${progress.totalSectors} sectors",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelSmall
                )
                androidx.compose.material3.LinearProgressIndicator(
                    progress = { progress.percent / 100f },
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                FlashLegend("Boot", flashRegionColor(FlashRegion.BOOTLOADER))
                FlashLegend("Firmware", flashRegionColor(FlashRegion.FIRMWARE))
                FlashLegend("Data", flashRegionColor(FlashRegion.DATA))
                FlashLegend("Reserved", flashRegionColor(FlashRegion.RESERVED))
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                FlashLegend("Reading", MaterialTheme.colorScheme.tertiary)
                FlashLegend("Read", MaterialTheme.colorScheme.secondary)
                FlashLegend("Verified", MaterialTheme.colorScheme.primary)
                FlashLegend("Failed", MaterialTheme.colorScheme.error)
            }
        }
    }
}

private fun flashRegionColor(region: FlashRegion): Color = when (region) {
    FlashRegion.BOOTLOADER -> Color(0xFF64748B)
    FlashRegion.FIRMWARE -> Color(0xFF3977D5)
    FlashRegion.DATA -> Color(0xFFD18A32)
    FlashRegion.USER_DATA -> Color(0xFF159A83)
    FlashRegion.RESERVED -> Color(0xFF766B8C)
    FlashRegion.UNKNOWN -> Color(0xFF484552)
}

@Composable
private fun FlashLegend(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.size(9.dp).background(color, RoundedCornerShape(2.dp)))
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
    }
}

private fun formatFlashBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> "${bytes / (1024L * 1024L)} MiB"
    bytes >= 1024L -> "${bytes / 1024L} KiB"
    else -> "${bytes} B"
}
