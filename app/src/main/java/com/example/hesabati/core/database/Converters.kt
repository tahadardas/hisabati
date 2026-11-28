package com.example.hesabati.core.database

import androidx.room.TypeConverter
import com.example.hesabati.core.accounting.AccountRole
import com.example.hesabati.core.model.*
import java.math.BigDecimal

/**
 * Exact Room TypeConverters.
 * All monetary & weight quantities serialize as canonical decimal Strings (never SQLite REAL).
 */
class HesabatiConverters {

    @TypeConverter
    fun fromBigDecimal(value: BigDecimal?): String? = value?.stripTrailingZeros()?.let {
        if (it.compareTo(BigDecimal.ZERO) == 0) "0" else it.toPlainString()
    }

    @TypeConverter
    fun toBigDecimal(value: String?): BigDecimal? = value?.takeIf { it.isNotBlank() }?.let { BigDecimal(it) }

    @TypeConverter fun fromTransactionType(v: TransactionType): String = v.name
    @TypeConverter fun toTransactionType(v: String): TransactionType = TransactionType.valueOf(v)

    @TypeConverter fun fromTransactionStatus(v: TransactionStatus): String = v.name
    @TypeConverter fun toTransactionStatus(v: String): TransactionStatus = TransactionStatus.valueOf(v)

    @TypeConverter fun fromOwnerType(v: OwnerType): String = v.name
    @TypeConverter fun toOwnerType(v: String): OwnerType = OwnerType.valueOf(v)

    @TypeConverter fun fromWalletType(v: WalletType): String = v.name
    @TypeConverter fun toWalletType(v: String): WalletType = WalletType.valueOf(v)

    @TypeConverter fun fromWalletAccessMode(v: WalletAccessMode): String = v.name
    @TypeConverter fun toWalletAccessMode(v: String): WalletAccessMode = WalletAccessMode.valueOf(v)

    @TypeConverter fun fromAccountType(v: AccountType): String = v.name
    @TypeConverter fun toAccountType(v: String): AccountType = AccountType.valueOf(v)

    @TypeConverter fun fromAccountRole(v: AccountRole): String = v.name
    @TypeConverter fun toAccountRole(v: String): AccountRole = AccountRole.valueOf(v)

    @TypeConverter fun fromFundingSourceType(v: FundingSourceType?): String? = v?.name
    @TypeConverter fun toFundingSourceType(v: String?): FundingSourceType? = v?.let { FundingSourceType.valueOf(it) }

    @TypeConverter fun fromPaymentMethod(v: PaymentMethod): String = v.name
    @TypeConverter fun toPaymentMethod(v: String): PaymentMethod = PaymentMethod.valueOf(v)

    @TypeConverter fun fromSettlementType(v: SettlementType): String = v.name
    @TypeConverter fun toSettlementType(v: String): SettlementType = SettlementType.valueOf(v)

    @TypeConverter fun fromConfirmationStage(v: ConfirmationStage): String = v.name
    @TypeConverter fun toConfirmationStage(v: String): ConfirmationStage = ConfirmationStage.valueOf(v)

    @TypeConverter fun fromDebtDirection(v: DebtDirection): String = v.name
    @TypeConverter fun toDebtDirection(v: String): DebtDirection = DebtDirection.valueOf(v)

    @TypeConverter fun fromDebtStatus(v: DebtStatus): String = v.name
    @TypeConverter fun toDebtStatus(v: String): DebtStatus = DebtStatus.valueOf(v)

    @TypeConverter fun fromGoldAssetType(v: GoldAssetType): String = v.name
    @TypeConverter fun toGoldAssetType(v: String): GoldAssetType = GoldAssetType.valueOf(v)

    @TypeConverter fun fromGoldDisposalMethod(v: GoldDisposalMethod): String = v.name
    @TypeConverter fun toGoldDisposalMethod(v: String): GoldDisposalMethod = GoldDisposalMethod.valueOf(v)

    @TypeConverter fun fromFiscalYearStatus(v: FiscalYearStatus): String = v.name
    @TypeConverter fun toFiscalYearStatus(v: String): FiscalYearStatus = FiscalYearStatus.valueOf(v)

    @TypeConverter fun fromReportType(v: ReportType): String = v.name
    @TypeConverter fun toReportType(v: String): ReportType = ReportType.valueOf(v)
}
