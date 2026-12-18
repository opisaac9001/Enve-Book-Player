package com.enve.app.readium

sealed interface ReadBackSleep {
    data object Paragraph : ReadBackSleep
    data class Chapters(val remaining: Int) : ReadBackSleep {
        init {
            require(remaining > 0)
        }
    }
}
