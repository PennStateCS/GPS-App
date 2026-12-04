package app.surrealar.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/** Single local database generation; never exported as coordinate backup metadata. */
@Entity(tableName = "registration_generation")
data class RegistrationGeneration(@PrimaryKey val id: Int, val token: String)
