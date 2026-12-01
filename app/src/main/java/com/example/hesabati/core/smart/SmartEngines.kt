package com.example.hesabati.core.smart

import com.example.hesabati.core.accounting.AccountingException
import com.example.hesabati.core.model.GoldDisposalMethod
import com.example.hesabati.core.model.InsightSeverity
import com.example.hesabati.core.model.SalaryStrategy
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.UUID

/**
 * 100% Local, deterministic Smart Salary Allocation Engine (no LLM, no external API).
 * Allocates actual received salary across 7 priority tiers with clear Arabic reasoning and deficit handling.
 */
object SmartSalaryAllocationEngine {

    data class ObligationInput(
        val id: String,
        val title: String,
        val amount: BigDecimal,
        val isEssential: Boolean = true
    )

    data class SavingGoalInput(
        val id: String,
        val name: String,
        val targetAmount: BigDecimal,
        val allocatedAmount: BigDecimal,
        val monthlyContribution: BigDecimal,
        val priority: Int
    )

    data class SalaryAllocationInput(
        val salaryAmount: BigDecimal,
        val currencyCode: String,
        val daysUntilNextSalary: Int,
        val fixedObligations: List<ObligationInput>,
        val dueDebtsTotal: BigDecimal,
        val essentialLivingEstimate: BigDecimal,
        val historicalMonthlyAverageSpend: BigDecimal,
        val emergencyFundTarget: BigDecimal,
        val emergencyFundCurrent: BigDecimal,
        val savingGoals: List<SavingGoalInput>,
        val strategy: SalaryStrategy = SalaryStrategy.BALANCED,
        val customSavingsPercent: Int? = null,
        val customInvestmentPercent: Int? = null,
        val customLeisurePercent: Int? = null
    )

    data class AllocationBucket(
        val tierOrder: Int,
        val titleAr: String,
        val amount: BigDecimal,
        val percentageOfSalary: BigDecimal,
        val explanationAr: String
    )

    data class SalaryAllocationPlan(
        val salaryAmount: BigDecimal,
        val currencyCode: String,
        val isDeficit: Boolean,
        val deficitAmount: BigDecimal,
        val uncoveredObligations: List<String>,
        val buckets: List<AllocationBucket>,
        val dailySpendableAllowance: BigDecimal,
        val projectedEndOfMonthBalance: BigDecimal,
        val savingsRatePercent: BigDecimal,
        val obligationCoveragePercent: BigDecimal,
        val goalEtaMonths: Map<String, Int>,
        val recommendationsAr: List<String>
    )

