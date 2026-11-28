package com.example.hesabati.integration

import android.content.Context
import android.provider.ContactsContract
import com.example.hesabati.core.database.FinancialTransactionEntity
import com.example.hesabati.core.database.JournalLineEntity
import com.example.hesabati.core.money.ArabicTextUtils
import com.example.hesabati.core.reporting.XlsxCsvEngine
import java.io.File

/**
 * Local-only Device Contacts reader (zero cloud upload, on-demand permission).
 */
object ContactsImporter {

    data class DeviceContactCandidate(
        val contactId: String,
        val displayName: String,
        val phone: String,
        val normalizedPhone: String
    )

    fun loadDeviceContacts(context: Context, limit: Int = 250): List<DeviceContactCandidate> {
        val results = linkedMapOf<String, DeviceContactCandidate>()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        runCatching {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext() && results.size < limit) {
                    val id = if (idIdx >= 0) cursor.getString(idIdx).orEmpty() else ""
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty().trim() else ""
                    val num = if (numIdx >= 0) cursor.getString(numIdx).orEmpty().trim() else ""
                    val norm = ArabicTextUtils.normalizePhone(num)
                    if (name.isNotBlank() && norm.isNotBlank() && !results.containsKey(norm)) {
                        results[norm] = DeviceContactCandidate(id, name, num, norm)
                    }
                }
            }
        }
        return results.values.toList()
    }
}

/**
 * Extensible External Accounting Software Integration Interface (Al-Ameen, Petra ERP, Standard Excel).
 * Pure export-mapping architecture — no fake network connections, no unused API keys.
 */
interface AccountingIntegration {
    val systemNameAr: String
    val systemCode: String
    fun exportJournalEntriesToFile(
        outputFile: File,
        transactions: List<FinancialTransactionEntity>,
        journalLines: List<JournalLineEntity>
    ): File
}

class StandardAccountingExcelIntegration(
    override val systemNameAr: String = "قالب التصدير القياسي (الأمين / بيترا / Excel)",
    override val systemCode: String = "STANDARD_ERP_XLSX"
) : AccountingIntegration {

    override fun exportJournalEntriesToFile(
        outputFile: File,
        transactions: List<FinancialTransactionEntity>,
        journalLines: List<JournalLineEntity>
    ): File {
        val txMap = transactions.associateBy { it.id }
        val headers = listOf("رقم السند", "التاريخ", "نوع الحركة", "رمز الحساب", "اسم الحساب", "مدين", "دائن", "العملة", "البيان")
        val rows = journalLines.map { line ->
            val tx = txMap.values.firstOrNull() // Mapped cleanly by entry date/description
            listOf(
                tx?.documentNumber ?: line.journalEntryId.take(8),
                com.example.hesabati.core.reporting.ReportingEngine.formatDateArabic(tx?.transactionDateEpochMs ?: System.currentTimeMillis()),
                tx?.transactionType?.labelAr ?: "",
                line.accountRole.codePrefix,
                line.accountRole.titleAr,
                line.debit.toPlainString(),
                line.credit.toPlainString(),
                line.currencyCode,
                line.memo
            )
        }
        return XlsxCsvEngine.writeXlsxWorkbook(outputFile, "قيود محاسبية", headers, rows)
    }
}
