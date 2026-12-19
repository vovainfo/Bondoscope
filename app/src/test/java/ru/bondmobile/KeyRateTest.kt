package ru.bondmobile

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyRateTest {
    private val today = LocalDate.parse("2026-03-10")
    private val history = KeyRateHistory(listOf(
        KeyRateDay("2026-03-06", "14"),
        KeyRateDay("2026-03-09", "16"),
        KeyRateDay("2026-03-10", "15"),
        KeyRateDay("2026-03-11", "5")
    ))
    private val terms = CouponTerms(benchmark = "RREFKEYR", spread = "1.80", paymentDate = "2026-03-12")
    private val bond = Bond("RU000A0TEST1", "TEST1", "Демо", currency = "RUB", coupon = terms)
    private val coupon = Payment("coupon", bond.isin, PaymentKind.COUPON, "2026-03-12", null, null,
        periodStart = "2026-03-07", nominalBefore = "1000")
    private val trade = Trade("buy", bond.isin, TradeSide.BUY, 2, "2026-03-07", null,
        PriceUnit.RUB_WITH_ACCRUED, "1000", null, null, "0")
    private val portfolio = Portfolio(listOf(bond), listOf(trade), listOf(coupon),
        listOf(Quote(bond.isin, trade.date, "99", "1000", "0")))

    private fun current(issue: Bond = bond, events: List<Payment> = listOf(coupon), day: LocalDate = today) =
        PortfolioMath(portfolio.copy(bonds = listOf(issue), payments = events), history).currentCoupon(issue, day.toString())

    @Test
    fun chartUsesEffectiveRatesAndNeverBackfillsBeforeFirstObservation() {
        fun rate(date: String) = history.rateOn(LocalDate.parse(date))?.toPlainString()
        assertNull(rate("2026-03-05"))
        assertEquals("14", rate("2026-03-06"))
        assertEquals("14", rate("2026-03-08"))
        assertEquals("16", rate("2026-03-09"))
        assertEquals("15", rate("2026-03-10"))
        assertEquals("5", rate("2026-03-12"))
    }

    @Test
    fun usesCalendarDaysAcrossWeekendsAndIgnoresObservationsAfterToday() {
        // Sat/Sun at 14%, Mon at 16%, Tue/Wed at 15%. Thursday's payment date is excluded.
        val result = current()
        assertEquals("14.80000000", result.forecast?.average?.toPlainString())
        assertEquals(today, result.forecast?.asOf)
        assertEquals("≈16,60\u00a0%", result.rateLabel())
        assertTrue(bond.couponLabel(result).contains("прогноз"))
        assertEquals("≈15,80\u00a0%", current(day = today.minusDays(2)).rateLabel())
        assertEquals(today.minusDays(4), current(day = today.minusDays(2)).forecast?.asOf)
        assertNull(current(day = LocalDate.parse(coupon.date)).rate)
        assertEquals("≈14,80\u00a0%", current(bond.copy(coupon = terms.copy(spread = "0"))).rateLabel())
        assertEquals("≈14,30\u00a0%", current(bond.copy(coupon = terms.copy(spread = "-0.5"))).rateLabel())
    }

    @Test
    fun prioritizesOfficialRateThenAmountAndNeverPostsForecastPayments() {
        val announced = coupon.copy(amountPerBond = "2")
        val published = current(bond.copy(coupon = terms.copy(rate = "12")), listOf(announced))
        assertEquals("12,00\u00a0%", published.rateLabel())
        assertNull(published.forecast)
        val calculated = current(events = listOf(announced))
        assertEquals("≈14,6\u00a0%", calculated.rateLabel())
        assertNull(calculated.forecast)
        val math = PortfolioMath(portfolio, history)
        assertNull(math.estimate(coupon).amount)
        assertNull(math.overview(LocalDate.parse(coupon.date)).points.last().result)
    }

    @Test
    fun avoidsForecastsWithoutCoverageOrReliableTerms() {
        assertNull(Dashboard(portfolio, today).currentCoupon(bond).rate)
        assertNull(current(bond.copy(coupon = terms.copy(benchmark = "RUONIA"))).rate)
        assertNull(current(bond.copy(coupon = terms.copy(spread = null))).rate)
        assertNull(current(bond.copy(defaultStatus = BondDefaultStatus.DEFAULT)).rate)
        assertNull(current(events = emptyList()).rate)
        assertNull(current(events = listOf(coupon.copy(periodStart = "2026-03-05"))).rate)
        assertNull(current(events = listOf(coupon.copy(periodStart = "2026-03-11"))).rate)
        assertNull(current(events = listOf(coupon.copy(defaultDueDate = coupon.date))).rate)
        assertNull(current(events = listOf(coupon, coupon.copy(id = "a", kind = PaymentKind.AMORTIZATION,
            date = "2026-03-09", amountPerBond = "100"))).rate)
    }

    @Test
    fun weightsForecastsAndKeepsSeparatePortfolioCoverage() {
        val other = bond.copy(isin = "RU000A0TEST2", coupon = CouponTerms(rate = "13", paymentDate = coupon.date))
        val second = NamedPortfolio("second", "Второй")
        val combined = portfolio.copy(bonds = listOf(bond, other), accounts = listOf(defaultPortfolio, second),
            trades = listOf(trade, trade.copy(id = "b", isin = other.isin, quantity = 1, portfolioId = second.id)),
            quotes = portfolio.quotes + Quote(other.isin, trade.date, "102", "500", null))
        val summary = Dashboard(combined, today, keyRates = history).coupons
        assertEquals("15.88", summary.averageRate.toString())
        assertEquals(2, summary.rateCount)
        assertEquals(1, summary.forecastCount)
        assertEquals(0, summary.estimatedRateCount)
        assertEquals(0, Dashboard(combined, today, second.id, history).coupons.forecastCount)
    }

    @Test
    fun parsesBankOfRussiaSoapInLocalDateOrderAndRejectsBadResponses() {
        val xml = """<soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/">
            <soap:Body><KeyRateXMLResponse xmlns="http://web.cbr.ru/"><KeyRateXMLResult><KeyRate xmlns="">
            <KR><DT>2026-03-10T00:00:00+03:00</DT><Rate>15.00</Rate></KR>
            <KR><DT>2026-03-09T00:00:00+03:00</DT><Rate>16.00</Rate></KR>
            </KeyRate></KeyRateXMLResult></KeyRateXMLResponse></soap:Body></soap:Envelope>"""
        fun parse(text: String) = BankOfRussia.decode(text, today.minusDays(1), today)
        assertEquals(listOf(KeyRateDay("2026-03-09", "16.00"), KeyRateDay("2026-03-10", "15.00")), parse(xml))
        for (invalid in listOf("<Fault/>", xml.replace("15.00", "bad"), xml.replace("03-10", "03-11"),
            xml.replace("03-10", "03-09"), "<!DOCTYPE x>$xml")) {
            assertTrue(runCatching { parse(invalid) }.isFailure)
        }
    }
}