    fun computePlan(input: SalaryAllocationInput): SalaryAllocationPlan {
        require(input.salaryAmount > BigDecimal.ZERO) { "الراتب يجب أن يكون أكبر من صفر" }
        val days = input.daysUntilNextSalary.coerceAtLeast(1)
        val totalObligations = input.fixedObligations.fold(BigDecimal.ZERO) { acc, o -> acc.add(o.amount) }
        val mandatoryTotal = totalObligations.add(input.dueDebtsTotal)
        val buckets = mutableListOf<AllocationBucket>()
        val recommendations = mutableListOf<String>()

        val obligationCoverage = if (mandatoryTotal.compareTo(BigDecimal.ZERO) == 0) {
            BigDecimal(100)
        } else {
            input.salaryAmount.multiply(BigDecimal(100))
                .divide(mandatoryTotal, 1, RoundingMode.HALF_UP)
                .min(BigDecimal(100))
        }

        // Handle Deficit Scenario explicitly: never suggest unfunded savings!
        if (input.salaryAmount < mandatoryTotal) {
            val deficit = mandatoryTotal.subtract(input.salaryAmount)
            var remaining = input.salaryAmount
            val uncovered = mutableListOf<String>()
            var coveredObligations = BigDecimal.ZERO
            for (ob in input.fixedObligations) {
                if (remaining >= ob.amount) {
                    remaining = remaining.subtract(ob.amount)
                    coveredObligations = coveredObligations.add(ob.amount)
                } else {
                    uncovered += ob.title
                }
            }
            val debtPayment = remaining.min(input.dueDebtsTotal)
            remaining = remaining.subtract(debtPayment)
            if (debtPayment < input.dueDebtsTotal) {
                uncovered += "الديون المستحقة (${input.dueDebtsTotal.subtract(debtPayment)})"
            }

            if (coveredObligations > BigDecimal.ZERO) {
                buckets += AllocationBucket(
                    1, "الالتزامات الضرورية (تغطية جزئية)", coveredObligations,
                    pct(coveredObligations, input.salaryAmount),
                    "تم توجيه الأولوية القصوى لتغطية الالتزامات الأساسية المتاحة ضمن الراتب."
                )
            }
            if (debtPayment > BigDecimal.ZERO) {
                buckets += AllocationBucket(
                    2, "الديون المستحقة (سداد جزئي)", debtPayment,
                    pct(debtPayment, input.salaryAmount),
                    "تم تخصيص المتبقي لتقليص الديون المستحقة هذا الشهر."
                )
            }
            recommendations += "يوجد عجز بقيمة $deficit ${input.currencyCode} عن تغطية الالتزامات والديون. لم يتم اقتراح أي ادخار غير قابل للتمويل."
            recommendations += "يُنصح بإعادة جدولة الالتزامات غير المغطاة أو تغطية العجز من صندوق الطوارئ."

            return SalaryAllocationPlan(
                salaryAmount = input.salaryAmount,
                currencyCode = input.currencyCode,
                isDeficit = true,
                deficitAmount = deficit,
                uncoveredObligations = uncovered,
                buckets = buckets,
                dailySpendableAllowance = BigDecimal.ZERO,
                projectedEndOfMonthBalance = deficit.negate(),
                savingsRatePercent = BigDecimal.ZERO,
                obligationCoveragePercent = obligationCoverage,
                goalEtaMonths = emptyMap(),
                recommendationsAr = recommendations
            )
        }

        var remaining = input.salaryAmount

        // 1. Fixed Obligations
        if (totalObligations > BigDecimal.ZERO) {
            remaining = remaining.subtract(totalObligations)
            buckets += AllocationBucket(
                1, "الالتزامات الثابتة والضرورية", totalObligations,
                pct(totalObligations, input.salaryAmount),
                "تغطية كاملة لعدد ${input.fixedObligations.size} التزامات ثابتة لهذا الشهر."
            )
        }

        // 2. Due Debts
        if (input.dueDebtsTotal > BigDecimal.ZERO) {
            remaining = remaining.subtract(input.dueDebtsTotal)
            buckets += AllocationBucket(
                2, "الديون والأقساط المستحقة", input.dueDebtsTotal,
                pct(input.dueDebtsTotal, input.salaryAmount),
                "تخصيص كامل للأقساط والديون المستحقة خلال الفترة لتجنب التأخير."
            )
        }

        // 3. Essential Living Needs
        val livingNeed = input.essentialLivingEstimate.min(remaining)
        if (livingNeed > BigDecimal.ZERO) {
            remaining = remaining.subtract(livingNeed)
            val livingNote = if (input.historicalMonthlyAverageSpend > BigDecimal.ZERO && livingNeed < input.historicalMonthlyAverageSpend) {
                "مخصص المعيشة الأساسية أقل من متوسط إنفاقك التاريخي، يرجى مراقبة المصاريف اليومية."
            } else {
                "تغطية الاحتياجات المعيشية الأساسية (طعام، نقل، منزل) لمدة $days يوماً."
            }
            buckets += AllocationBucket(3, "الاحتياجات المعيشية الأساسية", livingNeed, pct(livingNeed, input.salaryAmount), livingNote)
        }

        // Determine split weights for remaining discretionary surplus
        val (emWeight, saveWeight, invWeight, leisureWeight) = when (input.strategy) {
            SalaryStrategy.CONSERVATIVE -> listOf(35, 30, 10, 25)
            SalaryStrategy.BALANCED -> listOf(20, 35, 20, 25)
            SalaryStrategy.SAVINGS_FIRST -> listOf(20, 45, 25, 10)
        }

        val effectiveSaveWeight = input.customSavingsPercent ?: saveWeight
        val effectiveInvWeight = input.customInvestmentPercent ?: invWeight
        val effectiveLeisureWeight = input.customLeisurePercent ?: leisureWeight
        val emergencyGap = input.emergencyFundTarget.subtract(input.emergencyFundCurrent).max(BigDecimal.ZERO)
        val effectiveEmWeight = if (emergencyGap > BigDecimal.ZERO) emWeight else 0
        val totalWeight = (effectiveEmWeight + effectiveSaveWeight + effectiveInvWeight + effectiveLeisureWeight).coerceAtLeast(1)

        // 4. Emergency Fund
        val emergencyAlloc = if (emergencyGap > BigDecimal.ZERO && remaining > BigDecimal.ZERO) {
            remaining.multiply(BigDecimal(effectiveEmWeight))
                .divide(BigDecimal(totalWeight), 2, RoundingMode.HALF_UP)
                .min(emergencyGap)
                .min(remaining)
        } else BigDecimal.ZERO
        if (emergencyAlloc > BigDecimal.ZERO) {
            remaining = remaining.subtract(emergencyAlloc)
            buckets += AllocationBucket(
                4, "صندوق الطوارئ", emergencyAlloc, pct(emergencyAlloc, input.salaryAmount),
                "تعزيز صندوق الطوارئ لتقليص الفجوة المتبقية ($emergencyGap ${input.currencyCode})."
            )
        }

        // Recompute remaining weight after emergency fund
        val postEmWeight = (effectiveSaveWeight + effectiveInvWeight + effectiveLeisureWeight).coerceAtLeast(1)

        // 5. Saving Goals
        val savingsAlloc = if (remaining > BigDecimal.ZERO) {
            remaining.multiply(BigDecimal(effectiveSaveWeight))
                .divide(BigDecimal(postEmWeight), 2, RoundingMode.HALF_UP)
                .min(remaining)
        } else BigDecimal.ZERO
        if (savingsAlloc > BigDecimal.ZERO) {
            remaining = remaining.subtract(savingsAlloc)
            val savePct = pct(savingsAlloc, input.salaryAmount)
            val debtClause = if (input.dueDebtsTotal.compareTo(BigDecimal.ZERO) == 0) {
                "وعدم وجود ديون مستحقة خلال الشهر"
            } else {
                "بعد تغطية الديون المستحقة بالكامل"
            }
            buckets += AllocationBucket(
                5, "أهداف الادخار", savingsAlloc, savePct,
                "تم تخصيص ${savePct.stripTrailingZeros().toPlainString()}% للادخار بسبب اكتمال تغطية الالتزامات $debtClause وفق النمط ${input.strategy.labelAr}."
            )
        }

        // 6. Investments / Gold
        val investAlloc = if (remaining > BigDecimal.ZERO && effectiveInvWeight > 0) {
            remaining.multiply(BigDecimal(effectiveInvWeight))
                .divide(BigDecimal((effectiveInvWeight + effectiveLeisureWeight).coerceAtLeast(1)), 2, RoundingMode.HALF_UP)
                .min(remaining)
        } else BigDecimal.ZERO
        if (investAlloc > BigDecimal.ZERO) {
            remaining = remaining.subtract(investAlloc)
            buckets += AllocationBucket(
                6, "الاستثمار وشراء الذهب", investAlloc, pct(investAlloc, input.salaryAmount),
                "مخصص لتنمية الأصول (ذهب أو مشاريع شخصية) لتحقيق نمو حقيقي في صافي الثروة."
            )
        }

        // 7. Leisure & Free Spending
        val leisureAlloc = remaining.max(BigDecimal.ZERO)
        if (leisureAlloc > BigDecimal.ZERO) {
            buckets += AllocationBucket(
                7, "الترفيه والمصاريف الحرة", leisureAlloc, pct(leisureAlloc, input.salaryAmount),
                "متاح للإنفاق الحر والترفيه دون التأثير على الالتزامات أو أهداف الادخار."
            )
        }

        val dailyAllowance = livingNeed.add(leisureAlloc).divide(BigDecimal(days), 2, RoundingMode.HALF_UP)
        val totalSaved = emergencyAlloc.add(savingsAlloc).add(investAlloc)
        val savingsRate = pct(totalSaved, input.salaryAmount)

        // Goal ETA estimation
        val etaMap = linkedMapOf<String, Int>()
        val sortedGoals = input.savingGoals.sortedBy { it.priority }
        if (sortedGoals.isNotEmpty() && savingsAlloc > BigDecimal.ZERO) {
            val perGoalMonthly = savingsAlloc.divide(BigDecimal(sortedGoals.size), 2, RoundingMode.HALF_UP)
            for (goal in sortedGoals) {
                val needed = goal.targetAmount.subtract(goal.allocatedAmount).max(BigDecimal.ZERO)
                val contrib = if (goal.monthlyContribution > BigDecimal.ZERO) goal.monthlyContribution else perGoalMonthly
                val months = if (needed <= BigDecimal.ZERO) 0
                else if (contrib > BigDecimal.ZERO) needed.divide(contrib, 0, RoundingMode.CEILING).toInt()
                else 999
                etaMap[goal.id] = months
            }
        }

        recommendations += "المصروف اليومي المتاح الآمن هو $dailyAllowance ${input.currencyCode} يومياً لمدة $days يوماً."
        if (savingsRate >= BigDecimal(20)) {
            recommendations += "معدل الادخار والاستثمار الممتاز (${savingsRate.stripTrailingZeros().toPlainString()}%) يدعم نمو ثروتك بشكل مستقر."
        } else {
            recommendations += "معدل الادخار الحالي (${savingsRate.stripTrailingZeros().toPlainString()}%)؛ يمكنك رفع النسبة عبر تقليل بند الترفيه."
        }

        return SalaryAllocationPlan(
            salaryAmount = input.salaryAmount,
            currencyCode = input.currencyCode,
            isDeficit = false,
            deficitAmount = BigDecimal.ZERO,
            uncoveredObligations = emptyList(),
            buckets = buckets,
            dailySpendableAllowance = dailyAllowance,
            projectedEndOfMonthBalance = totalSaved,
            savingsRatePercent = savingsRate,
            obligationCoveragePercent = obligationCoverage,
            goalEtaMonths = etaMap,
            recommendationsAr = recommendations
        )
    }

