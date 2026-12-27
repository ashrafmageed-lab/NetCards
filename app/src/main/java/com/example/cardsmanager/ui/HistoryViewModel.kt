package com.example.cardsmanager.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.cardsmanager.data.CardEntity
import com.example.cardsmanager.data.CardsRepository
import com.example.cardsmanager.data.CategoryEntity
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class HistoryViewModel @Inject constructor(
    private val repository: CardsRepository
) : ViewModel() {

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _selectedCategoryFilter = MutableStateFlow<Long?>(null)
    val selectedCategoryFilter: StateFlow<Long?> = _selectedCategoryFilter.asStateFlow()

    val categories: StateFlow<List<CategoryEntity>> = repository.allCategories.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        emptyList()
    )

    private val _pageSize = MutableStateFlow(INITIAL_LIST_PAGE_SIZE)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val issuedCardsList: StateFlow<List<CardEntity>> =
        combine(_searchQuery, _selectedCategoryFilter, _pageSize) { query, categoryId, limit ->
            Triple(query, categoryId, limit)
        }.flatMapLatest { (query, categoryId, limit) ->
            repository.searchIssuedCards(query, categoryId, limit)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val issuedCardsCount: StateFlow<Int> =
        combine(_searchQuery, _selectedCategoryFilter) { query, categoryId ->
            query to categoryId
        }.flatMapLatest { (query, categoryId) ->
            repository.countSearchIssuedCards(query, categoryId)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    fun loadMoreIssuedCards() {
        _pageSize.value += LIST_PAGE_SIZE
    }

    fun onSearchQueryChange(query: String) {
        if (_searchQuery.value != query) _pageSize.value = INITIAL_LIST_PAGE_SIZE
        _searchQuery.value = query
    }

    fun onCategoryFilterChange(categoryId: Long?) {
        if (_selectedCategoryFilter.value != categoryId) _pageSize.value = INITIAL_LIST_PAGE_SIZE
        _selectedCategoryFilter.value = categoryId
    }

    fun undoDispense(cardId: Long) {
        viewModelScope.launch {
            repository.undoDispense(cardId)
        }
    }

    fun deleteCard(card: CardEntity) {
        viewModelScope.launch {
            repository.deleteCard(card)
        }
    }
    private companion object {
        const val INITIAL_LIST_PAGE_SIZE = 100
        const val LIST_PAGE_SIZE = 100
    }

}
