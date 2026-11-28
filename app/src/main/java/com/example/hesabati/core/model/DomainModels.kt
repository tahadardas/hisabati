package com.example.hesabati.core.model

/**
 * All 30 financial transaction types supported natively by the HESABATI Double-Entry Accounting Engine.
 */
enum class TransactionType(val labelAr: String, val isCompanyRelated: Boolean, val isQuickAction: Boolean = false) {
    COMPANY_ADVANCE("استلام سلفة", true, true),
    CUSTOMER_COLLECTION("قبض من زبون", true, true),
    COMPANY_EXPENSE("مصروف شركة", true, true),
    CASH_HANDOVER("تسليم محاسب", true, true),
    ADVANCE_RETURN("رد سلفة", true, false),
    PERSONAL_FUNDED_EXPENSE("مصروف شركة من مال شخصي", true, false),
    REIMBURSEMENT("استرداد مصروف شخصي", true, false),
    ADVANCE_SETTLEMENT("تسوية سلفة", true, true),
    COLLECTION_SETTLEMENT("تسوية مقبوضات", true, false),
    SALARY("استلام راتب", false, true),
    BONUS("مكافأة", false, false),
    PERSONAL_INCOME("دخل شخصي", false, false),
    PERSONAL_EXPENSE("مصروف شخصي", false, true),
    WALLET_TRANSFER("تحويل محافظ", false, true),
    FX_BUY("شراء عملة", false, false),
    FX_SELL("بيع عملة", false, false),
    GOLD_PURCHASE("شراء ذهب", false, false),
    GOLD_SALE("بيع ذهب", false, false),
    SAVINGS_ALLOCATION("تخصيص ادخار", false, false),
    SAVINGS_RELEASE("تحرير ادخار", false, false),
    LOAN_GIVEN("إقراض", false, false),
    LOAN_RECEIVED_BACK("استرداد قرض", false, false),
    BORROWING("اقتراض", false, false),
    DEBT_REPAYMENT("سداد دين", false, false),
    CUSTOMER_REFUND("رد مبلغ لزبون", true, false),
    SHARED_EXPENSE("مصروف مشترك", false, false),
    INTERCOMPANY_SETTLEMENT("تسوية بين شركات", true, false),
    RECONCILIATION_ADJUSTMENT("فرق جرد", false, false),
    OPENING_BALANCE("رصيد افتتاحي", false, false),
    REVERSAL("قيد تصحيحي / عكسي", false, false),
    YEAR_CLOSING("إغلاق سنة مالية", false, false)
}

enum class TransactionStatus(val labelAr: String) {
    DRAFT("مسودة"),
    POSTED("مرحّل"),
    REVERSED("معكوس")
}

enum class OwnerType(val labelAr: String) {
    PERSONAL("شخصي"),
    COMPANY("شركة")
}

enum class WalletType(val labelAr: String) {
    POCKET_CASH("الجيب النقدي"),
    HOME_SAFE("خزنة منزلية"),
    COMPANY_SAFE("خزنة شركة"),
    BANK_ACCOUNT("حساب بنكي"),
    E_WALLET("محفظة إلكترونية"),
    SAVINGS_BOX("صندوق مدخرات"),
    CUSTOM("محفظة مخصصة"),
    GOLD_SAFE("خزنة ذهب")
}

enum class WalletAccessMode(val labelAr: String) {
    SHARED("مشتركة"),
    EXCLUSIVE("مستقلة")
}

enum class AccountType(val labelAr: String, val normalBalance: NormalBalance, val isPermanent: Boolean) {
    ASSET("أصل", NormalBalance.DEBIT, true),
    LIABILITY("التزام / عهدة", NormalBalance.CREDIT, true),
    EQUITY("حقوق ملكية", NormalBalance.CREDIT, true),
    REVENUE("إيراد", NormalBalance.CREDIT, false),
    EXPENSE("مصروف", NormalBalance.DEBIT, false)
}

enum class NormalBalance {
    DEBIT,
    CREDIT
}

enum class FundingSourceType(val labelAr: String) {
    PERSONAL_CASH("مال شخصي"),
    COMPANY_ADVANCE("سلفة شركة"),
    CUSTOMER_COLLECTION("مقبوضات زبائن"),
    OTHER_COMPANY_EXCEPTION("أموال شركة أخرى (استثناء موثق)")
}

enum class AdvanceStatus(val labelAr: String) {
    OPEN("مفتوحة"),
    PARTIALLY_USED("مستخدمة جزئياً"),
    AWAITING_SETTLEMENT("بانتظار التسوية"),
    PARTIALLY_SETTLED("مسواة جزئياً"),
    FULLY_SETTLED("مسواة بالكامل"),
    CLOSED("مغلقة")
}

enum class PaymentMethod(val labelAr: String) {
    CASH("نقدي"),
    BANK_TRANSFER("تحويل بنكي"),
    INTERMEDIARY("عبر وسيط موثق"),
    E_WALLET("محفظة إلكترونية")
}