    private fun pct(part: BigDecimal, total: BigDecimal): BigDecimal {
        if (total <= BigDecimal.ZERO) return BigDecimal.ZERO
        return part.multiply(BigDecimal(100)).divide(total, 1, RoundingMode.HALF_UP)
    }
}

/**
 * Pure-Kotlin Gold Valuation & FIFO / Specific-Lot Disposal Engine.
 */
object GoldValuationEngine {

    data class GoldLotInput(
        val id: String,
        val acquiredAtEpochMs: Long,
        val karat: BigDecimal,
        val remainingGrossWeightGrams: BigDecimal,
        val nonGoldWeightGrams: BigDecimal = BigDecimal.ZERO,
        val totalAcquisitionCost: BigDecimal,
        val originalGrossWeightGrams: BigDecimal,
        val currencyCode: String,
        val isDivisible: Boolean = true,
        val remainingNonGoldWeightGrams: BigDecimal = nonGoldWeightGrams,
        val remainingBookCost: BigDecimal = totalAcquisitionCost
    ) {
        val originalNetGoldWeightGrams: BigDecimal
            get() = originalGrossWeightGrams.subtract(nonGoldWeightGrams).max(BigDecimal.ZERO)

        val remainingGoldWeightGrams: BigDecimal
            get() = remainingGrossWeightGrams.subtract(remainingNonGoldWeightGrams).max(BigDecimal.ZERO)

        val remainingPureGoldGrams: BigDecimal
            get() = computePureWeight(remainingGoldWeightGrams, karat)

        val unitCostPerGrossGram: BigDecimal
            get() = if (originalGrossWeightGrams > BigDecimal.ZERO) {
                totalAcquisitionCost.divide(originalGrossWeightGrams, 6, RoundingMode.HALF_UP)
            } else BigDecimal.ZERO
    }

