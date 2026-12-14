package com.example.qqaihelper

import org.junit.Assert.assertTrue
import org.junit.Test

class ModelPickerDialogLayoutTest {
    @Test fun searchAndScrollableCatalogFitThePhoneDialogBudget() {
        assertTrue(
            "content needs ${ModelPickerDialogLayout.fixedContentHeightDp} dp, " +
                "budget is ${ModelPickerDialogLayout.PHONE_CONTENT_BUDGET_DP} dp",
            ModelPickerDialogLayout.fixedContentHeightDp <= ModelPickerDialogLayout.PHONE_CONTENT_BUDGET_DP
        )
    }

    @Test fun fourModelRowsAndProviderHeaderFitInTheScrollableWindow() {
        val fourModelsAndProviderHeaderDp = 4 * 40 + 30
        assertTrue(
            "four models need $fourModelsAndProviderHeaderDp dp but list viewport is " +
                "${ModelPickerDialogLayout.LIST_HEIGHT_DP} dp",
            fourModelsAndProviderHeaderDp <= ModelPickerDialogLayout.LIST_HEIGHT_DP
        )
    }
}
