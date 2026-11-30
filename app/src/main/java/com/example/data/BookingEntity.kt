package com.example.data

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

@Keep
@IgnoreExtraProperties
data class BookingEntity(
    @DocumentId val id: String = "",
    val userId: String = "",
    val namaPeminjam: String = "",
    val tanggalPeminjaman: String = "",
    val tanggalEpochMs: Long = 0L,
    val durasiPinjam: String = "",
    val noWhatsapp: String = "",
    val pilihanAula: String = "",
    val catatan: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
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