    data class GoldDisposalAllocation(
        val lotId: String,
        val soldGrossWeightGrams: BigDecimal,
        val allocatedCostBasis: BigDecimal,
        val karat: BigDecimal = BigDecimal(24),
        val soldNonGoldWeightGrams: BigDecimal = BigDecimal.ZERO,
        val soldNetGoldWeightGrams: BigDecimal = soldGrossWeightGrams,
        val acquisitionCurrencyCode: String = ""
    )

    data class GoldDisposalResult(
        val allocations: List<GoldDisposalAllocation>,
        val totalCostBasis: BigDecimal,
        val saleProceeds: BigDecimal,
        val realizedProfitLoss: BigDecimal
    )

    data class GoldPortfolioSummary(
        val totalGrossGrams: BigDecimal,
        val totalPure24kGrams: BigDecimal,
        val totalCostBasis: BigDecimal,
        val averageCostPerPureGram: BigDecimal,
        val estimatedMarketValue: BigDecimal?,
        val unrealizedProfitLoss: BigDecimal?,
        val realizedProfitLoss: BigDecimal
    )

    /**
     * Exact pure gold weight formula: Pure Weight = Net Gold Weight * Karat / 24
     */
    fun computePureWeight(goldWeightGrams: BigDecimal, karat: BigDecimal): BigDecimal {
        require(goldWeightGrams >= BigDecimal.ZERO) { "الوزن لا يمكن أن يكون سالباً" }
        require(karat >= BigDecimal.ONE && karat <= BigDecimal(24)) { "العيار يجب أن يكون بين 1 و 24" }
        return goldWeightGrams.multiply(karat, com.example.hesabati.core.money.Money.MONEY_MATH_CONTEXT)
            .divide(BigDecimal(24), 4, RoundingMode.HALF_UP)
    }

