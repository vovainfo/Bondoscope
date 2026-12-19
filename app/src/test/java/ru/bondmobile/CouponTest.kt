package ru.bondmobile

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    private val amortizing = fixed.copy(coupon = CouponTerms(bondType = "Амортизируемая облигация",
        rate = "12.5", paymentDate = date))
    private val first = Payment("first", fixed.isin, PaymentKind.COUPON, date, null, "10.27", "2026-02-10")
    private val second = first.copy(id = "second", periodStart = date, date = "2026-04-12", amountPerBond = "8.49")
    private val third = first.copy(id = "third", periodStart = second.date, date = "2026-05-10", amountPerBond = "7.67")
    private val fourth = first.copy(id = "fourth", periodStart = third.date, date = "2026-06-09", amountPerBond = null)
    private val principal = Payment("principal", fixed.isin, PaymentKind.AMORTIZATION, date, null, "200")
    private val schedule = listOf(principal, third, first, second, fourth)
    private val portfolio = data.copy(bonds = listOf(amortizing, floating), payments = schedule)

    private fun classify(events: List<Payment>, bond: Bond = amortizing) =
        PortfolioMath(portfolio.copy(payments = events)).currentCoupon(bond, today.toString())

    @Test
    fun infersFixedFromConsecutiveKnownCouponsAndUsesTheBalanceBeforeAmortization() {
        val dashboard = Dashboard(portfolio, today)
        val coupon = dashboard.currentCoupon(amortizing)
        assertEquals(CouponKind.INFERRED_FIXED, coupon.kind)
        assertEquals(third.date, coupon.matchedThrough)
        assertEquals("12.5", coupon.rate.toString())
        assertEquals(1, dashboard.coupons.inferredCount)
        assertEquals("80.00", dashboard.coupons.fixedShare.toString())
        assertEquals("20.00", dashboard.coupons.floatingShare.toString())
        assertNull(dashboard.coupons.otherShare)
        assertEquals("13.20", dashboard.coupons.averageRate.toString())
        assertEquals(0, Dashboard(portfolio, today, reserve.id).coupons.inferredCount)
        assertEquals(CouponKind.OTHER, Dashboard(portfolio, LocalDate.parse(date)).currentCoupon(amortizing).kind)
    }

    @Test
    fun keepsPublishedTypesAndBenchmarkAheadOfCalendarInference() {
        assertEquals(CouponKind.FIXED, classify(schedule, fixed).kind)
        fun withTerms(terms: CouponTerms) = classify(schedule, amortizing.copy(coupon = terms)).kind
        val terms = amortizing.coupon!!
        assertEquals(CouponKind.FLOATING, withTerms(terms.copy(benchmark = "RUONIA")))
        assertEquals(CouponKind.FLOATING, withTerms(terms.copy(bondType = "Облигация с плавающим купоном")))
        assertEquals(CouponKind.OTHER, withTerms(terms.copy(details = "Переменный купон")))
        assertEquals(CouponKind.OTHER, withTerms(terms.copy(spread = "1.5")))
        assertEquals(CouponKind.OTHER, withTerms(terms.copy(rate = null)))
        assertEquals(CouponKind.OTHER, withTerms(terms.copy(rate = "0")))
        assertEquals(CouponKind.INFERRED_FIXED, withTerms(terms.copy(bondType = null)))
    }

    @Test
    fun rejectsSparseInconsistentOrUnverifiedCashFlows() {
        val cases = listOf(
            listOf(first, principal, second),
            listOf(first, principal, second.copy(amountPerBond = null), third, fourth.copy(amountPerBond = "8.22")),
            listOf(first, principal, second.copy(periodStart = "2026-03-13"), third),
            listOf(first.copy(periodStart = null), principal, second, third),
            listOf(first, principal.copy(amountPerBond = null), second, third),
            listOf(first, principal.copy(date = "2026-03-13"), second, third),
            listOf(first, principal, second, third.copy(defaultDueDate = third.date)),
            listOf(first, principal, second, third.copy(source = "MANUAL")),
            listOf(first, principal, second, third, fourth.copy(amountPerBond = "8.23"))
        )
        for (events in cases) assertEquals(events.toString(), CouponKind.OTHER, classify(events).kind)
        assertEquals(CouponKind.OTHER, classify(schedule, amortizing.copy(defaultStatus = BondDefaultStatus.DEFAULT)).kind)
        val noBase = Dashboard(portfolio.copy(quotes = emptyList()), today)
        assertEquals(CouponKind.OTHER, noBase.currentCoupon(amortizing).kind)
        val mismatch = Dashboard(portfolio.copy(payments = cases.last()), today).coupons
        assertEquals("80.00", mismatch.otherShare.toString())
        assertEquals("13.20", mismatch.averageRate.toString())
    }

    @Test
    fun showsTheKeyRateNameInFormulasAndWithoutASpread() {
        val terms = CouponTerms(benchmark = "RREFKEYR", spread = "1.80")
        assertEquals("Ключевая ставка ЦБ + 1,8 п.п.", floating.copy(coupon = terms).couponFormula())
        assertEquals("Ключевая ставка ЦБ", terms.copy(spread = null).benchmarkLabel)
        assertEquals("Ключевая ставка ЦБ", floating.copy(coupon = terms.copy(spread = "0")).couponFormula())
        assertEquals("RUONIA − 0,25 п.п.", floating.couponFormula())
        assertNull(CouponTerms().benchmarkLabel)
    }

    @Test
    fun showsEstimatedRateAlongsideFormulaAndIncludesItInTheWeightedAverage() {
        val floater = floating.copy(coupon = CouponTerms(benchmark = "RREFKEYR", spread = "4.00", paymentDate = date))
        val payment = first.copy(isin = floater.isin, amountPerBond = "14.79", nominalBefore = "1000")
        val portfolio = data.copy(bonds = listOf(fixed, floater), payments = data.payments + payment,
            quotes = listOf(data.quotes.first(), data.quotes.last().copy(nominal = "1000")))
        val dashboard = Dashboard(portfolio, today)
        val coupon = dashboard.currentCoupon(floater)
        assertEquals("Флоатер · ≈18,0\u00a0% годовых · Ключевая ставка ЦБ + 4 п.п.", floater.couponLabel(coupon))
        assertEquals("17.99450000", coupon.rate.toString())
        assertEquals(1, dashboard.coupons.estimatedRateCount)
        assertEquals(2, dashboard.coupons.rateCount)
        assertEquals("14.70", dashboard.coupons.averageRate.toString())
        assertEquals(0, Dashboard(portfolio, today, DEFAULT_PORTFOLIO_ID).coupons.estimatedRateCount)
        val published = Dashboard(portfolio.copy(bonds = listOf(fixed, floating)), today)
        assertEquals("16", published.currentCoupon(floating).rate.toString())
        assertEquals(0, published.coupons.estimatedRateCount)
    }

    @Test
    fun rejectsEstimatesForIncompleteUnverifiedOrWrongPeriods() {
        val bond = amortizing.copy(coupon = CouponTerms(benchmark = "RUONIA", paymentDate = date))
        val payment = first.copy(nominalBefore = "1000")
        for (invalid in listOf(payment.copy(periodStart = null), payment.copy(amountPerBond = null),
            payment.copy(periodStart = "2026-03-02"), payment.copy(date = "2026-03-13"),
            payment.copy(nominalBefore = "900"), payment.copy(defaultDueDate = date))) {
            assertNull(classify(listOf(invalid), bond).rate)
        }
        assertNull(classify(listOf(payment, principal.copy(date = "2026-03-04")), bond).rate)
        assertNull(classify(listOf(payment, payment.copy(id = "duplicate")), bond).rate)
        assertNull(classify(listOf(payment), bond.copy(defaultStatus = BondDefaultStatus.DEFAULT)).rate)
        val math = PortfolioMath(portfolio.copy(payments = listOf(payment)))
        assertNull(math.currentCoupon(bond, date).rate)
        assertEquals(0, classify(listOf(payment.copy(amountPerBond = "0")), bond).rate?.signum())
    }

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
        assertNull(math.currentCoupon(fixed, today.toString()).rate)
        assertEquals("12.5", math.currentCoupon(fixed, payment.date).rate.toString())
        assertNull(math.currentCoupon(fixed, date).rate)
        assertNull(math.currentCoupon(fixed.copy(coupon = CouponTerms(rate = "5")), today.toString()).rate)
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
    fun historyUsesEachPeriodsRateQuantityAndRemainingNominal() {
        val prior = first.copy(id = "prior", periodStart = "2026-01-28", date = "2026-02-27", couponRate = "10")
        val other = first.copy(isin = floating.isin, id = "other", couponRate = "16")
        val sale = buy.copy(id = "sale", date = "2026-02-28", quantity = 1, side = TradeSide.SELL)
        val history = data.copy(trades = data.trades + sale, payments = data.payments + listOf(
            prior, first.copy(periodStart = prior.date, couponRate = "12.5"), other))
        val dashboard = Dashboard(history, today)
        val points = dashboard.overview.points
        assertEquals(listOf("11.20", "11.20", "13.38", "13.90", "13.90"),
            points.map { it.weightedCouponRate?.toPlainString() })
        assertEquals(dashboard.coupons.averageRate, points.last().weightedCouponRate)
        assertTrue(points.all { it.positionsWithCouponRate == 2 && !it.couponRateIsApproximate })
        assertTrue(Dashboard(history, today, reserve.id).overview.points.all {
            it.weightedCouponRate?.toPlainString() == "16.00"
        })
    }

    @Test
    fun distinguishesCalendarGapsPartialRatesAndZeroFromCurrentTerms() {
        val zero = first.copy(periodStart = buy.date, date = "2026-02-26", couponRate = "0")
        val next = first.copy(id = "next", periodStart = "2026-02-27", date = "2026-02-28",
            amountPerBond = "0.30", nominalBefore = "1000")
        val points = Dashboard(data.copy(payments = listOf(zero, next)), today).overview.points
        assertEquals("0.00", points[0].weightedCouponRate.toString())
        assertEquals(1, points[0].positionsWithCouponRate)
        assertNull(points[1].weightedCouponRate)
        assertEquals("10.95", points[2].weightedCouponRate.toString())
        assertTrue(points[2].couponRateIsApproximate)
        assertNull(points[3].weightedCouponRate)
        assertEquals(2, points.last().positionsWithCouponRate)
        val unverified = zero.copy(defaultDueDate = zero.date)
        assertNull(Dashboard(data.copy(payments = listOf(unverified)), today).overview.points.first().weightedCouponRate)
    }

    @Test
    fun restoresRatesAndAcceptsBackupsBeforeHistoricalRates() {
        val withRate = data.copy(payments = listOf(first.copy(couponRate = "12.5")))
        val bytes = ByteArrayOutputStream().apply { Backup.write(withRate, this) }.toByteArray()
        assertEquals(withRate, Backup.read(bytes.inputStream(), today))
        val json = JSONObject(String(bytes))
        json.getJSONArray("payments").getJSONObject(0).remove("couponRate")
        for (version in 1..2) {
            json.put("version", version)
            assertEquals(first, Backup.read(json.toString().byteInputStream(), today).payments.single())
        }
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
