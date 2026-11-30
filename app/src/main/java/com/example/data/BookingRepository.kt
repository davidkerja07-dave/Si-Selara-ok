package com.example.data

import android.content.Context
import com.example.R
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

/**
 * Repository backing Si-Sera bookings with Cloud Firestore for real-time cross-device sync.
 */
class BookingRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth
) {
    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private fun requireUserId(): String {
        return auth.currentUser?.uid?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Pengguna harus masuk dengan akun Google sebelum mengakses data cloud.")
    }

    private fun bookingsCollection(userId: String) =
        db.collection("users").document(userId).collection("bookings")

    /**
     * Real-time snapshot Flow of all bookings scoped to the authenticated user.
     */
    fun observeBookings(userId: String): Flow<List<BookingEntity>> {
        if (userId.isBlank()) return flowOf(emptyList())
        val path = "users/$userId/bookings"
        return flow {
            bookingsCollection(userId)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        BookingEntity::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ).sortedWith(
                        compareBy<BookingEntity> { it.tanggalEpochMs }
                            .thenByDescending { it.createdAt?.seconds ?: 0L }
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == userId) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
                .collect { emit(it) }
        }
    }

    /**
     * Checks live Firestore data for scheduling conflicts on a specific hall and date.
     */
    suspend fun isAulaBooked(
        userId: String,
        aula: String,
        tanggalEpochMs: Long,
        excludeId: String?
    ): Boolean {
        val path = "users/$userId/bookings"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Sesi akun Google berubah; operasi dibatalkan." }
            val snapshot = bookingsCollection(uid)
                .whereEqualTo("tanggalEpochMs", tanggalEpochMs)
                .whereEqualTo("pilihanAula", aula)
                .get()
                .await()
            snapshot.documents.any { doc -> excludeId.isNullOrBlank() || doc.id != excludeId }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, path)
            throw e
        }
    }

    /**
     * Creates a new booking document in Cloud Firestore using FieldValue.serverTimestamp().
     */
    suspend fun addBooking(
        userId: String,
        namaPeminjam: String,
        tanggalPeminjaman: String,
        tanggalEpochMs: Long,
        durasiPinjam: String,
        noWhatsapp: String,
        pilihanAula: String,
        catatan: String
    ): Result<String> {
        var docPath = "users/$userId/bookings"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Sesi akun Google berubah; operasi dibatalkan." }

            val cleanNama = namaPeminjam.trim()
            val cleanTanggal = tanggalPeminjaman.trim()
            val cleanDurasi = durasiPinjam.trim()
            val cleanWa = noWhatsapp.trim()
            val cleanCatatan = catatan.trim().take(1000)

            require(cleanNama.length in 3..120) { "Nama peminjam harus 3 hingga 120 karakter." }
            require(cleanTanggal.length in 8..20) { "Format tanggal tidak valid." }
            require(tanggalEpochMs >= 0L) { "Tanggal tidak valid." }
            require(cleanDurasi.length in 1..50) { "Durasi peminjaman harus 1 hingga 50 karakter." }
            require(cleanWa.length in 9..25) { "Nomor WhatsApp harus 9 hingga 25 karakter." }
            require(pilihanAula in AulaConstants.AULA_OPTIONS) { "Pilihan aula tidak valid." }

            val docRef = bookingsCollection(uid).document()
            docPath = docRef.path

            val payload = mapOf(
                "userId" to uid,
                "namaPeminjam" to cleanNama,
                "tanggalPeminjaman" to cleanTanggal,
                "tanggalEpochMs" to tanggalEpochMs,
                "durasiPinjam" to cleanDurasi,
                "noWhatsapp" to cleanWa,
                "pilihanAula" to pilihanAula,
                "catatan" to cleanCatatan,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            docRef.set(payload).await()
            Result.success(docRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    /**
     * Performs a partial update preserving immutable userId and createdAt fields.
     */
    suspend fun updateBooking(
        userId: String,
        bookingId: String,
        namaPeminjam: String,
        tanggalPeminjaman: String,
        tanggalEpochMs: Long,
        durasiPinjam: String,
        noWhatsapp: String,
        pilihanAula: String,
        catatan: String
    ): Result<Unit> {
        var docPath = "users/$userId/bookings/$bookingId"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Sesi akun Google berubah; operasi dibatalkan." }
            require(bookingId.isNotBlank()) { "ID peminjaman tidak boleh kosong." }

            val cleanNama = namaPeminjam.trim()
            val cleanTanggal = tanggalPeminjaman.trim()
            val cleanDurasi = durasiPinjam.trim()
            val cleanWa = noWhatsapp.trim()
            val cleanCatatan = catatan.trim().take(1000)

            require(cleanNama.length in 3..120) { "Nama peminjam harus 3 hingga 120 karakter." }
            require(cleanTanggal.length in 8..20) { "Format tanggal tidak valid." }
            require(tanggalEpochMs >= 0L) { "Tanggal tidak valid." }
            require(cleanDurasi.length in 1..50) { "Durasi peminjaman harus 1 hingga 50 karakter." }
            require(cleanWa.length in 9..25) { "Nomor WhatsApp harus 9 hingga 25 karakter." }
            require(pilihanAula in AulaConstants.AULA_OPTIONS) { "Pilihan aula tidak valid." }

            val docRef = bookingsCollection(uid).document(bookingId)
            docPath = docRef.path

            val updates = mapOf(
                "namaPeminjam" to cleanNama,
                "tanggalPeminjaman" to cleanTanggal,
                "tanggalEpochMs" to tanggalEpochMs,
                "durasiPinjam" to cleanDurasi,
                "noWhatsapp" to cleanWa,
                "pilihanAula" to pilihanAula,
                "catatan" to cleanCatatan,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            docRef.update(updates).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    /**
     * Deletes a booking document from Cloud Firestore.
     */
    suspend fun deleteBooking(userId: String, bookingId: String): Result<Unit> {
        var docPath = "users/$userId/bookings/$bookingId"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Sesi akun Google berubah; operasi dibatalkan." }
            require(bookingId.isNotBlank()) { "ID peminjaman tidak boleh kosong." }
            val docRef = bookingsCollection(uid).document(bookingId)
            docPath = docRef.path
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }
}
