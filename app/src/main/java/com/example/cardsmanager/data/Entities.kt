package com.example.cardsmanager.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.TypeConverters
import java.util.UUID

enum class CardStatus {
    AVAILABLE,
    ISSUED,
    TRASH
}

@Entity(
    tableName = "categories",
    indices = [Index(value = ["stableId"], unique = true)]
)
data class CategoryEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val name: String,
    val colorArgb: Int = 0xFF2563EB.toInt(),
    val sortOrder: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
    @ColumnInfo(defaultValue = "''")
    val stableId: String = UUID.randomUUID().toString().lowercase()
)

@Entity(
    tableName = "cards",
    foreignKeys = [
        ForeignKey(
            entity = CategoryEntity::class,
            parentColumns = ["id"],
            childColumns = ["categoryId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["stableId"], unique = true),
        Index(value = ["categoryId", "name"], unique = true),
        Index(value = ["categoryId", "status"]),
        Index(value = ["issuedAt"])
    ]
)
data class CardEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val categoryId: Long,
    @ColumnInfo(collate = ColumnInfo.NOCASE)
    val name: String,
    @ColumnInfo(typeAffinity = ColumnInfo.BLOB)
    @field:TypeConverters(CardPasswordConverters::class)
    val password: String,
    val plan: String = "",
    val status: String = CardStatus.AVAILABLE.name,
    val issuedAt: Long? = null,
    val createdAt: Long = System.currentTimeMillis(),
    @ColumnInfo(defaultValue = "''")
    val stableId: String = UUID.randomUUID().toString().lowercase()
) {
    val isAvailable: Boolean get() = status == CardStatus.AVAILABLE.name
    val isIssued: Boolean get() = status == CardStatus.ISSUED.name
    val isTrash: Boolean get() = status == CardStatus.TRASH.name
}

data class CategoryWithStats(
    val category: CategoryEntity,
    val availableCount: Int,
    val issuedCount: Int,
    val totalCount: Int
) {
    val usagePercentage: Float
        get() = if (totalCount > 0) (issuedCount.toFloat() / totalCount.toFloat()) else 0f
}


@Entity(
    tableName = "backup_import_receipts",
    indices = [Index(value = ["fingerprint"], unique = true)]
)
data class BackupImportReceiptEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val fingerprint: String,
    val importedAt: Long = System.currentTimeMillis()
)