enum class SettlementType(val labelAr: String) {
    ADVANCE_EXPENSE_APPROVAL("اعتماد مصروف سلفة"),
    COLLECTION_EXPENSE_APPROVAL("اعتماد مصروف مقبوضات"),
    PERSONAL_EXPENSE_APPROVAL("اعتماد مصروف ممول شخصياً"),
    ADVANCE_BALANCE_MATCH("مطابقة رصيد السلفة"),
    COLLECTION_MATCH("مطابقة المقبوضات"),
    PERSONAL_REIMBURSEMENT("استرداد مستحقات شخصية"),
    PARTIAL_APPROVAL("اعتماد جزئي"),
    REJECTION("رفض مع سبب"),
    INTERCOMPANY_APPROVAL("اعتماد تمويل بين شركات")
}

enum class ConfirmationStage(val labelAr: String) {
    REPORT_SHARED("تمت مشاركة التقرير"),
    USER_CONFIRMED_SENT("أكد المستخدم الإرسال"),
    ACCOUNTANT_CONFIRMED_RECEIPT("أكد المحاسب الاستلام"),
    EXPENSE_APPROVED("تمت الموافقة على المصروف"),
    ACCOUNTING_SETTLED("تمت التسوية المحاسبية")
}

enum class DebtDirection(val labelAr: String) {
    LENT("أقرضتُه للغير (لي)"),
    BORROWED("اقترضتُه (عليّ)"),
    COMPANY_RECEIVABLE("مستحقات لي لدى شركة"),
    COMPANY_PAYABLE("مستحقات عليّ لشركة")
}

enum class DebtStatus(val labelAr: String) {
    ACTIVE("نشط"),
    PARTIALLY_PAID("مسدد جزئياً"),
    PAID("مسدد بالكامل"),
    OVERDUE("متأخر")
}

enum class GoldAssetType(val labelAr: String, val divisibleByDefault: Boolean) {
    BULLION("سبيكة", true),
    GOLD_COIN("ليرة ذهبية", false),
    OUNCE("أونصة", true),
    JEWELRY("حلي", false)
}

enum class GoldDisposalMethod(val labelAr: String) {
    FIFO("الوارد أولاً صادر أولاً (FIFO)"),
    SPECIFIC_LOT("تحديد مباشر للمقتنى")
}

enum class SalaryStrategy(val labelAr: String, val descriptionAr: String) {
    CONSERVATIVE("محافظ", "أولوية قصوى للالتزامات وصندوق الطوارئ"),
    BALANCED("متوازن", "توزيع متوازن بين المعيشة والادخار والاستثمار"),
    SAVINGS_FIRST("ادخاري", "تعظيم الادخار والأهداف المالية وتقليص الكماليات")
}

enum class FiscalYearStatus(val labelAr: String) {
    OPEN("مفتوحة"),
    CLOSED("مغلقة")
}

enum class ReportType(val labelAr: String, val isCompanyReport: Boolean) {
    COMPANY_DAILY("التقرير اليومي للشركة", true),
    COMPANY_STATEMENT("كشف حركة الشركة", true),
    ADVANCES_SUMMARY("كشف السلف", true),
    CUSTOMER_STATEMENT("كشف الزبون", true),
    COLLECTIONS_SUMMARY("كشف المقبوضات", true),
    UNDELIVERED_COLLECTIONS("المقبوضات غير المسلمة", true),
    HANDOVERS_SUMMARY("كشف تسليمات المحاسب", true),
    UNAPPROVED_EXPENSES("المصاريف غير المعتمدة", true),
    SETTLEMENTS_REPORT("كشف التسويات", true),
    COMPANY_RECEIVABLES("مستحقاتي لدى الشركات", false),
    WALLET_MOVEMENTS("حركة المحافظ", false),
    CASH_RECONCILIATION("تقرير جرد النقد", false),
    PERSONAL_SUMMARY("تقرير الحسابات الشخصية", false),
    PERSONAL_INCOME("تقرير الدخل الشخصي", false),
    PERSONAL_EXPENSE("تقرير المصاريف الشخصية", false),
    DEBTS_REPORT("تقرير الديون والذمم", false),
    SAVINGS_REPORT("تقرير المدخرات والأهداف", false),
    GOLD_REPORT("تقرير أصول الذهب", false),
    BUDGETS_REPORT("تقرير الموازنات", false),
    NET_WORTH("تقرير صافي الثروة", false),
    CASH_FLOW("تقرير التدفقات النقدية", false),
    TRIAL_BALANCE("ميزان المراجعة المحاسبي", false),
    AUDIT_LOG("سجل التدقيق", false)
}

enum class InsightSeverity(val labelAr: String) {
    INFO("معلومة"),
    WARNING("تنبيه"),
    CRITICAL("عاجل")
}
