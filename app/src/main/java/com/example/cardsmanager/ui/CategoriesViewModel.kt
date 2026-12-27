package com.example.cardsmanager.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.cardsmanager.data.BatchImportSummary
import com.example.cardsmanager.data.CardEntity
import com.example.cardsmanager.data.CardsRepository
import com.example.cardsmanager.data.TextFiles
import com.example.cardsmanager.data.SettingsRepository
import com.example.cardsmanager.data.CategoryEntity
import com.example.cardsmanager.data.CategoryWithStats
import com.example.cardsmanager.domain.CardTextParser
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class CategoriesViewModel @Inject constructor(
    private val repository: CardsRepository,
    private val settingsRepository: SettingsRepository
) : ViewModel() {

    val categoriesWithStats: StateFlow<List<CategoryWithStats>> =
        repository.getCategoriesWithStats().stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5000),
            emptyList()
        )

    private val _selectedCategoryId = MutableStateFlow<Long?>(null)
    val selectedCategoryId: StateFlow<Long?> = _selectedCategoryId.asStateFlow()

    private val _selectedCategoryPageSize = MutableStateFlow(INITIAL_LIST_PAGE_SIZE)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val selectedCategoryCards: StateFlow<List<CardEntity>> =
        combine(_selectedCategoryId, _selectedCategoryPageSize) { id, limit ->
            id to limit
        }.flatMapLatest { (id, limit) ->
            if (id != null) {
                repository.getCardsByCategory(id, limit)
            } else {
                flowOf(emptyList())
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _importSummary = MutableStateFlow<Pair<BatchImportSummary, List<CardTextParser.InvalidLine>>?>(null)
    val importSummary: StateFlow<Pair<BatchImportSummary, List<CardTextParser.InvalidLine>>?> = _importSummary.asStateFlow()

    fun hasAdminPin(): Boolean = settingsRepository.hasPin()

    suspend fun verifyAdminPin(input: String): Boolean = withContext(Dispatchers.Default) {
        settingsRepository.verifyPin(input)
    }

    suspend fun getAdminPinLockoutRemainingSeconds(): Long = withContext(Dispatchers.Default) {
        settingsRepository.getPinLockoutRemainingSeconds()
    }

    fun selectCategory(categoryId: Long?) {
        if (_selectedCategoryId.value != categoryId) {
            _selectedCategoryPageSize.value = INITIAL_LIST_PAGE_SIZE
        }
        _selectedCategoryId.value = categoryId
    }

    fun loadMoreSelectedCategoryCards() {
        _selectedCategoryPageSize.value += LIST_PAGE_SIZE
    }

    fun dismissImportSummary() {
        _importSummary.value = null
    }

    fun addCategory(name: String, colorArgb: Int) {
        viewModelScope.launch {
            repository.insertCategory(
                CategoryEntity(
                    name = name,
                    colorArgb = colorArgb
                )
            )
        }
    }

    fun updateCategory(category: CategoryEntity) {
        viewModelScope.launch {
            repository.updateCategory(category)
        }
    }

    fun deleteCategory(category: CategoryEntity) {
        viewModelScope.launch {
            if (_selectedCategoryId.value == category.id) {
                _selectedCategoryId.value = null
            }
            repository.deleteCategory(category)
        }
    }

    fun deleteCard(card: CardEntity) {
        viewModelScope.launch {
            repository.deleteCard(card)
        }
    }

    fun addSingleCard(categoryId: Long, name: String, pass: String, plan: String) {
        viewModelScope.launch {
            repository.addSingleCard(categoryId, name, pass, plan)
        }
    }

    fun importBatch(categoryId: Long, rawText: String, replaceExisting: Boolean) {
        viewModelScope.launch {
            try {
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
            } catch (error: Exception) {
                _importSummary.value = Pair(
                    BatchImportSummary(0, 0, 0),
                    listOf(
                        CardTextParser.InvalidLine(
                            lineNumber = 0,
                            rawContent = "",
                            reason = error.message ?: "تعذر تحليل أو استيراد النص"
                        )
                    )
                )
            }
        }
    }

    fun importBatchFromFile(context: Context, categoryId: Long, fileUri: Uri, replaceExisting: Boolean) {
        viewModelScope.launch {
            try {
                val rawText = withContext(Dispatchers.IO) { TextFiles.readTextFromUri(context, fileUri) }
                importBatch(categoryId, rawText, replaceExisting)
            } catch (error: Exception) {
                _importSummary.value = Pair(
                    BatchImportSummary(
                        importedCount = 0,
                        duplicateSkippedCount = 0,
                        totalProcessed = 0
                    ),
                    listOf(
                        CardTextParser.InvalidLine(
                            lineNumber = 0,
                            rawContent = "",
                            reason = error.message ?: "تعذر قراءة ملف الاستيراد"
                        )
                    )
                )
            }
        }
    }

    suspend fun getCardsExportText(categoryId: Long, availableOnly: Boolean): String {
        val cards = if (availableOnly) {
            repository.getAvailableCardsToExport(categoryId)
        } else {
            repository.getAllCardsToExport(categoryId)
        }
        return withContext(Dispatchers.Default) {
            CardTextParser.exportToText(cards)
        }
    }

    private val _trashPageSize = MutableStateFlow(INITIAL_LIST_PAGE_SIZE)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val trashCards = _trashPageSize.flatMapLatest { limit ->
        repository.getTrashCards(limit)
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        emptyList()
    )

    fun loadMoreTrashCards() {
        _trashPageSize.value += LIST_PAGE_SIZE
    }

    val trashCount = repository.trashCount.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        0
    )

    fun purgeCategory(categoryId: Long, includeIssued: Boolean) {
        viewModelScope.launch {
            if (includeIssued) {
                repository.softDeleteAllCardsInCategory(categoryId)
            } else {
                repository.softDeleteAvailableCards(categoryId)
            }
        }
    }

    fun softDeleteCard(cardId: Long) {
        viewModelScope.launch {
            repository.softDeleteCard(cardId)
        }
    }

    fun restoreTrashCard(cardId: Long) {
        viewModelScope.launch {
            repository.restoreFromTrash(cardId)
        }
    }

    fun restoreAllFromTrash() {
        viewModelScope.launch {
            repository.restoreAllFromTrash()
        }
    }

    fun emptyTrash() {
        viewModelScope.launch {
            repository.emptyTrash()
        }
    }
    private companion object {
        const val INITIAL_LIST_PAGE_SIZE = 100
        const val LIST_PAGE_SIZE = 100
    }

}
