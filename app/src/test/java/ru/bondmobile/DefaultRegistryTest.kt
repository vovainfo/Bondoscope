package ru.bondmobile

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.YearMonth

class DefaultRegistryTest {
    private val today = LocalDate.parse("2026-12-18")
    private val isin = "RU0000000001"
    private val other = "RU0000000002"
    private val bond = Bond(isin, isin, "Демо", defaultStatus = BondDefaultStatus.TECHNICAL_DEFAULT)
    private val buy = Trade("buy", isin, TradeSide.BUY, 2, "2026-11-01", null,
        PriceUnit.RUB_WITH_ACCRUED, "1000", null, null, "0")
    private val coupon = Payment("coupon", isin, PaymentKind.COUPON, "2026-11-21", null, "15.99")
    private val offer = DefaultEvent(other, "2026-12-15", null)

    private fun page(number: Int, id: Int, issuer: Long, date: String) = JSONObject("""
        {"page":{"size":1,"totalElements":2,"totalPages":2,"number":$number},
         "list":[{"id":$id,"organizationId":$issuer,"instrumentIsin":"$other",
           "technicalDefaultDate":"${date}T00:00:00","defaultState":"Технический дефолт","liabilityType":"Оферта"}]}
    """)

    @Test
    fun usesIssuerIdAndEarliestViolationAcrossPages() = runBlocking {
        val registry = DefaultRegistry.load(today) { index ->
            if (index == 0) page(0, 10, 7, "2026-12-16") else page(1, 11, 7, offer.date)
        }
        assertEquals(offer.date, bond.withDefaultHistory(registry.events(7)).firstDefaultDate)
        assertEquals(bond, bond.withDefaultHistory(registry.events(8)))
        assertTrue(registry.events(null).isEmpty())
    }

    @Test
    fun rejectsIncompleteRepeatedOrInvalidPages() = runBlocking {
        val invalid = listOf(page(1, 10, 7, offer.date), page(0, 11, 7, offer.date),
            page(1, 11, 7, "2026-02-30"), page(1, 11, 7, "2026-12-19"),
            page(1, 11, 7, offer.date).put("list", org.json.JSONArray()))
        invalid.forEach { bad ->
            val result = runCatching {
                DefaultRegistry.load(today) { if (it == 0) page(0, 10, 7, offer.date) else bad }
            }
            assertTrue(result.isFailure)
        }
    }

    @Test
    fun anotherIssuesOfferRestoresEarlierCouponButKeepsBoundaryAndLaterDatesUnderReview() {
        val checked = bond.withDefaultHistory(listOf(offer))
        val sameDay = coupon.copy(id = "same", date = offer.date)
        val later = coupon.copy(id = "later", date = "2026-12-17")
        val future = coupon.copy(id = "future", date = "2026-12-21")
        val payments = listOf(coupon, sameDay, later, future).matchDefaults(listOf(offer))
        assertTrue(payments.all { it.defaultDueDate == null })
        val math = PortfolioMath(Portfolio(listOf(checked), listOf(buy), payments))
        assertEquals(PaymentStatus.BY_CALENDAR, math.paymentStatus(coupon, today.toString()))
        assertEquals(PaymentStatus.UNVERIFIED, math.paymentStatus(sameDay, today.toString()))
        assertEquals(PaymentStatus.UNVERIFIED, math.paymentStatus(later, today.toString()))
        assertEquals(PaymentStatus.PLANNED, math.paymentStatus(future, today.toString()))
        assertEquals("31.98", math.overview(today).receivedCoupons.toPlainString())
        val history = math.monthlyReceipts(today)
        assertFalse(history.getValue(YearMonth.of(2026, 11)).incomplete)
        assertTrue(history.getValue(YearMonth.of(2026, 12)).incomplete)
        assertEquals(setOf("same", "later"), math.resultExclusions(today).single().incompletePayments.map { it.id }.toSet())
    }

