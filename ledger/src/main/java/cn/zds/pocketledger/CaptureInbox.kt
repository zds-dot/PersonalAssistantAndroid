package cn.zds.pocketledger

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow
import java.time.LocalDate
import java.util.UUID

@Entity(tableName = "pending_captures")
data class PendingCapture(
    @PrimaryKey val id: String,
    val createdAt: Long,
    val text: String,
    val reason: String,
    val draft: String? = null,
)

@Dao
interface CaptureDao {
    @Query("SELECT * FROM pending_captures ORDER BY createdAt DESC")
    fun observe(): Flow<List<PendingCapture>>

    @Query("SELECT * FROM pending_captures WHERE id = :id")
    suspend fun find(id: String): PendingCapture?

    @Insert
    suspend fun add(capture: PendingCapture)

    @Query("UPDATE pending_captures SET text = :text, reason = :reason WHERE id = :id")
    suspend fun update(id: String, text: String, reason: String)

    @Query("UPDATE pending_captures SET text = :text, reason = :reason, draft = :draft WHERE id = :id")
    suspend fun setDraft(id: String, text: String, reason: String, draft: String)

    @Query("DELETE FROM pending_captures WHERE id = :id")
    suspend fun remove(id: String)
}

internal fun captureKey(draft: ScreenDraft): String? {
    if (draft.hasReference) return draft.entry.id
    if (draft.platform.isNullOrBlank() || !draft.hasPreciseTime) return null
    val name = draft.product ?: return null
    val stamp = draft.transactionTime?.takeIf { it.matches(Regex("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}")) } ?: return null
    val entry = draft.entry
    val identity = listOf("scan", draft.platform, name, draft.flow.name, entry.kind.name, entry.cents.toString(), stamp)
    return UUID.nameUUIDFromBytes(identity.joinToString("|").toByteArray(Charsets.UTF_8)).toString()
}

internal fun textEntries(text: String, today: LocalDate = LocalDate.now()): List<Entry>? {
    if (text.length > 20_000) return null
    val blocks = text.trim().split(Regex("\\r?\\n[ \\t]*\\r?\\n")).filter(String::isNotBlank)
    if (blocks.isEmpty() || blocks.size > 50) return null
    val entries = blocks.flatMap { block ->
        val screen = recognizeScreen(block, today)
        if (screen != null) {
            listOf(screen.confirmed(category(screen.product.orEmpty(), screen.entry.kind)))
        } else {
            parseQuick(block, today) ?: return null
        }
    }
    return entries.takeIf { it.size in 1..50 }
}
