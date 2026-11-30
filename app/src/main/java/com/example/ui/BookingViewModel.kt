package com.example.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.AulaConstants
import com.example.data.BookingEntity
import com.example.data.BookingRepository
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

sealed interface BookingsUiState {
    data object Loading : BookingsUiState
    data class Success(val bookings: List<BookingEntity>) : BookingsUiState
    data class Error(val message: String) : BookingsUiState
}

data class FormState(
    val editingId: String? = null,
    val namaPeminjam: String = "",
    val namaError: String? = null,
    val tanggalEpochMs: Long = System.currentTimeMillis(),
    val tanggalFormatted: String = "",
    val tanggalDisplay: String = "",
    val tanggalError: String? = null,
    val durasiNilai: String = "4",
    val durasiSatuan: String = "Jam",
    val durasiError: String? = null,
    val noWhatsapp: String = "",
    val whatsappError: String? = null,
    val pilihanAula: String = AulaConstants.AULA_PLHUT,
    val aulaError: String? = null,
    val catatan: String = "",
    val isSaving: Boolean = false
)

data class WeeklyStats(
    val totalSemua: Int = 0,
    val totalPlhut: Int = 0,
    val totalKemenag: Int = 0,
    val totalKecil: Int = 0
)

data class WeekRange(
    val startEpochMs: Long,
    val endEpochMs: Long,
    val label: String,
    val offset: Int
)

