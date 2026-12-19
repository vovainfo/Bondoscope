package ru.bondmobile

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.temporal.ChronoUnit

internal enum class CouponKind(val label: String) {
    FIXED("Фикс"), INFERRED_FIXED("Фикс (расчётный)"), FLOATING("Флоатер"), OTHER("Тип купона неизвестен")
}

internal data class CurrentCoupon(
    val kind: CouponKind, val rate: BigDecimal?, val matchedThrough: String? = null,
    val rateIsEstimated: Boolean = false
)

internal val CouponTerms.typeDescription: String?
    get() = details ?: bondType?.takeUnless { it.equals("Амортизируемая облигация", ignoreCase = true) }

internal val Bond.couponKind: CouponKind
    get() = when {
        coupon?.bondType?.contains("с плавающим купоном", ignoreCase = true) == true -> CouponKind.FLOATING
        coupon?.details?.startsWith("Плавающий", ignoreCase = true) == true -> CouponKind.FLOATING
        coupon?.bondType?.contains("с фиксированным", ignoreCase = true) == true -> CouponKind.FIXED
        coupon?.details?.startsWith("Фиксированный", ignoreCase = true) == true -> CouponKind.FIXED
        coupon?.benchmark != null -> CouponKind.FLOATING
        else -> CouponKind.OTHER
    }

private const val MIN_MATCHING_COUPONS = 3
private val annualPercentDays = BigDecimal(36500)

internal fun estimateCouponRate(
    bond: Bond, today: String, date: String, nominal: BigDecimal?, schedule: List<Payment>
): BigDecimal? {
    val payment = schedule.singleOrNull { it.kind == PaymentKind.COUPON && it.date == date } ?: return null
    val start = payment.periodStart ?: return null
    if (start > today || date <= today || payment.requiresVerification(bond)) return null
    if (schedule.any { it.kind != PaymentKind.COUPON && it.date > start && it.date < date }) return null
    val periodNominal = payment.nominalBefore?.toBigDecimalOrNull()
    val balance = nominal ?: periodNominal ?: return null
    if (balance.signum() <= 0 || periodNominal != null && balance.compareTo(periodNominal) != 0) return null
    val amount = payment.amountPerBond?.toBigDecimalOrNull() ?: return null
    val days = ChronoUnit.DAYS.between(LocalDate.parse(start), LocalDate.parse(date))
    return (amount * annualPercentDays).divide(balance * days.toBigDecimal(), 8, RoundingMode.HALF_UP)
}

internal fun matchingCouponHorizon(
    bond: Bond, today: String, rate: BigDecimal, nominal: BigDecimal, schedule: List<Payment>
): String? {
    val terms = bond.coupon ?: return null
    if (terms.typeDescription != null || terms.spread != null || terms.benchmark != null ||
        rate.signum() <= 0 || nominal.signum() <= 0) return null

    val lastKnown = schedule.asSequence()
        .filter { it.kind == PaymentKind.COUPON && it.amountPerBond != null && it.date > today }
        .maxOfOrNull { it.date } ?: return null
    if (bond.maturity?.let { lastKnown > it } == true) return null
    val events = schedule.filter { it.date > today && it.date <= lastKnown }.groupBy { it.date }.toSortedMap()
    if (events.size < MIN_MATCHING_COUPONS || events.firstKey() != terms.paymentDate) return null

    var balance = nominal
    var previous: String? = null
    for ((date, payments) in events) {
        // A principal payment between coupon dates makes the period's calculation base uncertain.
        val coupon = payments.singleOrNull { it.kind == PaymentKind.COUPON } ?: return null
        val start = coupon.periodStart ?: return null
        if (start >= date) return null
        if (previous == null) {
            if (start > today || schedule.any { it.affectsNominal && it.date > start && it.date <= today }) return null
        } else if (start != previous) return null
        if (payments.any { it.requiresVerification(bond) }) return null
        val amount = coupon.amountPerBond?.toBigDecimalOrNull() ?: return null
        val days = ChronoUnit.DAYS.between(LocalDate.parse(start), LocalDate.parse(date))
        val expected = (balance * rate * days.toBigDecimal()).divide(annualPercentDays, 2, RoundingMode.HALF_UP)
        if (amount.signum() <= 0 || amount.compareTo(expected) != 0) return null

        // The coupon is earned on the balance before same-day amortization.
        if (date != lastKnown) {
            for (payment in payments) {
                if (payment.kind == PaymentKind.COUPON) continue
                if (payment.kind == PaymentKind.REDEMPTION) return null
                balance -= payment.amountPerBond?.toBigDecimalOrNull() ?: return null
            }
            if (balance.signum() <= 0) return null
        }
        previous = date
    }
    return lastKnown
}

internal class CouponSummary(holdings: List<Holding>, couponFor: (Bond) -> CurrentCoupon) {
    val averageRate: BigDecimal?
    val rateCount: Int
    val nominalCount: Int
    val fixedShare: BigDecimal?
    val floatingShare: BigDecimal?
    val otherShare: BigDecimal?
    val inferredCount: Int
    val estimatedRateCount: Int

    init {
        var nominal = BigDecimal.ZERO
        var fixed = BigDecimal.ZERO
        var floating = BigDecimal.ZERO
        var ratedNominal = BigDecimal.ZERO
        var weightedRates = BigDecimal.ZERO
        var withNominal = 0
        var withRate = 0
        var inferred = 0
        var estimated = 0
        for (holding in holdings) {
            val weight = holding.couponWeight ?: continue
            nominal += weight
            withNominal++
            val coupon = couponFor(holding.bond)
            when (coupon.kind) {
                CouponKind.FIXED, CouponKind.INFERRED_FIXED -> {
                    fixed += weight
                    if (coupon.kind == CouponKind.INFERRED_FIXED) inferred++
                }
                CouponKind.FLOATING -> floating += weight
                CouponKind.OTHER -> Unit
            }
            val rate = coupon.rate ?: continue
            if (coupon.rateIsEstimated) estimated++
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
        inferredCount = inferred
        estimatedRateCount = estimated
    }
}

internal val Holding.couponWeight: BigDecimal?
    get() = clean.nominalAmount?.takeIf { it.signum() > 0 }