    fun validateKarat(karat: BigDecimal): BigDecimal {
        require(karat >= BigDecimal.ONE && karat <= BigDecimal(24)) { "العيار يجب أن يكون بين 1 و 24" }
        return karat
    }

    private fun allocateFromLot(
        lot: GoldLotInput,
        takeGross: BigDecimal,
        costScale: Int
    ): GoldDisposalAllocation {
        val isFinalDisposal = takeGross.compareTo(lot.remainingGrossWeightGrams) == 0
        val soldNonGold = if (isFinalDisposal) {
            lot.remainingNonGoldWeightGrams
        } else if (lot.remainingNonGoldWeightGrams <= BigDecimal.ZERO || lot.remainingGrossWeightGrams <= BigDecimal.ZERO) {
            BigDecimal.ZERO
        } else {
            lot.remainingNonGoldWeightGrams
                .multiply(takeGross)
                .divide(lot.remainingGrossWeightGrams, 4, RoundingMode.HALF_UP)
                .min(lot.remainingNonGoldWeightGrams)
                .min(takeGross)
        }
        val soldNetGold = takeGross.subtract(soldNonGold).max(BigDecimal.ZERO)
        // Zero rounding residue guarantee: selling the full remaining weight consumes 100% of remainingBookCost
        val safeScale = costScale.coerceIn(0, 6)
        val allocatedCost = if (isFinalDisposal) {
            lot.remainingBookCost.setScale(safeScale, RoundingMode.HALF_UP)
        } else if (lot.remainingGrossWeightGrams <= BigDecimal.ZERO) {
            BigDecimal.ZERO.setScale(safeScale, RoundingMode.HALF_UP)
        } else {
            lot.remainingBookCost
                .multiply(takeGross)
                .divide(lot.remainingGrossWeightGrams, safeScale, RoundingMode.HALF_UP)
                .min(lot.remainingBookCost.setScale(safeScale, RoundingMode.HALF_UP))
        }
        return GoldDisposalAllocation(
            lotId = lot.id,
            soldGrossWeightGrams = takeGross,
            allocatedCostBasis = allocatedCost,
            karat = lot.karat,
            soldNonGoldWeightGrams = soldNonGold,
            soldNetGoldWeightGrams = soldNetGold,
            acquisitionCurrencyCode = lot.currencyCode
        )
    }

