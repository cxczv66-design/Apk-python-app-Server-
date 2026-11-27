package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "incoming_messages")
data class IncomingMessage(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val sender: String,
    val appPackage: String,
    val message: String,
    val timestamp: Long = System.currentTimeMillis(),
    val isProcessed: Boolean = false
)
