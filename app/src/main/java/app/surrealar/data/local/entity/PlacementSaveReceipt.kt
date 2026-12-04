package app.surrealar.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/** Minimal durable commit evidence. No surveyed position or model data is duplicated. */
@Entity(tableName = "placement_save_receipts")
data class PlacementSaveReceipt(
    @PrimaryKey val operationId: String,
    val coordinateId: String,
    val committedRevision: Long,
    // Null is legacy evidence; never infer its generation or automatically retire it.
    val databaseGeneration: String? = null,
)