    fun calculateDisposal(
        lots: List<GoldLotInput>,
        sellGrossWeightGrams: BigDecimal,
        saleProceeds: BigDecimal,
        method: GoldDisposalMethod,
        specificLotId: String? = null,
        currencyScales: Map<String, Int> = emptyMap(),
        proceedsCurrencyCode: String? = null
    ): GoldDisposalResult {
        if (sellGrossWeightGrams <= BigDecimal.ZERO) {
            throw AccountingException("الوزن المباع يجب أن يكون أكبر من صفر")
        }
        if (saleProceeds <= BigDecimal.ZERO) {
            throw AccountingException("قيمة البيع يجب أن تكون أكبر من صفر")
        }
        val allocations = mutableListOf<GoldDisposalAllocation>()
        var totalCost = BigDecimal.ZERO

        when (method) {
            GoldDisposalMethod.SPECIFIC_LOT -> {
                val lot = lots.firstOrNull { it.id == specificLotId }
                    ?: throw AccountingException("المقتنى الذهبي المحدد غير موجود")
                if (lot.remainingGrossWeightGrams <= BigDecimal.ZERO) {
                    throw AccountingException("المقتنى الذهبي المحدد مباع بالكامل بالفعل")
                }
                if (!lot.isDivisible && sellGrossWeightGrams.compareTo(lot.remainingGrossWeightGrams) != 0) {
                    throw AccountingException("هذا المقتنى غير قابل للتجزئة ويجب بيعه كاملاً (${lot.remainingGrossWeightGrams} غ)")
                }
                if (sellGrossWeightGrams > lot.remainingGrossWeightGrams) {
                    throw AccountingException("الوزن المباع يتجاوز الوزن المتبقي في المقتنى (${lot.remainingGrossWeightGrams} غ)")
                }
                val costScale = com.example.hesabati.core.money.IsoCurrencies.resolveScale(lot.currencyCode, currencyScales)
                val alloc = allocateFromLot(lot, sellGrossWeightGrams, costScale)
                allocations += alloc
                totalCost = alloc.allocatedCostBasis
            }
            GoldDisposalMethod.FIFO -> {
                val availableTotal = lots.fold(BigDecimal.ZERO) { acc, l -> acc.add(l.remainingGrossWeightGrams) }
                if (sellGrossWeightGrams > availableTotal) {
                    throw AccountingException("الوزن المطلوب بيعه ($sellGrossWeightGrams غ) يتجاوز رصيد الذهب المتاح ($availableTotal غ)")
                }
                var remainingToSell = sellGrossWeightGrams
                var skippedIndivisible = false
                for (lot in lots.sortedBy { it.acquiredAtEpochMs }) {
                    if (remainingToSell <= BigDecimal.ZERO) break
                    if (lot.remainingGrossWeightGrams <= BigDecimal.ZERO) continue
                    val costScale = com.example.hesabati.core.money.IsoCurrencies.resolveScale(lot.currencyCode, currencyScales)

                    if (!lot.isDivisible) {
                        // Indivisible lots (e.g. gold coins / jewelry) can ONLY be sold whole, never partially split in FIFO
                        if (remainingToSell >= lot.remainingGrossWeightGrams) {
                            val alloc = allocateFromLot(lot, lot.remainingGrossWeightGrams, costScale)
                            allocations += alloc
                            totalCost = totalCost.add(alloc.allocatedCostBasis)
                            remainingToSell = remainingToSell.subtract(lot.remainingGrossWeightGrams)
                        } else {
                            skippedIndivisible = true
                            continue
                        }
                    } else {
                        val take = remainingToSell.min(lot.remainingGrossWeightGrams)
                        val alloc = allocateFromLot(lot, take, costScale)
                        allocations += alloc
                        totalCost = totalCost.add(alloc.allocatedCostBasis)
                        remainingToSell = remainingToSell.subtract(take)
                    }
                }
                if (remainingToSell > BigDecimal.ZERO) {
                    val hint = if (skippedIndivisible) {
                        "توجد مقتنيات غير قابلة للتجزئة (مثل الليرات/الحلي) لا يمكن بيع جزء منها بطريقة FIFO. استخدم خيار «تحديد مباشر للمقتنى» أو أدخل وزناً يطابق القطع الكاملة."
                    } else {
                        "الوزن المتاح غير كافٍ لإتمام البيع ($remainingToSell غ غير مغطاة)."
                    }
                    throw AccountingException(hint)
                }
            }
        }

        // Verify disposal cost allocations never exceed cumulative remaining book cost & reconcile totalCost exactness
        val safeAllocTotal = allocations.fold(BigDecimal.ZERO) { a, d -> a.add(d.allocatedCostBasis) }
        val distinctAcqCurrencies = allocations.map { it.acquisitionCurrencyCode.uppercase() }.distinct()
        if (distinctAcqCurrencies.size > 1) {
            throw AccountingException(
                "لا يمكن دمج دفعات ذهب بعملات شراء مختلفة (${distinctAcqCurrencies.joinToString(", ")}) في عملية بيع واحدة — يرجى استخدام «تحديد مباشر للمقتنى» أو البيع بعملة شراء موحدة"
            )
        }
        val costScale = com.example.hesabati.core.money.IsoCurrencies.resolveScale(
            distinctAcqCurrencies.firstOrNull() ?: proceedsCurrencyCode ?: "USD",
            currencyScales
        )
        totalCost = safeAllocTotal.setScale(costScale, RoundingMode.HALF_UP)
        val effectiveScale = com.example.hesabati.core.money.IsoCurrencies.resolveScale(
            proceedsCurrencyCode ?: distinctAcqCurrencies.firstOrNull() ?: "USD",
            currencyScales
        )
        val normalizedProceeds = saleProceeds.setScale(effectiveScale, RoundingMode.HALF_UP)
        val realizedPL = normalizedProceeds.subtract(totalCost).setScale(effectiveScale, RoundingMode.HALF_UP)
        return GoldDisposalResult(allocations, totalCost, normalizedProceeds, realizedPL)
    }

