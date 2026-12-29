package com.example.cardsmanager.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.cardsmanager.data.BatchImportSummary
import com.example.cardsmanager.data.CardEntity
import com.example.cardsmanager.data.CardsRepository
import com.example.cardsmanager.data.CategoryEntity
import com.example.cardsmanager.data.CategoryWithStats
import com.example.cardsmanager.data.SettingsRepository
import com.example.cardsmanager.data.TextFiles
import com.example.cardsmanager.domain.CardTextParser
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val repository: CardsRepository,
    private val settingsRepository: SettingsRepository
) : ViewModel() {

    val categoriesWithStats: StateFlow<List<CategoryWithStats>> =
        repository.getCategoriesWithStats().stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5000),
            emptyList()
        )

    val totalAvailableCount: StateFlow<Int> = repository.totalAvailableCount.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        0
    )

    val totalIssuedCount: StateFlow<Int> = repository.totalIssuedCount.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        0
    )

    val lowStockThreshold = settingsRepository.lowStockThreshold
    val messageTemplate = settingsRepository.messageTemplate

    private val _lastDispensedCard = MutableStateFlow<Pair<CardEntity, String>?>(null)
    val lastDispensedCard: StateFlow<Pair<CardEntity, String>?> = _lastDispensedCard.asStateFlow()

    private val _lastDispensedMultiple = MutableStateFlow<Pair<List<CardEntity>, String>?>(null)
    val lastDispensedMultiple: StateFlow<Pair<List<CardEntity>, String>?> = _lastDispensedMultiple.asStateFlow()

    private val _importSummary = MutableStateFlow<Pair<BatchImportSummary, List<CardTextParser.InvalidLine>>?>(null)
    val importSummary: StateFlow<Pair<BatchImportSummary, List<CardTextParser.InvalidLine>>?> = _importSummary.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    fun clearSnackbar() {
        _snackbarMessage.value = null
    }

    fun dismissDispensedCard() {
        _lastDispensedCard.value = null
    }

    fun dismissDispensedMultiple() {
        _lastDispensedMultiple.value = null
    }

    fun dismissImportSummary() {
        _importSummary.value = null
    }

    val trashCount: StateFlow<Int> = repository.trashCount.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        0
    )

    fun dispenseNext(context: Context, category: CategoryEntity) {
        com.example.cardsmanager.share.HapticHelper.performWarning(context)
        _snackbarMessage.value = "لا يمكن صرف كروت العملاء من تطبيق Android. التسليم يتم عبر WhatsApp فقط."
    }

    fun dispenseMultiple(context: Context, category: CategoryEntity, count: Int) {
        com.example.cardsmanager.share.HapticHelper.performWarning(context)
        _snackbarMessage.value = "لا يمكن صرف كروت العملاء من تطبيق Android. التسليم يتم عبر WhatsApp فقط."
    }

    fun undoDispense(context: Context, cardId: Long) {
        viewModelScope.launch {
            com.example.cardsmanager.share.HapticHelper.performClick(context)
            val restored = repository.undoDispense(cardId)
            if (restored > 0) {
                _lastDispensedCard.value = null
                _snackbarMessage.value = "تم إلغاء الإخراج المحلي وإعادة الكارت للمخزون المحلي."
            } else {
                _snackbarMessage.value = "لم يتم تعديل الكارت؛ قد لا يكون في حالة إخراج محلي."
            }
        }
    }

    fun rechargeFromText(categoryId: Long, rawText: String, replaceExisting: Boolean) {
        viewModelScope.launch {
            try {
                importText(categoryId, rawText, replaceExisting)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                publishImportError(error, "تعذر تحليل أو استيراد النص")
            }
        }
    }

    fun rechargeFromFile(context: Context, categoryId: Long, fileUri: Uri, replaceExisting: Boolean) {
        viewModelScope.launch {
            try {
                val text = withContext(Dispatchers.IO) {
                    TextFiles.readTextFromUri(context, fileUri)
                }
                importText(categoryId, text, replaceExisting)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                publishImportError(error, "تعذر قراءة أو استيراد ملف الكروت")
            }
        }
    }

    private suspend fun importText(categoryId: Long, rawText: String, replaceExisting: Boolean) {
        val parseResult = withContext(Dispatchers.Default) {
            CardTextParser.parse(rawText)
        }
        val invalidLines = parseResult.invalidLines.toMutableList()
        if (replaceExisting && parseResult.validCards.isEmpty() && invalidLines.isEmpty()) {
            invalidLines += CardTextParser.InvalidLine(
                lineNumber = 0,
                rawContent = "",
                reason = "لم يتم الاستبدال لأن الملف لا يحتوي كروتًا صالحة."
            )
        }
        val summary = repository.importCardsBatch(
            categoryId = categoryId,
            parsedCards = parseResult.validCards,
            replaceExisting = replaceExisting,
            invalidRowCount = invalidLines.size
        )
        _importSummary.value = Pair(
            summary.copy(duplicateSkippedCount = summary.duplicateSkippedCount + parseResult.duplicateCountInFile),
            invalidLines
        )
    }

    private fun publishImportError(error: Exception, fallbackMessage: String) {
        _importSummary.value = Pair(
            BatchImportSummary(0, 0, 0),
            listOf(
                CardTextParser.InvalidLine(
                    lineNumber = 0,
                    rawContent = "",
                    reason = error.message?.takeIf { it.isNotBlank() } ?: fallbackMessage
                )
            )
        )
    }
}
