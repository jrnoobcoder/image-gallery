package com.sudhanshu.gallery

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class GalleryViewModel(app: Application) : AndroidViewModel(app) {
    var images by mutableStateOf<List<Img>>(emptyList()); private set
    var trash by mutableStateOf<List<Img>>(emptyList()); private set
    var loading by mutableStateOf(false); private set

    fun refresh() {
        viewModelScope.launch {
            loading = true
            val ctx = getApplication<Application>()
            val (a, b) = withContext(Dispatchers.IO) {
                MediaRepo.load(ctx, false) to MediaRepo.load(ctx, true)
            }
            images = a
            trash = b
            loading = false
        }
    }
}
