package com.songguomusic.app.ui

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.data.prefs.HomeBackgroundRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

/** One decoration subscription for the navigation host, independent of playback and page data. */
@HiltViewModel
class UiBackgroundViewModel @Inject constructor(repository: HomeBackgroundRepository) : ViewModel() {
    val image: StateFlow<Uri?> = repository.image.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)
}
