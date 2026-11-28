package com.example

import com.example.hesabati.core.database.DebtEntity
import com.example.hesabati.core.database.DebtPaymentEntity
import com.example.hesabati.core.model.DebtDirection
import com.example.hesabati.core.model.DebtStatus
import com.example.hesabati.core.reporting.ArabicNumberToWords
import com.example.hesabati.core.reporting.DebtLegalProofEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

class DebtLegalProofEngineTest {

    @Test
    fun `ArabicNumberToWords accurately formats USD, fractions, thousands, and SYP`() {
        val usd500 = ArabicNumberToWords.convert(BigDecimal("500"), "USD")
        assertTrue(usd500, usd500.contains("خمسمائة") && usd500.contains("دولار أمريكي") && usd500.endsWith("فقط لا غير"))

        val usd1250Half = ArabicNumberToWords.convert(BigDecimal("1250.50"), "USD")
        assertTrue(
            usd1250Half,
            usd1250Half.contains("ألف") && usd1250Half.contains("مائتان") && usd1250Half.contains("خمسون") && usd1250Half.contains("سنت")
        )

        val syp2000 = ArabicNumberToWords.convert(BigDecimal("2000"), "SYP")
        assertTrue(syp2000, syp2000.contains("ألفان") && syp2000.contains("ليرة سورية"))

        val sar3 = ArabicNumberToWords.convert(BigDecimal("3"), "SAR")
        assertTrue(sar3, sar3.contains("ثلاثة") && sar3.contains("ريالات سعودية"))
    }

    @Test
    fun `Lender proof message includes full legal elements and explicit debtor admission clause`() {
        val debt = DebtEntity(
            id = "debt-lent-1",
            transactionId = "tx-1",
            direction = DebtDirection.LENT,
            counterpartyName = "خالد منصور",
            counterpartyPhone = "+963944112233",
            originalAmount = BigDecimal("500"),
            currencyCode = "USD",
            installmentCount = 2,
            notes = "سلفة شخصية لمدة شهر",
            documentNumber = "DEBT-2026-0001",
            counterpartyNationalId = "01020304050",
            witnessName = "سامر علي",
            witnessPhone = "0955667788",
            handoverMethod = "نقداً باليد"
        )

        val msg = DebtLegalProofEngine.buildDebtProofWhatsAppMessage(
            debt = debt,
            userFullName = "أحمد المحمد",
            userNationalId = "9988776655"
        )

        assertTrue(msg.contains("سند إشعار وإثبات دين مالي"))
        assertTrue(msg.contains("DEBT-2026-0001"))
        assertTrue(msg.contains("أحمد المحمد"))
        assertTrue(msg.contains("خالد منصور"))
        assertTrue(msg.contains("خمسمائة دولار أمريكي فقط لا غير"))
        assertTrue(msg.contains("HSB-"))
        assertTrue(msg.contains("سامر علي"))
        assertTrue(msg.contains("أُقرّ أنا خالد منصور"))

        val fp1 = DebtLegalProofEngine.computeLegalFingerprint(debt, "أحمد المحمد")
        val fp2 = DebtLegalProofEngine.computeLegalFingerprint(debt.copy(originalAmount = BigDecimal("501")), "أحمد المحمد")
        assertNotEquals(fp1, fp2)
    }

    @Test
    fun `Borrower proof message is a binding first-person written admission`() {
        val debt = DebtEntity(
            id = "debt-borrowed-1",
            transactionId = "tx-2",
            direction = DebtDirection.BORROWED,
            counterpartyName = "طارق حسن",
            counterpartyPhone = "+963933998877",
            originalAmount = BigDecimal("300"),
            currencyCode = "USD",
            documentNumber = "DEBT-2026-0002",
            handoverMethod = "تحويل بنكي",
            notes = "شراء معدات"
        )

        val msg = DebtLegalProofEngine.buildDebtProofWhatsAppMessage(
            debt = debt,
            userFullName = "أحمد المحمد"
        )

        assertTrue(msg.contains("إقرار قانوني صريح بمديونية"))
        assertTrue(msg.contains("أحمد المحمد"))
        assertTrue(msg.contains("طارق حسن"))
        assertTrue(msg.contains("ثلاثمائة دولار أمريكي فقط لا غير"))
        assertTrue(msg.contains("حجةً قانونيةً ملزمةً عليّ"))
    }

    @Test
    fun `Payment receipt switches cleanly from partial receipt to final clearance and builds PDF + portfolio report`() {
        val baseDebt = DebtEntity(
            id = "debt-clear-1",
            transactionId = "tx-3",
            direction = DebtDirection.LENT,
            counterpartyName = "خالد منصور",
            originalAmount = BigDecimal("500"),
            paidAmount = BigDecimal("200"),
            currencyCode = "USD",
            status = DebtStatus.PARTIALLY_PAID,
            documentNumber = "DEBT-2026-0003"
        )
        val p1 = DebtPaymentEntity(
            debtId = baseDebt.id,
            transactionId = "tx-p1",
            principalPaid = BigDecimal("200"),
            currencyCode = "USD",
            paidAtEpochMs = System.currentTimeMillis(),
            note = "الدفعة الأولى"
        )
        val partialMsg = DebtLegalProofEngine.buildPaymentReceiptLegalMessage(baseDebt, p1, "أحمد المحمد")
        assertTrue(partialMsg.contains("إيصال إثبات دفعة جزئية"))
        assertTrue(partialMsg.contains("ثلاثمائة دولار أمريكي فقط لا غير"))

        val clearedDebt = baseDebt.copy(paidAmount = BigDecimal("500"), status = DebtStatus.PAID)
        val p2 = DebtPaymentEntity(
            debtId = baseDebt.id,
            transactionId = "tx-p2",
            principalPaid = BigDecimal("300"),
            currencyCode = "USD",
            paidAtEpochMs = System.currentTimeMillis(),
            note = "الدفعة الأخيرة"
        )
        val clearanceMsg = DebtLegalProofEngine.buildPaymentReceiptLegalMessage(clearedDebt, p2, "أحمد المحمد")
        assertTrue(clearanceMsg.contains("إيصال مخالصة نهائية وإبراء ذمة"))

        val pdfBody = DebtLegalProofEngine.buildDebtStatementPdfBody(clearedDebt, listOf(p1, p2), "أحمد المحمد")
        assertTrue(pdfBody.contains("توقيع الدائن") && pdfBody.contains("توقيع المدين") && pdfBody.contains("توقيع الشاهد الأول"))

        val portfolio = DebtLegalProofEngine.buildAllDebtsSummaryReport(listOf(clearedDebt), listOf(p1, p2), "أحمد المحمد")
        assertTrue(portfolio.contains("تقرير الديون والذمم الشامل"))
        assertTrue(portfolio.contains("خالد منصور"))
        assertEquals("غير موثّق بعد", DebtLegalProofEngine.proofStatusLabel(clearedDebt))
    }
}
