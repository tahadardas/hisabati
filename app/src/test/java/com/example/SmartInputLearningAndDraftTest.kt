package com.example

import com.example.hesabati.core.database.FinancialTransactionEntity
import com.example.hesabati.core.model.TransactionStatus
import com.example.hesabati.core.model.TransactionType
import com.example.hesabati.core.smart.SmartInputLearningEngine
import com.example.hesabati.core.smart.TransactionEntryDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

class SmartInputLearningAndDraftTest {

    private fun tx(
        desc: String,
        type: TransactionType = TransactionType.PERSONAL_EXPENSE,
        categoryId: String? = null,
        dateMs: Long = 1_700_000_000_000L,
        status: TransactionStatus = TransactionStatus.POSTED
    ) = FinancialTransactionEntity(
        idempotencyKey = "k_${desc}_${dateMs}_${Math.random()}",
        transactionType = type,
        status = status,
        fiscalYearId = "FY-2026",
        ownerId = "OWNER_PERSONAL",
        amount = BigDecimal("10"),
        currencyCode = "USD",
        categoryId = categoryId,
        description = desc,
        transactionDateEpochMs = dateMs
    )

    @Test
    fun typingSingleArabicLetterSuggestsAllMatchingLearnedDescriptionsIncludingDefiniteArticle() {
        val history = listOf(
            tx("خبز", categoryId = "cat_food", dateMs = 1000L),
            tx("خبز", categoryId = "cat_food", dateMs = 2000L),
            tx("خبز", categoryId = "cat_food", dateMs = 3000L),
            tx("الخبز السوري", categoryId = "cat_food", dateMs = 2500L),
            tx("خضار وفواكه", categoryId = "cat_food", dateMs = 1500L),
            tx("شراء خبز صباحي", categoryId = "cat_food", dateMs = 1800L),
            tx("بنزين سيارة", categoryId = "cat_transport", dateMs = 4000L)
        )

        val suggestions = SmartInputLearningEngine.suggestDescriptions(
            query = "خ",
            transactions = history,
            currentType = TransactionType.PERSONAL_EXPENSE
        )

        val texts = suggestions.map { it.text }
        assertTrue("Expected خبز in suggestions: $texts", texts.contains("خبز"))
        assertTrue("Expected الخبز السوري in suggestions: $texts", texts.contains("الخبز السوري"))
        assertTrue("Expected خضار وفواكه in suggestions: $texts", texts.contains("خضار وفواكه"))
        assertTrue("Expected شراء خبز صباحي in suggestions: $texts", texts.contains("شراء خبز صباحي"))
        assertFalse("Unrelated entry should not appear", texts.contains("بنزين سيارة"))

        // Most frequent prefix match ("خبز" used 3x) MUST rank first and remember its category!
        assertEquals("خبز", suggestions.first().text)
        assertEquals(3, suggestions.first().usageCount)
        assertEquals("cat_food", suggestions.first().preferredCategoryId)
    }

    @Test
    fun arabicNormalizationMatchesHamzaAndTaaMarbutaVariations() {
        val history = listOf(
            tx("إيجار البيت", dateMs = 1000L),
            tx("أجرة سيارة", dateMs = 2000L),
            tx("شركة النور", type = TransactionType.COMPANY_EXPENSE, dateMs = 3000L)
        )

        val rentMatches = SmartInputLearningEngine.suggestDescriptions("ايج", history)
        assertEquals(listOf("إيجار البيت"), rentMatches.map { it.text })

        val companyMatches = SmartInputLearningEngine.suggestDescriptions("شركه", history)
        assertEquals(listOf("شركة النور"), companyMatches.map { it.text })
    }

    @Test
    fun draftEncodeDecodeRoundTripPreservesArabicMultilineAndAllFields() {
        val draft = TransactionEntryDraft(
            transactionTypeName = TransactionType.COMPANY_EXPENSE.name,
            amountText = "125.50",
            currencyCode = "USD",
            walletId = "w_1",
            companyId = "c_1",
            description = "شراء خبز ومستلزمات\\مطبخ\nسطر ثاني للملاحظة",
            useMultiSource = true,
            splitFromAdvance = "100",
            splitFromPersonal = "25.50",
            savedAtEpochMs = 1_750_000_000_000L
        )

        assertTrue(draft.hasMeaningfulContent())
        val encoded = draft.encode()
        val decoded = TransactionEntryDraft.decode(encoded)

        assertNotNull(decoded)
        assertEquals(draft.transactionTypeName, decoded?.transactionTypeName)
        assertEquals(draft.amountText, decoded?.amountText)
        assertEquals(draft.currencyCode, decoded?.currencyCode)
        assertEquals(draft.walletId, decoded?.walletId)
        assertEquals(draft.companyId, decoded?.companyId)
        assertEquals(draft.description, decoded?.description)
        assertEquals(draft.useMultiSource, decoded?.useMultiSource)
        assertEquals(draft.splitFromAdvance, decoded?.splitFromAdvance)
        assertEquals(draft.splitFromPersonal, decoded?.splitFromPersonal)

        // Empty draft decodes to null
        val emptyDraft = TransactionEntryDraft()
        assertFalse(emptyDraft.hasMeaningfulContent())
        assertNull(TransactionEntryDraft.decode(emptyDraft.encode()))
    }
}
