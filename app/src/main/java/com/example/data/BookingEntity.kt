package com.example.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "bookings")
data class BookingEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val namaPeminjam: String,
    val tanggalPeminjaman: String,
    val tanggalEpochMs: Long,
    val durasiPinjam: String,
    val noWhatsapp: String,
    val pilihanAula: String,
    val catatan: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

object AulaConstants {
    const val AULA_PLHUT = "Aula PLHUT"
    const val AULA_KEMENAG = "Aula Kemenag"
    const val AULA_KECIL = "Aula Kecil"

    val AULA_OPTIONS = listOf(
        AULA_PLHUT,
        AULA_KEMENAG,
        AULA_KECIL
    )
}
