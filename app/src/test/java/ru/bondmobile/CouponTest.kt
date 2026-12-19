package ru.bondmobile

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.LocalDate

class CouponTest {
    private val today = LocalDate.parse("2026-03-01")
    private val date = "2026-03-12"
    private val fixed = Bond("RU000A0TEST1", "TEST1", "Фикс", currency = "RUB",
        coupon = Moex().decodeCoupon(mapOf(
            "BOND_TYPE" to "Облигация с фиксированным (известным) купоном",
            "COUPON_DETAILS" to "Фиксированный с известными купонами",
            "COUPONPERCENT" to "12.5", "COUPONDATE" to date)))
    private val floating = fixed.copy(isin = "RU000A0TEST2", secid = "TEST2", name = "Флоатер",
        coupon = Moex().decodeCoupon(mapOf(
            "BOND_TYPE" to "Облигация с плавающим купоном", "COUPON_BENCHMARK" to "RUONIA",
            "COUPON_BENCHMARK_SPREAD" to "-0.25", "COUPONDATE" to date, "COUPONPERCENT" to "16")))
    private val buy = Trade("a", fixed.isin, TradeSide.BUY, 2, "2026-02-25", null,
        PriceUnit.RUB_WITH_ACCRUED, "980", null, null, "0")
    private val reserve = NamedPortfolio("reserve", "Резерв")
    private val data = Portfolio(listOf(fixed, floating),
        listOf(buy, buy.copy(id = "b", isin = floating.isin, portfolioId = reserve.id, quantity = 1)),
        payments = listOf(Payment("amort", fixed.isin, PaymentKind.AMORTIZATION, "2026-02-27", null, "250")),
        quotes = listOf(Quote(fixed.isin, buy.date, "99", "1000", "1"),
            Quote(floating.isin, buy.date, null, "500", null)), accounts = listOf(defaultPortfolio, reserve))

    @Test
    fun weightsRatesAndTypesByRemainingNominalEvenWithoutMarketPrices() {
        assertEquals(CouponKind.FIXED, fixed.couponKind)
        assertEquals(CouponKind.FLOATING, floating.couponKind)
        assertEquals("RUONIA", floating.coupon?.benchmark)
        assertEquals("-0.25", floating.coupon?.spread)
        val summary = Dashboard(data, today).coupons
        assertEquals("13.38", summary.averageRate.toString())
        assertEquals("75.00", summary.fixedShare.toString())
        assertEquals("25.00", summary.floatingShare.toString())
        assertEquals(2, summary.rateCount)
        assertNull(summary.otherShare)
        val scoped = Dashboard(data, today, reserve.id).coupons
        assertEquals("16.00", scoped.averageRate.toString())
        assertEquals("100.00", scoped.floatingShare.toString())
    }

    @Test
    fun excludesUnannouncedRateButKeepsItsShareAndAcceptsExplicitZero() {
        val unknown = Moex().decodeCoupon(mapOf("COUPONDATE" to date, "COUPON_BENCHMARK" to "RUONIA",
            "COUPON_BENCHMARK_SPREAD" to "1.30"))
        val zero = fixed.copy(coupon = fixed.coupon!!.copy(rate = "0"))
        val portfolio = data.copy(bonds = listOf(zero, floating.copy(coupon = unknown)))
        val summary = Dashboard(portfolio, today).coupons
        assertEquals("0.00", summary.averageRate.toString())
        assertEquals(1, summary.rateCount)
        assertEquals("25.00", summary.floatingShare.toString())
        assertNull(Dashboard(portfolio, today, reserve.id).coupons.averageRate)
    }

    @Test
    fun excludesExpiredAndFuturePeriodsAndDoesNotGuessFromChangingPayments() {
        val payment = Payment("coupon", fixed.isin, PaymentKind.COUPON, "2026-03-02", null, "15")
        val portfolio = data.copy(payments = listOf(payment, payment.copy(id = "next", date = date, amountPerBond = "20")))
        val math = PortfolioMath(portfolio)
        assertNull(math.couponRate(fixed, today.toString()))
        assertEquals("12.5", math.couponRate(fixed, payment.date).toString())
        assertNull(math.couponRate(fixed, date))
        assertNull(math.couponRate(fixed.copy(coupon = CouponTerms(rate = "5")), today.toString()))
        val variable = fixed.copy(coupon = CouponTerms(details = "Переменный купон"))
        assertEquals(CouponKind.OTHER, variable.couponKind)
        val summary = Dashboard(data.copy(bonds = listOf(variable, floating)), today).coupons
        assertEquals("75.00", summary.otherShare.toString())
        assertEquals("0.00", summary.fixedShare.toString())
    }

    @Test
    fun missingNominalDoesNotDistortAverageOrShares() {
        val partial = Dashboard(data.copy(quotes = data.quotes.take(1)), today).coupons
        assertEquals(1, partial.nominalCount)
        assertEquals(1, partial.rateCount)
        assertEquals("12.50", partial.averageRate.toString())
        assertEquals("100.00", partial.fixedShare.toString())
        val empty = Dashboard(data.copy(quotes = emptyList()), today).coupons
        assertNull(empty.fixedShare)
        assertNull(empty.floatingShare)
        assertNull(empty.averageRate)
    }

    @Test
    fun restoresCouponTermsAndReadsOlderBackupsWithoutThem() {
        val json = ByteArrayOutputStream().apply { Backup.write(data, this) }.toString("UTF-8")
        fun read(text: String) = Backup.read(text.byteInputStream(), today)
        assertEquals(data, read(json))
        val legacy = JSONObject(json)
        val bonds = legacy.getJSONArray("bonds")
        for (i in 0 until bonds.length()) bonds.getJSONObject(i).remove("coupon")
        val oldData = data.copy(bonds = data.bonds.map { it.copy(coupon = null) })
        assertEquals(oldData, read(legacy.toString()))
        legacy.put("version", 1).remove("portfolios")
        assertEquals(oldData.bonds, read(legacy.toString()).bonds)
    }
}
