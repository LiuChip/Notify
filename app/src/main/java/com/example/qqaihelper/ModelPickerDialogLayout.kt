package com.example.qqaihelper

/** Compact dialog dimensions keep the search field and a scrollable model window usable on phones. */
internal object ModelPickerDialogLayout {
    const val TOP_PADDING_DP = 4
    const val SEARCH_HEIGHT_DP = 48
    const val LIST_GAP_DP = 8
    const val LIST_HEIGHT_DP = 200

    // Available custom-view height observed on the API 35 1080x1920 phone emulator.
    const val PHONE_CONTENT_BUDGET_DP = 267

    val fixedContentHeightDp: Int
        get() = TOP_PADDING_DP + SEARCH_HEIGHT_DP + LIST_GAP_DP + LIST_HEIGHT_DP
}
