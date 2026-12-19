package ru.bondmobile

import java.math.BigDecimal
import java.math.RoundingMode

internal enum class CouponKind { FIXED, FLOATING, OTHER }

internal val Bond.couponKind: CouponKind
    get() = when {
        coupon?.bondType?.contains("с плавающим купоном", ignoreCase = true) == true -> CouponKind.FLOATING
        coupon?.bondType?.contains("с фиксированным", ignoreCase = true) == true -> CouponKind.FIXED
        coupon?.details?.startsWith("Фиксированный", ignoreCase = true) == true -> CouponKind.FIXED
        coupon?.benchmark != null -> CouponKind.FLOATING
        else -> CouponKind.OTHER
    }

internal class CouponSummary(holdings: List<Holding>, rateFor: (Bond) -> BigDecimal?) {
    val averageRate: BigDecimal?
    val rateCount: Int
    val nominalCount: Int
    val fixedShare: BigDecimal?
    val floatingShare: BigDecimal?
    val otherShare: BigDecimal?

    init {
        var nominal = BigDecimal.ZERO
        var fixed = BigDecimal.ZERO
        var floating = BigDecimal.ZERO
        var ratedNominal = BigDecimal.ZERO
        var weightedRates = BigDecimal.ZERO
        var withNominal = 0
        var withRate = 0
        for (holding in holdings) {
            val weight = holding.couponWeight ?: continue
            nominal += weight
            withNominal++
            when (holding.bond.couponKind) {
                CouponKind.FIXED -> fixed += weight
                CouponKind.FLOATING -> floating += weight
                CouponKind.OTHER -> Unit
            }
            val rate = rateFor(holding.bond) ?: continue
            weightedRates += weight * rate
            ratedNominal += weight
            withRate++
        }
        fun share(amount: BigDecimal) = if (nominal.signum() == 0) null
            else amount.movePointRight(2).divide(nominal, 2, RoundingMode.HALF_UP)
        fixedShare = share(fixed)
        floatingShare = share(floating)
        otherShare = (nominal - fixed - floating).takeIf { it.signum() > 0 }?.let(::share)
        averageRate = if (withRate == 0) null else weightedRates.divide(ratedNominal, 2, RoundingMode.HALF_UP)
        nominalCount = withNominal
        rateCount = withRate
    }
}

internal val Holding.couponWeight: BigDecimal?
    get() = clean.nominalAmount?.takeIf { it.signum() > 0 }
