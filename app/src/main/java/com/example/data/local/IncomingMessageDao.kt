package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface IncomingMessageDao {
    @Query("SELECT * FROM incoming_messages ORDER BY timestamp DESC, id DESC")
    fun observeAllMessages(): Flow<List<IncomingMessage>>

    @Query("SELECT * FROM incoming_messages WHERE isProcessed = 0 ORDER BY timestamp ASC, id ASC")
    fun observeUnprocessedMessages(): Flow<List<IncomingMessage>>

    @Query("SELECT * FROM incoming_messages WHERE isProcessed = 0 ORDER BY timestamp ASC, id ASC")
    suspend fun getUnprocessedMessages(): List<IncomingMessage>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: IncomingMessage): Long

    @Query("UPDATE incoming_messages SET isProcessed = 1 WHERE id = :id")
    suspend fun markAsProcessed(id: Long)

    @Query("DELETE FROM incoming_messages")
    suspend fun clearAllMessages()
}
