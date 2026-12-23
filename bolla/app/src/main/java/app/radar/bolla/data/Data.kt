package app.radar.bolla.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Delete
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

enum class Mode { PILL, NOTIFICATION, BOTH }

/** Un contatto o un'etichetta, con le sue regole di visualizzazione. */
@Entity
data class Rule(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    /** App da cui accettare le notifiche; null = tutte. */
    val appPackage: String? = null,
    /** true = vale per ogni notifica dell'app, qualunque sia il titolo. */
    val anyTitle: Boolean = false,
    val mode: Mode = Mode.PILL,
    val color: Int = 0xFF000000.toInt(),
    val seconds: Int = 5,
    val showText: Boolean = true,
    val enabled: Boolean = true,
)

@Entity(
    foreignKeys = [ForeignKey(Rule::class, ["id"], ["ruleId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("ruleId")],
)
data class Reminder(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val ruleId: Long,
    val text: String,
    val at: Long,
)

@Dao
interface BollaDao {
    @Query("SELECT * FROM Rule ORDER BY name COLLATE NOCASE")
    fun rulesFlow(): Flow<List<Rule>>

    @Query("SELECT * FROM Rule ORDER BY id")
    suspend fun rules(): List<Rule>

    @Query("SELECT * FROM Rule WHERE id = :id")
    suspend fun rule(id: Long): Rule?

    @Upsert
    suspend fun save(rule: Rule)

    @Delete
    suspend fun delete(rule: Rule)

    @Query("SELECT * FROM Reminder ORDER BY at")
    fun remindersFlow(): Flow<List<Reminder>>

    @Query("SELECT * FROM Reminder")
    suspend fun reminders(): List<Reminder>

    @Query("SELECT * FROM Reminder WHERE id = :id")
    suspend fun reminder(id: Long): Reminder?

    @Upsert
    suspend fun save(reminder: Reminder): Long

    @Delete
    suspend fun delete(reminder: Reminder)
}

@Database(entities = [Rule::class, Reminder::class], version = 1)
abstract class BollaDb : RoomDatabase() {
    abstract fun dao(): BollaDao

    companion object {
        fun open(c: Context) = Room.databaseBuilder(c, BollaDb::class.java, "bolla.db").build()
    }
}