class BookingViewModel(
    private val repository: BookingRepository,
    private val currentUserId: String
) : ViewModel() {

    val bookingsUiState: StateFlow<BookingsUiState> = repository.observeBookings(currentUserId)
        .map<List<BookingEntity>, BookingsUiState> { BookingsUiState.Success(it) }
        .catch { error ->
            val firestoreError = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (firestoreError == null && error is CancellationException) throw error
            val rootError = firestoreError ?: error
            Log.w(TAG, "Error observing bookings", rootError)
            emit(
                BookingsUiState.Error(
                    rootError.localizedMessage ?: "Gagal menyinkronkan jadwal aula dari cloud."
                )
            )
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = BookingsUiState.Loading
        )

    val allBookings: StateFlow<List<BookingEntity>> = bookingsUiState
        .map { state -> (state as? BookingsUiState.Success)?.bookings ?: emptyList() }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = emptyList()
        )

    private val _formState = MutableStateFlow(FormState())
    val formState: StateFlow<FormState> = _formState.asStateFlow()

    val bookedAulasOnSelectedDate: StateFlow<Map<String, BookingEntity>> = combine(
        allBookings,
        _formState
    ) { bookings, form ->
        bookings
            .filter {
                it.tanggalEpochMs == form.tanggalEpochMs &&
                    (form.editingId == null || it.id != form.editingId)
            }
            .associateBy { it.pilihanAula }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = emptyMap()
    )

    private val _weekOffset = MutableStateFlow(0)
    val weekOffset: StateFlow<Int> = _weekOffset.asStateFlow()

    private val _selectedAulaFilter = MutableStateFlow("Semua")
    val selectedAulaFilter: StateFlow<String> = _selectedAulaFilter.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _currentTab = MutableStateFlow(1)
    val currentTab: StateFlow<Int> = _currentTab.asStateFlow()

    private val _uiEvent = MutableSharedFlow<String>()
    val uiEvent: SharedFlow<String> = _uiEvent.asSharedFlow()

    private val isoDateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
    private val indonesianDateFormat = SimpleDateFormat("EEEE, dd MMMM yyyy", Locale("id", "ID"))
    private val shortRangeFormat = SimpleDateFormat("d MMM yyyy", Locale("id", "ID"))

    init {
        val cleanMidnight = normalizeToMidnight(System.currentTimeMillis())
        _formState.update {
            it.copy(
                tanggalEpochMs = cleanMidnight,
                tanggalFormatted = isoDateFormat.format(Date(cleanMidnight)),
                tanggalDisplay = indonesianDateFormat.format(Date(cleanMidnight))
            )
        }
    }

    private fun normalizeToMidnight(epochMs: Long): Long {
        val calendar = Calendar.getInstance().apply {
            timeInMillis = epochMs
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return calendar.timeInMillis
    }

    fun selectTab(tab: Int) {
        _currentTab.value = tab
    }

    fun onNamaChanged(nama: String) {
        val trimmedLen = nama.trim().length
        _formState.update {
            it.copy(
                namaPeminjam = nama.take(120),
                namaError = when {
                    trimmedLen < 3 -> "Nama peminjam minimal 3 karakter"
                    trimmedLen > 120 -> "Nama peminjam maksimal 120 karakter"
                    else -> null
                }
            )
        }
    }

    fun onTanggalSelected(epochMs: Long) {
        val cleanMidnight = normalizeToMidnight(epochMs)
        val currentForm = _formState.value
        val bookedOnDate = allBookings.value
            .filter {
                it.tanggalEpochMs == cleanMidnight &&
                    (currentForm.editingId == null || it.id != currentForm.editingId)
            }
            .associateBy { it.pilihanAula }

        var currentAula = currentForm.pilihanAula
        var aulaError: String? = null

        if (bookedOnDate.containsKey(currentAula)) {
            val availableAula = AulaConstants.AULA_OPTIONS.firstOrNull { !bookedOnDate.containsKey(it) }
            if (availableAula != null) {
                currentAula = availableAula
                viewModelScope.launch {
                    _uiEvent.emit("Aula sebelumnya sudah terisi pada tanggal ini. Dialihkan ke $availableAula yang tersedia.")
                }
            } else {
                aulaError = "Semua gedung aula sudah penuh terisi pada tanggal ini. Silakan pilih tanggal lain."
                viewModelScope.launch {
                    _uiEvent.emit("Perhatian: Seluruh gedung aula sudah penuh pada tanggal yang dipilih!")
                }
            }
        }

        _formState.update {
            it.copy(
                tanggalEpochMs = cleanMidnight,
                tanggalFormatted = isoDateFormat.format(Date(cleanMidnight)),
                tanggalDisplay = indonesianDateFormat.format(Date(cleanMidnight)),
                pilihanAula = currentAula,
                aulaError = aulaError,
                tanggalError = null
            )
        }
    }

    fun onDurasiNilaiChanged(nilai: String) {
        val filtered = nilai.filter { it.isDigit() }.take(4)
        _formState.update {
            it.copy(
                durasiNilai = filtered,
                durasiError = if (filtered.isBlank() || filtered.toIntOrNull() == 0)
                    "Durasi pinjam harus diisi angka valid" else null
            )
        }
    }

    fun onDurasiSatuanChanged(satuan: String) {
        _formState.update { it.copy(durasiSatuan = satuan) }
    }

    fun onWhatsappChanged(wa: String) {
        val filtered = wa.filter { it.isDigit() || it == '+' }.take(25)
        val isValid = filtered.length >= 9
        _formState.update {
            it.copy(
                noWhatsapp = filtered,
                whatsappError = if (!isValid) "Nomor WhatsApp minimal 9 digit angka" else null
            )
        }
    }

    fun onAulaSelected(aula: String) {
        if (!AulaConstants.AULA_OPTIONS.contains(aula)) return
        val currentForm = _formState.value

        val bookedEntity = allBookings.value.firstOrNull {
            it.tanggalEpochMs == currentForm.tanggalEpochMs &&
                it.pilihanAula == aula &&
                (currentForm.editingId == null || it.id != currentForm.editingId)
        }

        if (bookedEntity != null) {
            _formState.update {
                it.copy(
                    aulaError = "Gedung $aula sudah disewa oleh ${bookedEntity.namaPeminjam} pada tanggal ini dan tidak dapat dipilih."
                )
            }
            viewModelScope.launch {
                _uiEvent.emit("Tidak dapat dipilih: $aula sudah disewa oleh ${bookedEntity.namaPeminjam}.")
            }
            return
        }

        _formState.update {
            it.copy(
                pilihanAula = aula,
                aulaError = null
            )
        }
    }

    fun onCatatanChanged(catatan: String) {
        _formState.update { it.copy(catatan = catatan.take(1000)) }
    }

    fun startEditBooking(booking: BookingEntity) {
        val parts = booking.durasiPinjam.split(" ")
        val nilai = parts.firstOrNull()?.filter { it.isDigit() } ?: "1"
        val satuan = if (parts.size > 1) parts[1] else "Jam"

        _formState.value = FormState(
            editingId = booking.id,
            namaPeminjam = booking.namaPeminjam,
            tanggalEpochMs = booking.tanggalEpochMs,
            tanggalFormatted = booking.tanggalPeminjaman,
            tanggalDisplay = indonesianDateFormat.format(Date(booking.tanggalEpochMs)),
            durasiNilai = nilai,
            durasiSatuan = satuan,
            noWhatsapp = booking.noWhatsapp,
            pilihanAula = booking.pilihanAula,
            catatan = booking.catatan,
            aulaError = null
        )
        _currentTab.value = 0
    }

    fun resetForm() {
        val cleanMidnight = normalizeToMidnight(System.currentTimeMillis())
        val bookedToday = allBookings.value
            .filter { it.tanggalEpochMs == cleanMidnight }
            .associateBy { it.pilihanAula }
        val defaultAula = AulaConstants.AULA_OPTIONS.firstOrNull { !bookedToday.containsKey(it) }
            ?: AulaConstants.AULA_PLHUT

        _formState.value = FormState(
            editingId = null,
            namaPeminjam = "",
            tanggalEpochMs = cleanMidnight,
            tanggalFormatted = isoDateFormat.format(Date(cleanMidnight)),
            tanggalDisplay = indonesianDateFormat.format(Date(cleanMidnight)),
            durasiNilai = "4",
            durasiSatuan = "Jam",
            noWhatsapp = "",
            pilihanAula = defaultAula,
            catatan = "",
            aulaError = if (bookedToday.size >= AulaConstants.AULA_OPTIONS.size)
                "Semua gedung aula sudah penuh terisi pada hari ini. Silakan pilih tanggal lain." else null
        )
    }

    fun saveBooking() {
        val state = _formState.value

        var hasError = false
        var updatedNamaError: String? = null
        var updatedDurasiError: String? = null
        var updatedWhatsappError: String? = null

        val cleanNama = state.namaPeminjam.trim()
        if (cleanNama.length !in 3..120) {
            updatedNamaError = "Nama peminjam harus 3 hingga 120 karakter"
            hasError = true
        }

        val durasiNum = state.durasiNilai.toIntOrNull()
        if (durasiNum == null || durasiNum <= 0) {
            updatedDurasiError = "Durasi pinjam harus berupa angka positif"
            hasError = true
        }

        val cleanWa = state.noWhatsapp.trim()
        val waDigits = cleanWa.filter { it.isDigit() }
        if (waDigits.length < 9 || cleanWa.length > 25) {
            updatedWhatsappError = "Nomor WhatsApp minimal 9 digit angka (maksimal 25 karakter)"
            hasError = true
        }

        if (hasError) {
            _formState.update {
                it.copy(
                    namaError = updatedNamaError,
                    durasiError = updatedDurasiError,
                    whatsappError = updatedWhatsappError
                )
            }
            viewModelScope.launch {
                _uiEvent.emit("Harap perbaiki data yang belum lengkap.")
            }
            return
        }

        viewModelScope.launch {
            _formState.update { it.copy(isSaving = true) }
            try {
                val isAlreadyBooked = repository.isAulaBooked(
                    userId = currentUserId,
                    aula = state.pilihanAula,
                    tanggalEpochMs = state.tanggalEpochMs,
                    excludeId = state.editingId
                )
                if (isAlreadyBooked) {
                    val bookedBy = allBookings.value.firstOrNull {
                        it.tanggalEpochMs == state.tanggalEpochMs &&
                            it.pilihanAula == state.pilihanAula &&
                            (state.editingId == null || it.id != state.editingId)
                    }?.namaPeminjam ?: "pihak lain"

                    _formState.update {
                        it.copy(aulaError = "Gedung ${state.pilihanAula} sudah disewa oleh $bookedBy pada tanggal ini!")
                    }
                    _uiEvent.emit("Gagal: Gedung ${state.pilihanAula} sudah disewa oleh $bookedBy. Silakan pilih gedung aula lain.")
                    return@launch
                }

                val durasiString = "${state.durasiNilai} ${state.durasiSatuan}"
                val editingId = state.editingId

                if (editingId != null) {
                    val result = repository.updateBooking(
                        userId = currentUserId,
                        bookingId = editingId,
                        namaPeminjam = cleanNama,
                        tanggalPeminjaman = state.tanggalFormatted,
                        tanggalEpochMs = state.tanggalEpochMs,
                        durasiPinjam = durasiString,
                        noWhatsapp = cleanWa,
                        pilihanAula = state.pilihanAula,
                        catatan = state.catatan.trim()
                    )
                    result.onSuccess {
                        _uiEvent.emit("Peminjaman aula diperbarui dan tersinkron ke cloud!")
                        resetForm()
                        _currentTab.value = 1
                    }.onFailure { error ->
                        _uiEvent.emit("Gagal memperbarui data cloud: ${error.localizedMessage ?: "Periksa koneksi internet"}")
                    }
                } else {
                    val result = repository.addBooking(
                        userId = currentUserId,
                        namaPeminjam = cleanNama,
                        tanggalPeminjaman = state.tanggalFormatted,
                        tanggalEpochMs = state.tanggalEpochMs,
                        durasiPinjam = durasiString,
                        noWhatsapp = cleanWa,
                        pilihanAula = state.pilihanAula,
                        catatan = state.catatan.trim()
                    )
                    result.onSuccess {
                        _uiEvent.emit("Peminjaman aula disimpan ke cloud secara real-time!")
                        resetForm()
                        _currentTab.value = 1
                    }.onFailure { error ->
                        _uiEvent.emit("Gagal menyimpan ke cloud: ${error.localizedMessage ?: "Periksa koneksi internet"}")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiEvent.emit("Gagal memproses penyimpanan cloud: ${e.localizedMessage ?: "Periksa koneksi internet"}")
            } finally {
                _formState.update { it.copy(isSaving = false) }
            }
        }
    }

    fun deleteBooking(booking: BookingEntity) {
        viewModelScope.launch {
            val result = repository.deleteBooking(currentUserId, booking.id)
            result.onSuccess {
                _uiEvent.emit("Data peminjaman telah dihapus dari cloud.")
            }.onFailure { error ->
                _uiEvent.emit("Gagal menghapus dari cloud: ${error.localizedMessage ?: "Periksa koneksi internet"}")
            }
        }
    }

    fun nextWeek() {
        _weekOffset.update { it + 1 }
    }

    fun previousWeek() {
        _weekOffset.update { it - 1 }
    }

    fun resetToCurrentWeek() {
        _weekOffset.value = 0
    }

    fun onAulaFilterChanged(filter: String) {
        _selectedAulaFilter.value = filter
    }

    fun onSearchQueryChanged(query: String) {
        _searchQuery.value = query
    }

    fun getWeekRange(offset: Int): WeekRange {
        val cal = Calendar.getInstance().apply {
            firstDayOfWeek = Calendar.MONDAY
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            set(Calendar.DAY_OF_WEEK, Calendar.MONDAY)
            add(Calendar.WEEK_OF_YEAR, offset)
        }
        val startMs = cal.timeInMillis

        val calEnd = Calendar.getInstance().apply {
            timeInMillis = startMs
            add(Calendar.DAY_OF_MONTH, 6)
            set(Calendar.HOUR_OF_DAY, 23)
            set(Calendar.MINUTE, 59)
            set(Calendar.SECOND, 59)
            set(Calendar.MILLISECOND, 999)
        }
        val endMs = calEnd.timeInMillis

        val startLabel = shortRangeFormat.format(Date(startMs))
        val endLabel = shortRangeFormat.format(Date(endMs))

        val label = when (offset) {
            0 -> "Minggu Ini ($startLabel - $endLabel)"
            -1 -> "Minggu Lalu ($startLabel - $endLabel)"
            1 -> "Minggu Depan ($startLabel - $endLabel)"
            else -> "$startLabel - $endLabel"
        }

        return WeekRange(startMs, endMs, label, offset)
    }

    val currentWeekRange: StateFlow<WeekRange> = _weekOffset
        .combine(MutableStateFlow(Unit)) { offset, _ -> getWeekRange(offset) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = getWeekRange(0)
        )

    val weeklyBookings: StateFlow<List<BookingEntity>> = combine(
        allBookings,
        currentWeekRange,
        _selectedAulaFilter
    ) { bookings, weekRange, filter ->
        bookings.filter { item ->
            val inWeek = item.tanggalEpochMs in weekRange.startEpochMs..weekRange.endEpochMs
            val matchesAula = if (filter == "Semua") true else item.pilihanAula == filter
            inWeek && matchesAula
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = emptyList()
    )

    val weeklyStats: StateFlow<WeeklyStats> = combine(
        allBookings,
        currentWeekRange
    ) { bookings, weekRange ->
        val weekItems = bookings.filter { it.tanggalEpochMs in weekRange.startEpochMs..weekRange.endEpochMs }
        val plhut = weekItems.count { it.pilihanAula == AulaConstants.AULA_PLHUT }
        val kemenag = weekItems.count { it.pilihanAula == AulaConstants.AULA_KEMENAG }
        val kecil = weekItems.count { it.pilihanAula == AulaConstants.AULA_KECIL }

        WeeklyStats(
            totalSemua = weekItems.size,
            totalPlhut = plhut,
            totalKemenag = kemenag,
            totalKecil = kecil
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = WeeklyStats()
    )

    fun openWhatsApp(context: Context, rawNumber: String, namaPeminjam: String, aula: String, tanggal: String) {
        var cleanNumber = rawNumber.filter { it.isDigit() }
        if (cleanNumber.startsWith("0")) {
            cleanNumber = "62" + cleanNumber.substring(1)
        }

        val message = "Halo Bapak/Ibu $namaPeminjam, konfirmasi peminjaman/sewa $aula Kemenag Kota Mojokerto untuk tanggal $tanggal melalui sistem Si-Sera. Ada hal atau fasilitas yang perlu dikoordinasikan?"
        val encodedMessage = Uri.encode(message)
        val uri = Uri.parse("https://api.whatsapp.com/send?phone=$cleanNumber&text=$encodedMessage")

        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            viewModelScope.launch {
                _uiEvent.emit("Tidak dapat membuka WhatsApp: Pastikan aplikasi WhatsApp terpasang.")
            }
        }
    }

    fun shareWeeklyReport(context: Context) {
        val weekRange = currentWeekRange.value
        val stats = weeklyStats.value
        val bookings = weeklyBookings.value

        val sb = StringBuilder()
        sb.append("📋 *SI-SERA - REKAPITULASI SEWA & PEMINJAMAN AULA*\n")
        sb.append("🏛 *Kemenag Kota Mojokerto*\n")
        sb.append("🗓 Periode: ${weekRange.label}\n\n")
        sb.append("📊 *RINGKASAN STATISTIK:*\n")
        sb.append("• Total Peminjaman: ${stats.totalSemua} kegiatan\n")
        sb.append("• Aula PLHUT: ${stats.totalPlhut} kegiatan\n")
        sb.append("• Aula Kemenag: ${stats.totalKemenag} kegiatan\n")
        sb.append("• Aula Kecil: ${stats.totalKecil} kegiatan\n\n")
        sb.append("📝 *DAFTAR JADWAL KEGIATAN:*\n")

        if (bookings.isEmpty()) {
            sb.append("Belum ada agenda peminjaman untuk periode ini.\n")
        } else {
            bookings.forEachIndexed { index, item ->
                sb.append("${index + 1}. *${item.pilihanAula}*\n")
                sb.append("   • Peminjam: ${item.namaPeminjam}\n")
                sb.append("   • Tanggal: ${item.tanggalPeminjaman}\n")
                sb.append("   • Durasi: ${item.durasiPinjam}\n")
                sb.append("   • No. WA: ${item.noWhatsapp}\n")
                if (item.catatan.isNotBlank()) {
                    sb.append("   • Catatan: ${item.catatan}\n")
                }
                sb.append("\n")
            }
        }
        sb.append("Dicatat melalui Si-Sera (Aplikasi Sewa dan Rekap Aula) Kemenag Kota Mojokerto.")

        val sendIntent = Intent().apply {
            action = Intent.ACTION_SEND
            putExtra(Intent.EXTRA_TEXT, sb.toString())
            type = "text/plain"
        }
        val shareIntent = Intent.createChooser(sendIntent, "Bagikan Rekap Mingguan").apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        context.startActivity(shareIntent)
    }

    private companion object {
        const val TAG = "BookingVM"
        const val STOP_TIMEOUT_MILLIS = 5000L
    }
}