    fun summarizePortfolio(
        lots: List<GoldLotInput>,
        manualPricePer24kGram: BigDecimal?,
        realizedProfitLoss: BigDecimal
    ): GoldPortfolioSummary {
        var totalGross = BigDecimal.ZERO
        var totalPure = BigDecimal.ZERO
        var totalCost = BigDecimal.ZERO
        for (lot in lots) {
            if (lot.remainingGrossWeightGrams <= BigDecimal.ZERO) continue
            totalGross = totalGross.add(lot.remainingGrossWeightGrams)
            totalPure = totalPure.add(lot.remainingPureGoldGrams)
            totalCost = totalCost.add(lot.remainingBookCost)
        }
        val avgCost = if (totalPure > BigDecimal.ZERO) {
            totalCost.divide(totalPure, 2, RoundingMode.HALF_UP)
        } else BigDecimal.ZERO

        val marketVal = manualPricePer24kGram?.let { price ->
            totalPure.multiply(price).setScale(2, RoundingMode.HALF_UP)
        }
        val unrealized = marketVal?.subtract(totalCost)
        return GoldPortfolioSummary(
            totalGrossGrams = totalGross.setScale(3, RoundingMode.HALF_UP),
            totalPure24kGrams = totalPure.setScale(3, RoundingMode.HALF_UP),
            totalCostBasis = totalCost.setScale(2, RoundingMode.HALF_UP),
            averageCostPerPureGram = avgCost,
            estimatedMarketValue = marketVal,
            unrealizedProfitLoss = unrealized,
            realizedProfitLoss = realizedProfitLoss
        )
    }
}

/**
 * Local Explainable Financial Insights Engine.
 */
object FinancialInsightsEngine {

    data class FinancialInsight(
        val id: String = UUID.randomUUID().toString(),
        val titleAr: String,
        val messageAr: String,
        val severity: InsightSeverity,
        val actionRoute: String? = null
    )

    data class InsightsSnapshotInput(
        val unsettledAdvancesOlderThanDays: Int,
        val undeliveredCollectionsCount: Int,
        val unapprovedCompanyExpensesCount: Int,
        val personalReceivablesCompaniesCount: Int,
        val exceededBudgetNames: List<String>,
        val upcomingDebtsWithin7Days: Int,
        val hasClosedToday: Boolean,
        val daysSinceLastBackup: Int?,
        val missingExchangeRateCurrencies: List<String>,
        val openReconciliationVariances: Int
    )