    @Test
    fun matchesOnlyTheCorrectIssueAndLiabilityEvenWhenTheDueDateMoved() {
        val weekend = coupon.copy(id = "weekend", date = "2026-12-12")
        val amortization = weekend.copy(id = "amort", kind = PaymentKind.AMORTIZATION)
        val another = weekend.copy(id = "other", isin = other)
        val event = DefaultEvent(isin, "2026-12-14", PaymentKind.COUPON)
        val events = listOf(event)
        val checked = bond.withDefaultHistory(events)
        val rows = listOf(coupon, weekend, amortization, another).matchDefaults(events)
        assertEquals(listOf(null, event.date, null, null), rows.map { it.defaultDueDate })
        assertTrue(rows[1].requiresVerification(checked))
        assertFalse(rows[2].requiresVerification(checked))
        val exact = weekend.copy(id = "exact", date = event.date)
        assertEquals(listOf(null, event.date), listOf(weekend, exact).matchDefaults(events).map { it.defaultDueDate })
        assertEquals(listOf(null, event.date), listOf(rows[1], exact).matchDefaults(events).map { it.defaultDueDate })
        assertNull(listOf(coupon).matchDefaults(events).single().defaultDueDate)
        val principal = amortization.copy(kind = PaymentKind.PRINCIPAL)
        assertEquals(event.date, listOf(principal).matchDefaults(listOf(event.copy(kind = PaymentKind.REDEMPTION)))
            .single().defaultDueDate)
    }

    @Test
    fun preservesHistoryOnMissingRecordsOrFlagRemovalAndNeverMovesTheBoundaryForward() {
        assertTrue(coupon.requiresVerification(bond))
        val known = bond.withDefaultHistory(listOf(offer))
        assertEquals(known, known.withDefaultHistory(emptyList()))
        assertEquals(known, known.withDefaultHistory(listOf(offer.copy(date = "2026-12-16"))))
        val cleared = Moex().readDefaultStatus(known, "0", "0", today)
        assertFalse(coupon.requiresVerification(cleared))
        assertTrue(cleared.requiresPaymentVerification(offer.date))
        assertFalse(cleared.requiresPaymentVerification("2026-12-19"))
        val old = cleared.copy(firstDefaultDate = null, paymentsUnverifiedThrough = "2026-11-30")
        assertNull(old.withDefaultHistory(listOf(offer)).firstDefaultDate)
    }

    @Test
    fun verifiesRedemptionBeforeClosingAPositionAndCountsEarlierAmortization() {
        val event = DefaultEvent(isin, "2026-12-14", PaymentKind.REDEMPTION)
        val checked = bond.copy(nominal = "1000", nominalDate = buy.date).withDefaultHistory(listOf(event))
        val payments = listOf(coupon.copy(kind = PaymentKind.AMORTIZATION, amountPerBond = "100"),
            coupon.copy(id = "redemption", date = "2026-12-12", kind = PaymentKind.REDEMPTION,
                amountPerBond = "900")).matchDefaults(listOf(event))
        assertNull(payments.redemptionDate(checked))
        val math = PortfolioMath(Portfolio(listOf(checked), listOf(buy), payments))
        assertEquals("900", math.remainingNominal(checked, today.toString())?.toPlainString())
        assertEquals("200", math.overview(today).receivedPrincipal.toPlainString())
        assertEquals(2L, math.overview(today).holdings.single().quantity)
    }

    @Test
    fun restoresEvidenceAndKeepsOlderBackupsConservative() {
        val portfolio = Portfolio(listOf(bond.withDefaultHistory(listOf(offer))), listOf(buy),
            listOf(coupon.copy(defaultDueDate = "2026-11-23")))
        val json = JSONObject(ByteArrayOutputStream().apply { Backup.write(portfolio, this) }.toString("UTF-8"))
        fun restored() = Backup.read(json.toString().byteInputStream(), today)
        assertEquals(portfolio, restored())
        json.getJSONArray("bonds").getJSONObject(0).remove("firstDefaultDate")
        json.getJSONArray("payments").getJSONObject(0).remove("defaultDueDate")
        for (version in 1..2) {
            json.put("version", version)
            val legacy = restored()
            assertNull(legacy.bonds.single().firstDefaultDate)
            assertNull(legacy.payments.single().defaultDueDate)
            assertTrue(legacy.payments.single().requiresVerification(legacy.bonds.single()))
        }
    }
}
