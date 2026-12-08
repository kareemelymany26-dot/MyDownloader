package com.me.downloader.data.local

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Dao
interface DownloadDao {
    @Query("SELECT * FROM downloads ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads ORDER BY createdAt DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): DownloadEntity?

    @Query("SELECT * FROM downloads WHERE status IN ('QUEUED', 'DOWNLOADING', 'MERGING', 'ANALYZING') ORDER BY createdAt ASC")
    suspend fun getRecoverableOrQueued(): List<DownloadEntity>

    @Query("SELECT COUNT(*) FROM downloads WHERE canonicalUrl = :canonicalUrl AND status IN ('QUEUED', 'ANALYZING', 'DOWNLOADING', 'MERGING')")
    suspend fun countActiveByCanonicalUrl(canonicalUrl: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: DownloadEntity)

    @Query("UPDATE downloads SET status = :status, errorMessage = :errorMessage, speedBytesPerSec = 0, activeConnections = 0, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updateStatus(id: String, status: String, errorMessage: String? = null, updatedAt: Long = System.currentTimeMillis())

    @Query("UPDATE downloads SET downloadedBytes = :downloadedBytes, totalBytes = :totalBytes, speedBytesPerSec = :speed, etaSeconds = :eta, activeConnections = :connections, supportsRange = :supportsRange, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updateProgress(
        id: String,
        downloadedBytes: Long,
        totalBytes: Long,
        speed: Long,
        eta: Long,
        connections: Int,
        supportsRange: Boolean,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query("UPDATE downloads SET status = 'COMPLETED', downloadedBytes = :totalBytes, totalBytes = :totalBytes, speedBytesPerSec = 0, etaSeconds = 0, activeConnections = 0, outputPath = :outputPath, mediaStoreUri = :mediaStoreUri, errorMessage = NULL, updatedAt = :updatedAt WHERE id = :id")
    suspend fun markCompleted(
        id: String,
        totalBytes: Long,
        outputPath: String?,
        mediaStoreUri: String?,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query("DELETE FROM downloads WHERE id = :id")
    suspend fun deleteById(id: String)

    // Chunk persistence for exact HTTP Range pause/resume
    @Query("SELECT * FROM download_chunks WHERE taskId = :taskId AND streamRole = :role ORDER BY chunkIndex ASC")
    suspend fun getChunks(taskId: String, role: String): List<ChunkEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertChunks(chunks: List<ChunkEntity>)

    @Query("DELETE FROM download_chunks WHERE taskId = :taskId AND streamRole = :role")
    suspend fun deleteChunksForRole(taskId: String, role: String)

    @Query("UPDATE download_chunks SET downloadedBytes = :downloadedBytes, completed = :completed WHERE taskId = :taskId AND streamRole = :role AND chunkIndex = :chunkIndex")
    suspend fun updateChunkProgress(
        taskId: String,
        role: String,
        chunkIndex: Int,
        downloadedBytes: Long,
        completed: Boolean
    )

    @Query("DELETE FROM download_chunks WHERE taskId = :taskId")
    suspend fun deleteChunksForTask(taskId: String)
}

@Database(
    entities = [DownloadEntity::class, ChunkEntity::class],
    version = 1,
    exportSchema = false
)
abstract class DownloadDatabase : RoomDatabase() {
    abstract fun downloadDao(): DownloadDao
}