    fun evaluate(input: InsightsSnapshotInput): List<FinancialInsight> {
        val list = mutableListOf<FinancialInsight>()

        if (input.openReconciliationVariances > 0) {
            list += FinancialInsight(
                titleAr = "يوجد فرق جرد نقدي غير مسوّى",
                messageAr = "لديك ${input.openReconciliationVariances} عمليات جرد بوجود فرق نقدي بانتظار المراجعة والاعتماد.",
                severity = InsightSeverity.CRITICAL,
                actionRoute = "reconciliation"
            )
        }
        if (input.unsettledAdvancesOlderThanDays > 0) {
            list += FinancialInsight(
                titleAr = "سلف غير مسواة منذ عدة أيام",
                messageAr = "يوجد ${input.unsettledAdvancesOlderThanDays} سلف مفتوحة مضى عليها أكثر من 5 أيام دون تسوية.",
                severity = InsightSeverity.WARNING,
                actionRoute = "companies"
            )
        }
        if (input.undeliveredCollectionsCount > 0) {
            list += FinancialInsight(
                titleAr = "مقبوضات زبائن لم تُسلّم بعد",
                messageAr = "بحوزتك ${input.undeliveredCollectionsCount} عمليات قبض تحتوي على رصيد نقدي بانتظار التسليم للمحاسب.",
                severity = InsightSeverity.WARNING,
                actionRoute = "companies"
            )
        }
        if (input.unapprovedCompanyExpensesCount > 0) {
            list += FinancialInsight(
                titleAr = "مصاريف شركات بانتظار الاعتماد",
                messageAr = "هناك ${input.unapprovedCompanyExpensesCount} مصروفاً مدفوعاً بانتظار اعتماد المحاسب في مركز التسويات.",
                severity = InsightSeverity.INFO,
                actionRoute = "companies"
            )
        }
        if (input.personalReceivablesCompaniesCount > 0) {
            list += FinancialInsight(
                titleAr = "مستحقات شخصية لدى الشركات",
                messageAr = "لك مبالغ مدفوعة من مالك الشخصي لدى ${input.personalReceivablesCompaniesCount} شركة بانتظار الاسترداد.",
                severity = InsightSeverity.INFO,
                actionRoute = "companies"
            )
        }
        if (input.exceededBudgetNames.isNotEmpty()) {
            list += FinancialInsight(
                titleAr = "تجاوز حد الموازنة الشهرية",
                messageAr = "تجاوزت الموازنة المخصصة للتصنيفات: ${input.exceededBudgetNames.joinToString("، ")}.",
                severity = InsightSeverity.WARNING,
                actionRoute = "personal"
            )
        }
        if (input.upcomingDebtsWithin7Days > 0) {
            list += FinancialInsight(
                titleAr = "اقتراب موعد استحقاق دين",
                messageAr = "لديك ${input.upcomingDebtsWithin7Days} ديون/أقساط تستحق خلال الأيام السبعة القادمة.",
                severity = InsightSeverity.WARNING,
                actionRoute = "personal"
            )
        }
        if (!input.hasClosedToday) {
            list += FinancialInsight(
                titleAr = "لم يتم الإغلاق اليومي بعد",
                messageAr = "راجع حركات اليوم وأغلق اليومية مع جرد النقد وإرسال التقارير للمحاسبين.",
                severity = InsightSeverity.INFO,
                actionRoute = "daily_closing"
            )
        }
        if (input.daysSinceLastBackup == null || input.daysSinceLastBackup > 3) {
            list += FinancialInsight(
                titleAr = "تذكير بالنسخ الاحتياطي المشفر",
                messageAr = if (input.daysSinceLastBackup == null) "لم تقم بإنشاء نسخة احتياطية مشفرة بعد لحماية بياناتك." else "مضى ${input.daysSinceLastBackup} أيام منذ آخر نسخة احتياطية.",
                severity = InsightSeverity.WARNING,
                actionRoute = "backup"
            )
        }
        if (input.missingExchangeRateCurrencies.isNotEmpty()) {
            list += FinancialInsight(
                titleAr = "تقييم صافي الثروة غير مكتمل",
                messageAr = "لا يوجد سعر صرف يدوي للعملات: ${input.missingExchangeRateCurrencies.joinToString("، ")}. أضف السعر يدوياً لاكتمال التقييم.",
                severity = InsightSeverity.INFO,
                actionRoute = "exchange_rates"
            )
        }
        return list
    }
}
