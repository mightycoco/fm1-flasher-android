package de.mightycoco.fm1flasher

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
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

enum class FlashRegion(val label: String, val color: Color) {
    BOOTLOADER("Bootloader", Color(0xFF64748B)),
    FIRMWARE("Firmware", Color(0xFF3977D5)),
    DATA("Data", Color(0xFFD18A32)),
    USER_DATA("User data", Color(0xFF159A83)),
    RESERVED("Reserved", Color(0xFF766B8C)),
    UNKNOWN("Unknown", Color(0xFF484552))
}

enum class FlashSectorStatus {
    UNTOUCHED, ERASE_PENDING, ERASING, WRITE_PENDING, WRITING, VERIFYING, VERIFIED, FAILED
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
    val progress: FlashProgress? = null
)

@Composable
fun FlashMapPanel(snapshot: FlashMapSnapshot?) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("Flash map", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            if (snapshot == null) {
                Text(
                    "Flash layout has not been read. Sector positions and region boundaries will appear here only after the device's flash geometry and contents have been identified.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "The map is designed for up to 256 individually visible sectors in a 16 × 16 grid. The actual sector count and layout will come from the connected device, not from assumptions.",
                    color = MaterialTheme.colorScheme.outline,
                    style = MaterialTheme.typography.labelSmall
                )
                return@Column
            }

            Text(
                "${snapshot.chipName} · ${formatFlashBytes(snapshot.capacityBytes)} · ${snapshot.sectorSizeBytes} B sectors · ${snapshot.sectors.size} sectors",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall
            )

            LazyVerticalGrid(
                columns = GridCells.Fixed(16),
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(3.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                items(snapshot.sectors, key = { it.index }) { sector ->
                    val color = when (sector.status) {
                        FlashSectorStatus.ERASING, FlashSectorStatus.WRITING, FlashSectorStatus.VERIFYING -> MaterialTheme.colorScheme.tertiary
                        FlashSectorStatus.VERIFIED -> MaterialTheme.colorScheme.primary
                        FlashSectorStatus.FAILED -> MaterialTheme.colorScheme.error
                        FlashSectorStatus.ERASE_PENDING, FlashSectorStatus.WRITE_PENDING -> MaterialTheme.colorScheme.secondary
                        FlashSectorStatus.UNTOUCHED -> sector.region.color
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(color, RoundedCornerShape(3.dp))
                            .padding(vertical = 5.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            sector.index.toString(16).uppercase().padStart(2, '0'),
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    FlashLegend(FlashRegion.BOOTLOADER.label, FlashRegion.BOOTLOADER.color)
                    FlashLegend(FlashRegion.FIRMWARE.label, FlashRegion.FIRMWARE.color)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    FlashLegend(FlashRegion.DATA.label, FlashRegion.DATA.color)
                    FlashLegend(FlashRegion.USER_DATA.label, FlashRegion.USER_DATA.color)
                    FlashLegend(FlashRegion.RESERVED.label, FlashRegion.RESERVED.color)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    FlashLegend("Active", MaterialTheme.colorScheme.tertiary)
                    FlashLegend("Verified", MaterialTheme.colorScheme.primary)
                    FlashLegend("Error", MaterialTheme.colorScheme.error)
                }
            }

            snapshot.progress?.let { progress ->
                Text(
                    "${progress.operation} · ${progress.phase}",
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    progress.currentSector?.let { "Current sector: 0x${it.toString(16).uppercase()} · ${progress.completedSectors}/${progress.totalSectors} complete" }
                        ?: "${progress.completedSectors}/${progress.totalSectors} sectors complete",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall
                )
                androidx.compose.material3.LinearProgressIndicator(
                    progress = { progress.percent / 100f },
                    modifier = Modifier.fillMaxWidth()
                )
                Text("${progress.percent}%", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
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
