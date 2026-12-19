package ru.bondmobile

import org.json.JSONObject
import org.json.JSONTokener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth

class PortfolioTest {
    private val isin = "RU000A0JXQ85"
    private val bond = Bond(isin, isin, "Облигация А", "TQCB", currency = "RUB")
    private fun day(value: String) = LocalDate.parse(value)

    @Test
    fun calculatesCostAndResultWithPartialSaleAndScheduledPayments() {
        val buy = Trade("buy", isin, TradeSide.BUY, 10, "2025-05-05", null, PriceUnit.PERCENT,
            "98", "1000", "8", "5")
        val sell = Trade("sell", isin, TradeSide.SELL, 3, "2025-05-06", null, PriceUnit.RUB_WITH_ACCRUED,
            "1000", null, null, "3")
        val coupon = Payment("coupon", isin, PaymentKind.COUPON, "2025-05-07", "2025-05-06", "20")
        val amortization = Payment("amort", isin, PaymentKind.AMORTIZATION, "2025-05-09", "2025-05-08", "100")
        val quotes = listOf(Quote(isin, "2025-05-06", "97", "1000", "12"),
            Quote(isin, "2025-05-09", "100", "900", "0"))
        val math = PortfolioMath(Portfolio(listOf(bond), listOf(buy, sell), listOf(coupon, amortization), quotes))
        val before = math.overview(day("2025-05-06"))
        assertEquals(7L, before.holdings.single().quantity)
        assertMoney("6874", before.points.last().value)
        assertMoney("-14", before.points.last().result)
        val after = math.overview(day("2025-05-09"))
        assertMoney("6300", after.points.last().value)
        assertMoney("252", after.points.last().result)
        assertMoney("140", after.receivedCoupons)
        assertMoney("700", after.receivedPrincipal)
    }

    @Test
    fun determinesCouponEligibilityBySettlementAndKeepsUnknownAmounts() {
        val oldBuy = Trade("old", isin, TradeSide.BUY, 8, "2025-03-02", "2025-03-03", PriceUnit.RUB_WITH_ACCRUED,
            "1000", null, null, "0")
        val laterBuy = oldBuy.copy(id = "later", quantity = 3, date = "2025-03-07", settlement = "2025-03-11")
        val sale = laterBuy.copy(id = "sale", side = TradeSide.SELL, quantity = 2, settlement = "2025-03-10")
        val coupon = Payment("coupon", isin, PaymentKind.COUPON, "2025-03-11", "2025-03-10", "20")
        val math = PortfolioMath(Portfolio(listOf(bond), listOf(oldBuy, laterBuy, sale), listOf(coupon)))
        assertMoney("120", math.estimate(coupon).amount)
        assertEquals(6L, math.estimate(coupon.copy(amountPerBond = null)).units)
        assertNull(math.estimate(coupon.copy(amountPerBond = null)).amount)
        assertEquals(9L, math.estimate(coupon.copy(recordDate = null)).units)
        val withoutSettlement = PortfolioMath(Portfolio(listOf(bond), listOf(oldBuy, laterBuy.copy(settlement = null))))
        assertEquals(11L, withoutSettlement.estimate(coupon).units)
    }

    @Test
    fun estimatesValueAfterAmortizationAndAppliesRedemptionOnCalendarDate() {
        val buy = Trade("buy", isin, TradeSide.BUY, 2, "2025-05-02", null, PriceUnit.RUB_WITH_ACCRUED,
            "1000", null, null, "0")
        val quote = Quote(isin, "2025-05-05", "99", "1000", "10")
        val amortization = Payment("amort", isin, PaymentKind.AMORTIZATION, "2025-05-06", null, "100")
        val scheduled = Payment("redeem", isin, PaymentKind.REDEMPTION, "2025-05-07", null, "900")
        val base = Portfolio(listOf(bond), listOf(buy), listOf(amortization, scheduled), listOf(quote))
        val math = PortfolioMath(base)
        val before = math.overview(day("2025-05-06"))
        val holding = before.holdings.single()
        assertEquals(2L, holding.quantity)
        assertEquals(quote.date, holding.quoteDate)
        assertTrue(holding.priceIsEstimated)
        assertMoney("1782", holding.cleanValue)
        assertNull(holding.accruedValue)
        assertEquals(ValuationIssue.AccruedAfterPrincipal(amortization.date), holding.accruedIssue)
        assertMoney("1782", before.points.last().value)
        assertTrue(before.points.last().usesEstimatedCleanPrice)
        assertTrue(before.points.last().valueIsPartial)
        assertMoney("-18", before.premium.amount)
        assertMoney("200", before.receivedPrincipal)

        val refreshed = PortfolioMath(base.copy(quotes = base.quotes + quote.copy(
            date = amortization.date, cleanPercent = "98", nominal = "900", accrued = "2"
        ))).overview(day(amortization.date))
        assertMoney("1764", refreshed.points.last().cleanValue)
        assertMoney("4", refreshed.points.last().accruedValue)
        assertMoney("1768", refreshed.points.last().value)
        assertFalse(refreshed.points.last().usesEstimatedValuation)
        assertFalse(refreshed.points.last().valueIsPartial)

        val unknownPrincipal = base.copy(payments = listOf(amortization.copy(amountPerBond = null), scheduled))
        val missingNominal = PortfolioMath(unknownPrincipal).overview(day(amortization.date)).holdings.single()
        assertNull(missingNominal.value)
        assertEquals(ValuationIssue.MissingFields(listOf(QuoteField.NOMINAL)), missingNominal.cleanIssue)
        val confirmedNominal = bond.copy(nominal = "900", nominalDate = amortization.date)
        val withNominal = PortfolioMath(unknownPrincipal.copy(bonds = listOf(confirmedNominal)))
            .overview(day(amortization.date)).holdings.single()
        assertMoney("1782", withNominal.cleanValue)
        assertTrue(withNominal.priceIsEstimated)

        val defaulted = PortfolioMath(base.copy(bonds = listOf(bond.copy(defaultStatus = BondDefaultStatus.DEFAULT))))
        val unverified = defaulted.overview(day(amortization.date))
        assertEquals(PaymentStatus.UNVERIFIED, defaulted.paymentStatus(amortization, amortization.date))
        assertNull(unverified.holdings.single().value)
        assertEquals(ValuationIssue.PrincipalUnverified(amortization.date, amortization.kind),
            unverified.holdings.single().cleanIssue)
        assertMoney("0", unverified.receivedPrincipal)
        val updated = math.overview(day("2025-05-07"))
        assertTrue(updated.holdings.isEmpty())
        assertMoney("0", updated.points.last().value)
        assertNull(updated.points.last().weightedPricePercent)
        assertFalse(updated.points.last().valueIsPartial)
        assertMoney("2000", updated.receivedPrincipal)
        assertMoney("0", updated.points.last().result)
        assertEquals("2025-05-07", base.payments.redemptionDate())

        val incomplete = PortfolioMath(base.copy(payments = listOf(amortization, scheduled.copy(amountPerBond = null))))
            .overview(day("2025-05-07"))
        assertTrue(incomplete.holdings.isEmpty())
        assertTrue(incomplete.payoutsIncomplete)
        assertNull(incomplete.points.last().result)
    }

    @Test
    fun keepsUnverifiedCouponAndRedemptionOutOfReceiptsAndLeavesTheHoldingOpen() {
        val defaulted = bond.copy(defaultStatus = BondDefaultStatus.DEFAULT, maturity = "2026-11-21")
        val regular = bond.copy(isin = "RU000A10DZK8")
        val buy = Trade("buy", isin, TradeSide.BUY, 64, "2025-07-24", null, PriceUnit.RUB_WITH_ACCRUED,
            "1000", null, null, "0")
        val coupon = Payment("coupon", isin, PaymentKind.COUPON, "2026-11-16", "2026-11-13", "20.34")
        val redemption = Payment("redemption", isin, PaymentKind.REDEMPTION, "2026-11-21", null, "1000")
        val ordinaryCoupon = Payment("other", regular.isin, PaymentKind.COUPON, "2026-11-21", null, "10")
        val data = Portfolio(listOf(defaulted, regular),
            listOf(buy, buy.copy(id = "other", isin = regular.isin, quantity = 1)),
            listOf(coupon, redemption, ordinaryCoupon),
            listOf(Quote(regular.isin, "2026-11-21", "100", "1000", "0")))
        val math = PortfolioMath(data)
        val today = day("2026-11-21")
        val overview = math.overview(today)
        assertEquals(PaymentStatus.PLANNED, math.paymentStatus(redemption, "2026-11-20"))
        assertEquals(PaymentStatus.UNVERIFIED, math.paymentStatus(redemption, "2026-11-21"))
        assertEquals(PaymentStatus.UNVERIFIED, math.paymentStatus(coupon, "2026-11-21"))
        assertEquals(PaymentStatus.BY_CALENDAR, math.paymentStatus(ordinaryCoupon, "2026-11-21"))
        assertMoney("1301.76", math.estimate(coupon).amount)
        assertMoney("64000", math.estimate(redemption).amount)
        assertEquals(64L, overview.holdings.single { it.bond.isin == isin }.quantity)
        assertMoney("10", overview.receivedCoupons)
        assertMoney("0", overview.receivedPrincipal)
        assertTrue(overview.payoutsIncomplete)
        assertMoney("10", overview.points.last().result)
        assertTrue(overview.points.last().resultIsPartial)
        val month = math.monthlyReceipts(today).getValue(YearMonth.of(2026, 11))
        assertMoney("10", month.total)
        assertTrue(month.incomplete)
    }

    @Test
    fun preservesMoexDefaultStatusUntilExplicitlyClearedAndKeepsEarlierPaymentsUnverified() {
        val moex = Moex()
        val today = day("2026-11-21")
        val technical = moex.readDefaultStatus(bond, "0", "1", today)
        assertEquals(BondDefaultStatus.TECHNICAL_DEFAULT, technical.defaultStatus)
        val flagged = moex.readDefaultStatus(technical, "1", "1", today)
        assertEquals(BondDefaultStatus.DEFAULT, flagged.defaultStatus)
        assertEquals(flagged, moex.readDefaultStatus(flagged, null, "1", today))
        assertEquals(flagged, moex.readDefaultStatus(flagged, "0", null, today))
        val cleared = moex.readDefaultStatus(flagged, "0", "0", today)
        assertNull(cleared.defaultStatus)
        assertTrue(cleared.requiresPaymentVerification("2026-11-21"))
        assertFalse(cleared.requiresPaymentVerification("2026-11-22"))

        val portfolio = Portfolio(listOf(flagged))
        val bytes = ByteArrayOutputStream().apply { Backup.write(portfolio, this) }.toByteArray()
        assertEquals(portfolio, Backup.read(ByteArrayInputStream(bytes), today))
    }

    @Test
    fun decodesIssTablesAndKeepsCouponSeparateFromRedemptionOnSameDay() {
        val raw = JSONTokener("""[
          {"charsetinfo":{"name":"utf-8"}},
          {"coupons":[{"isin":"RU000A0JXQ85","coupondate":"2017-10-27","recorddate":"2017-10-26",
            "startdate":"2017-04-28","initialfacevalue":1000,"facevalue":1000,"faceunit":"RUB",
            "value":48.12,"valueprc":9.65,"value_rub":48.12},
            {"coupondate":"2018-04-27","startdate":"2017-10-27","faceunit":"RUB","value":null}]}
        ]""").nextValue()
        val principal = JSONObject("""{"amortizations":{"columns":["amortdate","recorddate","value_rub","faceunit"],
            "data":[["2017-10-27","2017-10-26",100,"RUB"],["2018-04-27","2018-04-26",900,"RUB"]]}}""")
        val entries = Moex().decodeCalendar(bond.copy(maturity = "2018-04-27"), Moex.table(raw, "coupons"),
            Moex.table(principal, "amortizations"))
        assertEquals(PaymentKind.COUPON, entries[0].kind)
        assertEquals("48.12", entries[0].amountPerBond)
        assertEquals("9.65", entries[0].couponRate)
        assertNull(entries[1].couponRate)
        assertNull(entries[2].couponRate)
        assertEquals("2017-10-26", entries[0].recordDate)
        assertNull(entries[1].amountPerBond)
        assertEquals(PaymentKind.AMORTIZATION, entries[2].kind)
        assertEquals(PaymentKind.REDEMPTION, entries[3].kind)
        assertEquals(4, entries.distinctBy { it.id }.size)
    }

    @Test
    fun usesExecutedPlacementTradesAfterTheOrderCollectionPeriod() {
        val placementIsin = "RU000A10GDW3"
        val raw = JSONObject("""{
          "description":{"columns":["name","value"],"data":[["ISIN","$placementIsin"],["STARTDATEMOEX","2026-11-11"]]},
          "boards":{"columns":["secid","boardid","engine","market","title","history_from","history_till","listed_from"],"data":[
            ["$placementIsin","TQCB","stock","bonds","Т+: Облигации - безадрес.","2026-11-11","2026-11-20","2026-11-11"],
            ["$placementIsin","PSAU","stock","ndm","Размещение - адрес.","2026-10-27","2026-11-11","2026-10-27"],
            ["$placementIsin","PACT","stock","ndm","Размещение: Аукцион",null,null,"2026-10-27"]
          ]}
        }""")
        val history = JSONObject("""{"history":{"columns":["SECID","BOARDID","TRADEDATE","NUMTRADES"],"data":[
            ["$placementIsin","PSAU","2026-10-27",0],
            ["$placementIsin","PSAU","2026-11-10",0],
            ["$placementIsin","PSAU","2026-11-11",16155]
        ]}}""")
        val moex = Moex()
        val board = moex.decodePlacementBoards(raw, placementIsin).single()
        assertEquals(PlacementBoard(placementIsin, "PSAU", "ndm", "2026-10-27", "2026-11-11"), board)
        val rows = Moex.table(history, "history")
        val placementDate = moex.decodePlacementTradeDate(rows, board)
        assertEquals(day("2026-11-11"), placementDate)
        assertNull(moex.decodePlacementTradeDate(rows.dropLast(1), board))
        assertNull(moex.decodePlacementTradeDate(rows, board.copy(id = "TQCB")))
        assertTrue(moex.decodePlacementBoards(raw, isin).isEmpty())
        raw.remove("boards")
        assertTrue(moex.decodePlacementBoards(raw, placementIsin).isEmpty())

        val purchase = Trade("placed", placementIsin, TradeSide.BUY, 74, "2026-10-27", null,
            PriceUnit.PERCENT, "100", null, null, "0")
        val quote = Quote(placementIsin, "2026-11-11", "100.09", "1000", "0")
        val math = PortfolioMath(Portfolio(listOf(Bond(placementIsin, placementIsin, "СБСекр7АС")),
            listOf(purchase), quotes = listOf(quote)))
        assertNull(math.tradeValue(purchase))
        assertMoney("-74000", math.tradeValue(purchase.copy(date = requireNotNull(placementDate).toString())))
    }

    @Test
    fun preservesLegacyReceiptDataInBackupsAndRejectsMissingIssue() {
        val trade = Trade("buy", isin, TradeSide.BUY, 2, "2025-05-02", null, PriceUnit.RUB_WITH_ACCRUED,
            "1000.63", null, null, "0")
        val actual = Payment("coupon", isin, PaymentKind.COUPON, "2025-05-04", null, null,
            receivedDate = "2025-05-05", receivedAmount = "103.86")
        val portfolio = Portfolio(listOf(bond), listOf(trade), listOf(actual), listOf(Quote(isin, "2025-05-02", "100", "1000", "0")))
        val bytes = ByteArrayOutputStream().apply { Backup.write(portfolio, this) }.toByteArray()
        assertEquals(portfolio, Backup.read(ByteArrayInputStream(bytes), day("2025-05-09")))
        val invalid = ByteArrayOutputStream().apply { Backup.write(portfolio.copy(bonds = emptyList()), this) }.toByteArray()
        val result = runCatching { Backup.read(ByteArrayInputStream(invalid), day("2025-05-09")) }
        assertTrue(result.isFailure)
    }

    @Test
    fun aggregatesByCalendarMonthAndIgnoresLegacyConfirmationDatesAndAmounts() {
        val buy = Trade("buy", isin, TradeSide.BUY, 2, "2025-11-30", null, PriceUnit.RUB_WITH_ACCRUED,
            "1000", null, null, "0")
        val coupon = Payment("coupon", isin, PaymentKind.COUPON, "2025-12-30", "2025-12-29", "20",
            receivedDate = "2026-01-02", receivedAmount = "137.51")
        val future = Payment("future", isin, PaymentKind.COUPON, "2026-01-15", null, "25")
        val unknown = Payment("unknown", isin, PaymentKind.COUPON, "2026-01-06", null, null)
        val amortization = Payment("amort", isin, PaymentKind.AMORTIZATION, "2026-01-07", null, "100")
        val redemption = Payment("final", isin, PaymentKind.REDEMPTION, "2026-02-02", null, "900")
        val manual = coupon.copy(id = "manual", source = "MANUAL", date = "2026-01-02")
        val schedule = listOf(coupon, future, unknown, amortization, redemption, manual)
        val math = PortfolioMath(Portfolio(listOf(bond), listOf(buy), schedule))
        val december = YearMonth.of(2025, 12)
        val january = YearMonth.of(2026, 1)
        val february = YearMonth.of(2026, 2)
        assertTrue(math.monthlyReceipts(day("2025-12-29")).isEmpty())
        val asOfJanuary = math.monthlyReceipts(day("2026-01-07"))
        assertEquals(setOf(december, january), asOfJanuary.keys)
        assertMoney("40", asOfJanuary.getValue(december).coupons)
        assertFalse(asOfJanuary.getValue(december).incomplete)
        assertMoney("200", asOfJanuary.getValue(january).principal)
        assertMoney("200", asOfJanuary.getValue(january).total)
        assertTrue(asOfJanuary.getValue(january).incomplete)
        assertMoney("1800", math.monthlyReceipts(day("2026-02-02")).getValue(february).principal)
        assertFalse(math.paymentCandidates().any { it.id == manual.id })
    }

    @Test
    fun receiptPeriodsIncludeCurrentMonthAndKeepGapsAndEarlierYears() {
        val today = day("2026-03-10")
        val buy = Trade("buy", isin, TradeSide.BUY, 1, "2024-01-01", null, PriceUnit.RUB_WITH_ACCRUED,
            "1000", null, null, "0")
        val dates = listOf("2024-12-10", "2025-03-31", "2025-04-01", "2025-09-30", "2025-10-01", "2026-03-10", "2026-03-11")
        val coupons = dates.map { Payment(it, isin, PaymentKind.COUPON, it, null, "10") }
        val rows = PortfolioMath(Portfolio(listOf(bond), listOf(buy), coupons)).receivedBy(today)
        fun history(period: ReceiptPeriod) = ReceiptHistory(rows, today, period, IssuePaymentType.ALL)
        val six = history(ReceiptPeriod.SIX)
        assertEquals(6, six.months.size)
        assertEquals(YearMonth.of(2025, 10), six.months.first())
        assertEquals(YearMonth.from(today), six.months.last())
        assertEquals(listOf("2026-03-10", "2025-10-01"), six.payments.map { it.date })
        assertMoney("20", six.totals.total)
        val twelve = history(ReceiptPeriod.TWELVE)
        assertEquals(12, twelve.months.size)
        assertEquals(YearMonth.of(2025, 4), twelve.months.first())
        assertMoney("40", twelve.totals.total)
        val all = history(ReceiptPeriod.ALL)
        assertEquals(16, all.months.size)
        assertEquals(YearMonth.of(2024, 12), all.months.first())
        assertMoney("60", all.totals.total)
    }

    @Test
    fun receiptTypeFiltersTotalsMonthsAndPaymentsWithoutCountingUnverifiedCoupons() {
        val today = day("2026-12-18")
        val flagged = bond.copy(isin = "RU0000000002", defaultStatus = BondDefaultStatus.TECHNICAL_DEFAULT)
        val buy = Trade("buy", isin, TradeSide.BUY, 2, "2025-01-01", null, PriceUnit.RUB_WITH_ACCRUED,
            "1000", null, null, "0")
        val coupon = Payment("coupon", isin, PaymentKind.COUPON, "2026-09-01", null, "15")
        val schedule = listOf(coupon, coupon.copy(id = "flagged", isin = flagged.isin, date = "2026-10-01"),
            coupon.copy(id = "unknown", date = "2026-11-01", amountPerBond = null),
            Payment("amort", isin, PaymentKind.AMORTIZATION, "2026-09-01", null, "100"),
            Payment("principal", isin, PaymentKind.PRINCIPAL, "2026-10-01", null, "50"),
            Payment("final", isin, PaymentKind.REDEMPTION, "2026-12-01", null, "850"))
        val rows = PortfolioMath(Portfolio(listOf(bond, flagged),
            listOf(buy, buy.copy(id = "second", isin = flagged.isin)), schedule)).receivedBy(today)
        fun history(type: IssuePaymentType) = ReceiptHistory(rows, today, ReceiptPeriod.SIX, type)
        val coupons = history(IssuePaymentType.COUPONS)
        assertEquals(listOf("unknown", "coupon"), coupons.payments.map { it.id })
        assertMoney("30", coupons.totals.total)
        assertTrue(coupons.totals.incomplete)
        assertNull(coupons.monthly.getValue(YearMonth.of(2026, 11)).total)
        val principal = history(IssuePaymentType.PRINCIPAL)
        assertEquals(listOf("final", "principal", "amort"), principal.payments.map { it.id })
        assertMoney("2000", principal.totals.total)
        assertFalse(principal.totals.incomplete)
        assertFalse(YearMonth.of(2026, 11) in principal.monthly)
        val all = history(IssuePaymentType.ALL)
        assertMoney("2030", all.totals.total)
        assertMoney("230", all.monthly.getValue(YearMonth.of(2026, 9)).total)
        assertTrue(all.monthly.getValue(YearMonth.of(2026, 10)).incomplete)
    }

    @Test
    fun distinguishesUnknownReceiptsFromZeroAndMonthsWithoutPayments() {
        val unknown = Payment("coupon", isin, PaymentKind.COUPON, "2026-09-01", null, null)
        val missing = Receipt(unknown, null, false)
        val zero = Receipt(unknown.copy(id = "zero", amountPerBond = "0"), BigDecimal.ZERO, false)
        assertNull(MonthlyReceipt(listOf(missing)).total)
        assertMoney("0", MonthlyReceipt(listOf(missing)).principal)
        assertMoney("0", MonthlyReceipt(listOf(missing, zero)).total)
        assertTrue(MonthlyReceipt(listOf(missing, zero)).incomplete)
        assertMoney("0", MonthlyReceipt().total)
        assertFalse(MonthlyReceipt().incomplete)
    }

    @Test
    fun refreshProgressCountsEachSavedIssueAndAllowsSkippingTheRegistry() {
        val stages = listOf(QuoteRefreshProgress(),
            QuoteRefreshProgress(0, 2, QuoteRefreshStage.MARKET_DATA),
            QuoteRefreshProgress(0, 2, QuoteRefreshStage.DEFAULTS),
            QuoteRefreshProgress(0, 2, QuoteRefreshStage.SAVING),
            QuoteRefreshProgress(1, 2, QuoteRefreshStage.DESCRIPTION),
            QuoteRefreshProgress(1, 2, QuoteRefreshStage.MARKET_DATA),
            QuoteRefreshProgress(1, 2, QuoteRefreshStage.SAVING),
            QuoteRefreshProgress(2, 2))
        assertEquals(listOf(0f, 0.125f, 0.25f, 0.375f, 0.5f, 0.625f, 0.875f, 1f), stages.map { it.fraction })
    }

    @Test
    fun scopesChartsAndTotalsAndCombinesTheSameIssueWithoutDuplicatingThePayment() {
        val reserve = NamedPortfolio("reserve", "Резерв")
        val buy = Trade("a-buy", isin, TradeSide.BUY, 5, "2025-06-02", null, PriceUnit.RUB_WITH_ACCRUED,
            "900", null, null, "0")
        val sell = buy.copy(id = "a-sell", side = TradeSide.SELL, quantity = 2, date = "2025-06-05", price = "1000")
        val secondBuy = buy.copy(id = "b-buy", quantity = 7, date = "2025-06-03", price = "960", portfolioId = reserve.id)
        val coupon = Payment("coupon", isin, PaymentKind.COUPON, "2025-06-06", "2025-06-04", "20")
        val data = Portfolio(listOf(bond), listOf(buy, sell, secondBuy), listOf(coupon),
            listOf(Quote(isin, "2025-06-06", "100", "1000", "0")), listOf(defaultPortfolio, reserve))
        val today = day("2025-06-06")
        val first = PortfolioMath(data.scoped(DEFAULT_PORTFOLIO_ID))
        val second = PortfolioMath(data.scoped(reserve.id))
        val all = PortfolioMath(data.scoped(null))
        assertEquals(3L, first.overview(today).holdings.single().quantity)
        assertEquals(7L, second.overview(today).holdings.single().quantity)
        assertEquals(10L, all.overview(today).holdings.single().quantity)
        assertMoney("3000", first.overview(today).points.last().value)
        assertMoney("7000", second.overview(today).points.last().value)
        assertMoney("10000", all.overview(today).points.last().value)
        assertMoney("600", first.overview(today).points.last().result)
        assertMoney("420", second.overview(today).points.last().result)
        assertMoney("1020", all.overview(today).points.last().result)
        assertMoney("100", first.monthlyReceipts(today).values.single().coupons)
        assertMoney("140", second.monthlyReceipts(today).values.single().coupons)
        assertMoney("240", all.monthlyReceipts(today).values.single().coupons)
        assertEquals(1, all.paymentCandidates().size)
        assertTrue(data.scoped("empty").trades.isEmpty())
    }

    @Test
    fun weightsCleanPricesByEachDaysRemainingNominalAcrossPortfolios() {
        val reserve = NamedPortfolio("reserve", "Резерв")
        val other = bond.copy(isin = "RU000A10GDW3")
        val buy = Trade("buy", isin, TradeSide.BUY, 2, "2025-05-05", null, PriceUnit.RUB_WITH_ACCRUED,
            "1000", null, null, "0")
        val second = buy.copy(id = "second", isin = other.isin, quantity = 1, portfolioId = reserve.id)
        val sell = buy.copy(id = "sell", side = TradeSide.SELL, quantity = 1, date = "2025-05-07")
        val amortization = Payment("amort", isin, PaymentKind.AMORTIZATION, "2025-05-06", null, "500")
        val data = Portfolio(listOf(bond, other), listOf(buy, second, sell), listOf(amortization),
            listOf(Quote(isin, buy.date, "90", "1000", "20"), Quote(other.isin, buy.date, "105", "1000", null)),
            listOf(defaultPortfolio, reserve))
        val today = day(sell.date)
        val points = PortfolioMath(data).overview(today).points
        assertMoney("95", points.first().weightedPricePercent)
        assertMoney("97.5", points[1].weightedPricePercent)
        assertTrue(points[1].usesEstimatedCleanPrice)
        assertMoney("100", points.last().weightedPricePercent)
        assertMoney("105", PortfolioMath(data.scoped(reserve.id)).overview(today).points.last().weightedPricePercent)
    }

    @Test
    fun weightsOnlyValuedPositionsAndDistinguishesZeroPriceFromMissingPrice() {
        val other = bond.copy(isin = "RU000A10GDW3")
        val buy = Trade("buy", isin, TradeSide.BUY, 1, "2025-05-05", null, PriceUnit.RUB_WITH_ACCRUED,
            "1000", null, null, "0")
        val data = Portfolio(listOf(bond, other), listOf(buy, buy.copy(id = "other", isin = other.isin)),
            quotes = listOf(Quote(isin, buy.date, null, "1000", "10"),
                Quote(other.isin, "2025-05-06", "98", "500", "0"),
                Quote(other.isin, "2025-05-07", "0", "500", "0"),
                Quote(other.isin, "2025-05-08", "98", "0", "0")))
        val points = PortfolioMath(data).overview(day("2025-05-08")).points
        assertNull(points.first().weightedPricePercent)
        assertTrue(points[1].cleanValueIsPartial)
        assertMoney("98", points[1].weightedPricePercent)
        assertMoney("0", points[2].weightedPricePercent)
        assertNull(points.last().weightedPricePercent)
    }

    @Test
    fun sortsOpenPositionsInBothDirectionsUsingTradesInTheSelectedPortfolio() {
        val alpha = bond.copy(name = "Альфа", offerDate = "2027-02-10", maturity = "2029-06-24")
        val beta = bond.copy(isin = "RU000A10C2L4", name = "Бета", offerDate = "2027-01-15")
        val gamma = bond.copy(isin = "RU000A105M59", name = "Гамма", offerDate = "2026-10-15")
        val second = NamedPortfolio("second", "Второй")
        val buy = Trade("a", alpha.isin, TradeSide.BUY, 2, "2026-11-05", null, PriceUnit.RUB_WITH_ACCRUED,
            "1000", null, null, "0")
        val data = Portfolio(
            listOf(gamma, beta, alpha),
            listOf(buy, buy.copy(id = "b", isin = beta.isin, quantity = 50, date = "2026-11-04"),
                buy.copy(id = "c", isin = gamma.isin, quantity = 8, date = "2026-11-06"),
                buy.copy(id = "a2", date = "2026-11-02", quantity = 100, portfolioId = second.id)),
            listOf(Payment("maturity", beta.isin, PaymentKind.REDEMPTION, "2027-07-14", null, "1000")),
            quotes = listOf(Quote(alpha.isin, "2026-11-20", "100", "1000", "0"),
                Quote(beta.isin, "2026-11-20", "9.50", "1000", null)),
            accounts = listOf(defaultPortfolio, second)
        )
        val date = "2026-11-21"
        fun sorted(sort: PositionSort, ascending: Boolean = true, scope: String? = null): List<String> {
            val math = PortfolioMath(data.scoped(scope))
            val positions = math.overview(day(date)).holdings
            return math.sortedHoldings(positions, sort, ascending, date).map { it.bond.name }
        }
        assertEquals(listOf("Альфа", "Бета", "Гамма"), sorted(PositionSort.NAME))
        assertEquals(listOf("Гамма", "Бета", "Альфа"), sorted(PositionSort.NAME, false))
        assertEquals(listOf("Альфа", "Бета", "Гамма"), sorted(PositionSort.FIRST_TRADE))
        assertEquals(listOf("Бета", "Альфа", "Гамма"), sorted(PositionSort.FIRST_TRADE, scope = DEFAULT_PORTFOLIO_ID))
        assertEquals(listOf("Бета", "Альфа", "Гамма"), sorted(PositionSort.MATURITY))
        assertEquals(listOf("Альфа", "Бета", "Гамма"), sorted(PositionSort.MATURITY, false))
        assertEquals(listOf("Бета", "Альфа", "Гамма"), sorted(PositionSort.OFFER))
        assertEquals(listOf("Альфа", "Бета", "Гамма"), sorted(PositionSort.OFFER, false))
        assertEquals(listOf("Гамма", "Бета", "Альфа"), sorted(PositionSort.QUANTITY))
        assertEquals(listOf("Альфа", "Бета", "Гамма"), sorted(PositionSort.QUANTITY, false))
        assertEquals(listOf("Бета", "Альфа", "Гамма"), sorted(PositionSort.PRICE))
        assertEquals(listOf("Альфа", "Бета", "Гамма"), sorted(PositionSort.PRICE, false))
    }

    @Test
    fun usesTheRemainingNominalAfterAmortizationWithoutReducingItTwice() {
        val quote = Quote(isin, "2026-10-23", "100", "390.60", "0")
        val past = Payment("past", isin, PaymentKind.AMORTIZATION, "2026-10-25", null, "27.70")
        val future = past.copy(id = "future", date = "2026-11-24")
        val data = Portfolio(listOf(bond), payments = listOf(past, future), quotes = listOf(quote))
        val math = PortfolioMath(data)
        assertMoney("390.60", math.remainingNominal(bond, quote.date))
        assertMoney("362.90", math.remainingNominal(bond, "2026-11-21"))
        assertMoney("335.20", math.remainingNominal(bond, future.date))
        val snapshot = bond.copy(nominal = "362.90", nominalDate = "2026-11-21")
        assertMoney("362.90", math.remainingNominal(snapshot, "2026-11-21"))
        assertMoney("390.60", math.remainingNominal(bond.copy(defaultStatus = BondDefaultStatus.DEFAULT), "2026-11-21"))
        val unknown = data.copy(payments = listOf(past.copy(amountPerBond = null)))
        assertNull(PortfolioMath(unknown).remainingNominal(bond, "2026-11-21"))
    }

    @Test
    fun readsPublishedOfferDetailsAndRestoresDateOnlyBackups() {
        val rows = listOf("0000-00-00", "2027-01-13", "2026-10-15", "2028-04-04")
            .map { JSONObject().put("offerdate", it) } + JSONObject().apply {
            put("offerdate", "2027-01-13")
            put("offerdatestart", "2026-12-25")
            put("offerdateend", "2026-12-31")
            put("offertype", "Оферта")
            put("facevalue", 1000)
            put("faceunit", "RUB")
            put("price", 100)
            put("value", 1000)
            put("agent", "Агент по выкупу")
        }
        val offers = Moex().decodeOffers(rows)
        assertEquals(listOf("2026-10-15", "2027-01-13", "2028-04-04"), offers.map { it.date })
        assertNull(offers.first().details)
        val today = "2026-11-21"
        val next = offers.first { it.date >= today }
        assertEquals(OfferDetails("Оферта", "2026-12-25", "2026-12-31", "100", "1000",
            "1000", "RUB", "Агент по выкупу"), next.details)
        val withOffer = bond.copy(offerDate = next.date, offerDetails = next.details)
        assertEquals("2027-01-13", withOffer.upcomingOfferDate(today))
        val portfolio = Portfolio(listOf(withOffer))
        val json = ByteArrayOutputStream().apply { Backup.write(portfolio, this) }.toByteArray()
        assertEquals(portfolio, Backup.read(ByteArrayInputStream(json), day(today)))
        val legacy = JSONObject(String(json, Charsets.UTF_8)).apply {
            getJSONArray("bonds").getJSONObject(0).remove("offerDetails")
        }
        assertEquals(withOffer.copy(offerDetails = null),
            Backup.read(ByteArrayInputStream(legacy.toString().toByteArray()), day(today)).bonds.single())
    }

    @Test
    fun comparesPricesAcrossGapsUsingThePreviousDatedPrice() {
        val friday = Quote(isin, "2026-11-20", "97.2", "1000", null)
        val sunday = friday.copy(date = "2026-11-22", cleanPercent = null)
        val monday = friday.copy(date = "2026-11-23", cleanPercent = "96.35")
        val other = friday.copy(isin = "RU000A10GDW3", date = "2026-11-22")
        val math = PortfolioMath(Portfolio(quotes = listOf(monday, other, friday, sunday)))
        assertEquals(listOf(friday, monday), math.priceQuotes(isin))
        assertNull(math.quoteChange(friday))
        assertNull(math.quoteChange(sunday))
        val change = requireNotNull(math.quoteChange(monday))
        assertEquals(friday.date, change.previousDate)
        assertMoney("-0.85", change.percentagePoints)
    }

    @Test
    fun filtersIssuePaymentsByPeriodAndTypeAndKeepsUnverifiedPastPayments() {
        val buy = Trade("buy", isin, TradeSide.BUY, 1, "2026-10-01", null, PriceUnit.RUB_WITH_ACCRUED,
            "1000", null, null, "0")
        val today = "2026-11-21"
        val redemption = Payment("redemption", isin, PaymentKind.REDEMPTION, "2027-01-10", null, "900")
        val pastCoupon = Payment("pastCoupon", isin, PaymentKind.COUPON, "2026-11-10", null, "10")
        val payoutToday = Payment("today", isin, PaymentKind.PRINCIPAL, today, null, "40")
        val futureCoupon = pastCoupon.copy(id = "futureCoupon", date = "2026-12-10")
        val amortization = Payment("amortization", isin, PaymentKind.AMORTIZATION, "2026-10-10", null, "60")
        val payments = listOf(redemption, pastCoupon, payoutToday, futureCoupon, amortization)
        val math = PortfolioMath(Portfolio(listOf(bond.copy(defaultStatus = BondDefaultStatus.DEFAULT)), listOf(buy), payments))
        val planned = IssuePaymentPeriod.PLANNED
        val past = IssuePaymentPeriod.PAST
        assertEquals(listOf(futureCoupon, redemption), math.issuePayments(isin, today, planned, IssuePaymentType.ALL))
        assertEquals(listOf(payoutToday, pastCoupon, amortization), math.issuePayments(isin, today, past, IssuePaymentType.ALL))
        assertEquals(listOf(futureCoupon), math.issuePayments(isin, today, planned, IssuePaymentType.COUPONS))
        assertEquals(listOf(pastCoupon), math.issuePayments(isin, today, past, IssuePaymentType.COUPONS))
        assertEquals(listOf(redemption), math.issuePayments(isin, today, planned, IssuePaymentType.PRINCIPAL))
        assertEquals(listOf(payoutToday, amortization), math.issuePayments(isin, today, past, IssuePaymentType.PRINCIPAL))
        assertEquals(PaymentStatus.UNVERIFIED, math.paymentStatus(payoutToday, today))
    }

    @Test
    fun anotherPortfolioCannotCoverAnUnmatchedSale() {
        val buy = Trade("buy", isin, TradeSide.BUY, 10, "2025-05-02", null, PriceUnit.RUB_WITH_ACCRUED,
            "1000", null, null, "0")
        val sale = buy.copy(id = "sale", side = TradeSide.SELL, quantity = 3, date = "2025-05-05", portfolioId = "other")
        assertFalse(validQuantityHistory(listOf(buy, sale)))
        assertTrue(validQuantityHistory(listOf(buy.copy(portfolioId = "other"), sale)))
    }

    @Test
    fun backupPreservesNamedPortfoliosAndRestoresLegacyTradesToDefault() {
        val reserve = NamedPortfolio("reserve", "Резерв")
        val buy = Trade("buy", isin, TradeSide.BUY, 2, "2025-05-02", null, PriceUnit.RUB_WITH_ACCRUED,
            "1000.63", null, null, "0", reserve.id)
        val portfolio = Portfolio(listOf(bond), listOf(buy), accounts = listOf(defaultPortfolio, reserve))
        val json = ByteArrayOutputStream().apply { Backup.write(portfolio, this) }.toByteArray()
        assertEquals(portfolio, Backup.read(ByteArrayInputStream(json), day("2025-05-09")))
        val legacy = JSONObject(String(json, Charsets.UTF_8)).apply {
            put("version", 1)
            remove("portfolios")
            getJSONArray("trades").getJSONObject(0).remove("portfolioId")
        }
        val restored = Backup.read(ByteArrayInputStream(legacy.toString().toByteArray()), day("2025-05-09"))
        assertEquals(listOf(defaultPortfolio), restored.accounts)
        assertEquals(DEFAULT_PORTFOLIO_ID, restored.trades.single().portfolioId)
    }

    @Test
    fun keepsPartialMarketValueInHistoryAndExplainsMissingValuations() {
        val other = bond.copy(isin = "RU000A10GDW3", secid = "RU000A10GDW3", name = "Другая облигация")
        val buy = Trade("buy", isin, TradeSide.BUY, 2, "2026-11-02", null, PriceUnit.RUB_WITH_ACCRUED,
            "1000", null, null, "0")
        val quotes = listOf(Quote(isin, "2026-11-20", "100", "1000", "5"),
            Quote(other.isin, "2026-11-20", "100", "1000", "20"))
        val coupon = Payment("coupon", other.isin, PaymentKind.COUPON, "2026-11-21", null, "10")
        val data = Portfolio(listOf(bond, other), listOf(buy, buy.copy(id = "other-buy", isin = other.isin)),
            listOf(coupon), quotes)
        val today = day("2026-11-21")
        val math = PortfolioMath(data)
        val overview = math.overview(today)
        val point = overview.points.last()
        assertTrue(point.valueIsPartial)
        assertEquals(2, point.positionsWithCleanValue)
        assertEquals(1, point.positionsWithAccrued)
        assertEquals(2, point.openPositions)
        assertMoney("4000", point.cleanValue)
        assertMoney("10", point.accruedValue)
        assertMoney("4010", point.value)
        assertMoney("10", point.result)
        assertTrue(point.resultIsPartial)
        val full = overview.points[overview.points.lastIndex - 1]
        assertMoney("4050", full.value)
        assertFalse(full.valueIsPartial)
        val expired = math.overview(day("2026-11-28")).points.last()
        assertNull(expired.value)
        assertEquals(0, expired.positionsWithCleanValue)
        assertEquals(0, expired.positionsWithAccrued)
        assertNull(expired.accruedValue)
        assertEquals(2, expired.openPositions)
        assertTrue(expired.valueIsPartial)
        val issue = overview.holdings.single { it.bond.isin == other.isin }.accruedIssue
        assertEquals(ValuationIssue.CouponAccrualUnknown("2026-11-21"), issue)

        val single = data.copy(bonds = listOf(bond), trades = listOf(buy), payments = emptyList())
        fun holdingFor(vararg values: Quote, date: LocalDate = today, instrument: Bond = bond) =
            PortfolioMath(single.copy(bonds = listOf(instrument), quotes = values.toList())).overview(date).holdings.single()
        val saved = quotes.first()
        assertTrue(holdingFor(saved).valueIsComplete)
        assertEquals(ValuationIssue.NoQuote, holdingFor().cleanIssue)
        assertEquals(ValuationIssue.OldQuote, holdingFor(saved, date = day("2026-11-28")).cleanIssue)
        val missing = holdingFor(saved.copy(nominal = null, accrued = null))
        assertEquals(ValuationIssue.MissingFields(listOf(QuoteField.NOMINAL)), missing.cleanIssue)
        assertEquals(ValuationIssue.MissingFields(listOf(QuoteField.ACCRUED)), missing.accruedIssue)
        assertNull(missing.value)
        assertEquals(ValuationIssue.NominalChanged,
            holdingFor(saved, instrument = bond.copy(nominal = "900", nominalDate = "2026-11-21")).cleanIssue)
        assertEquals(ValuationIssue.Maturity, holdingFor(saved, instrument = bond.copy(maturity = "2026-11-21")).cleanIssue)
        assertEquals(ValuationIssue.UnsupportedCurrency, holdingFor(saved, instrument = bond.copy(currency = "USD")).cleanIssue)
    }

    @Test
    fun comparesPremiumWithoutAccruedInterestAndSortsByAbsolutePriceChange() {
        val noAccrued = bond.copy(isin = "RU000A10C5Z7")
        val amortizing = bond.copy(isin = "RU000A105M59")
        val noNominal = bond.copy(isin = "RU000A10DZK8")
        val noQuote = bond.copy(isin = "RU000A10C2L4")
        val unrelated = "RU000A10GDW3"
        val buy = Trade("buy", isin, TradeSide.BUY, 2, "2026-11-02", null, PriceUnit.RUB_WITH_ACCRUED,
            "1000", null, null, "0")
        val friday = Quote(isin, "2026-11-20", "100", "1000", "0")
        val sunday = friday.copy(date = "2026-11-22", cleanPercent = "102")
        val quotes = listOf(friday, sunday, friday.copy(isin = noAccrued.isin),
            sunday.copy(isin = noAccrued.isin, accrued = null),
            friday.copy(isin = amortizing.isin, cleanPercent = "80"),
            sunday.copy(isin = amortizing.isin, cleanPercent = "80", nominal = "800"),
            friday.copy(isin = noNominal.isin, cleanPercent = "80", nominal = null),
            sunday.copy(isin = noNominal.isin, cleanPercent = "68", nominal = null, accrued = "11"),
            sunday.copy(isin = unrelated, date = "2026-11-23"))
        val extra = listOf(noAccrued, amortizing, noNominal, noQuote)
        val amortization = Payment("amortization", amortizing.isin, PaymentKind.AMORTIZATION, sunday.date, null, "200")
        val data = Portfolio(bonds = listOf(bond) + extra,
            trades = listOf(buy) + extra.map { buy.copy(id = it.isin, isin = it.isin, quantity = 1) },
            payments = listOf(amortization), quotes = quotes)
        val math = PortfolioMath(data)
        val overview = math.overview(day("2026-11-23"))
        assertMoney("-100", overview.premium.amount)
        assertEquals(3, overview.premium.valuedPositions)
        val latest = overview.points.last()
        assertMoney("3711", latest.value)
        assertMoney("11", latest.accruedValue)
        assertMoney("3700", latest.cleanValue)
        assertEquals(3, latest.positionsWithCleanValue)
        assertTrue(latest.cleanValueIsPartial)
        assertEquals(setOf(noNominal.isin, noQuote.isin),
            overview.holdings.filter { it.cleanIssue != null }.map { it.bond.isin }.toSet())
        val period = math.cleanValueChange(day(friday.date), latest.date)
        assertEquals(day(friday.date), period.previousDate)
        assertEquals(latest.date, period.date)
        assertMoney("-100", period.amount)
        val byPoints = period.sortedIssues(PriceChangeSort.PERCENTAGE_POINTS)
        assertEquals(listOf(noNominal.isin, isin, noAccrued.isin, amortizing.isin, noQuote.isin),
            byPoints.map { it.bond.isin })
        assertMoney("-12", byPoints.first().percentagePoints)
        assertNull(byPoints.last().percentagePoints)
        val byRubles = period.sortedIssues(PriceChangeSort.RUBLES)
        assertEquals(listOf(amortizing.isin, isin, noAccrued.isin, noQuote.isin, noNominal.isin),
            byRubles.map { it.bond.isin })
        assertNull(byRubles.last().amount)
        val amortizationOverPeriod = period.issues.single { it.bond == amortizing }
        assertMoney("-160", amortizationOverPeriod.amount)
        assertEquals(listOf(amortization), amortizationOverPeriod.principalEvents)

        val change = requireNotNull(overview.premiumChange)
        assertEquals(day(friday.date), change.previousDate)
        assertEquals(day(sunday.date), change.date)
        assertMoney("100", change.amount)
        assertEquals(3, change.comparablePositions)
        val dailyByPoints = change.sortedIssues(PriceChangeSort.PERCENTAGE_POINTS)
        assertEquals(byPoints.map { it.bond.isin }, dailyByPoints.map { it.bond.isin })
        assertMoney("-12", dailyByPoints.first().percentagePoints)
        assertNull(dailyByPoints.first().amount)
        assertNull(dailyByPoints.last().percentagePoints)
        assertEquals(listOf(isin, amortizing.isin, noAccrued.isin, noQuote.isin, noNominal.isin),
            change.sortedIssues(PriceChangeSort.RUBLES).map { it.bond.isin })
        val amortizingChange = change.issues.single { it.bond == amortizing }
        assertMoney("0", amortizingChange.percentagePoints)
        assertMoney("40", amortizingChange.amount)
        assertMoney("1000", amortizingChange.previousNominal)
        assertMoney("800", amortizingChange.nominal)
        assertEquals(listOf(amortization), amortizingChange.principalEvents)
        val unquotedAmortization = data.copy(quotes = quotes.filterNot { it.isin == amortizing.isin && it.date == sunday.date })
        val unquotedChange = PortfolioMath(unquotedAmortization).overview(day(sunday.date))
            .premiumChange?.issues?.single { it.bond == amortizing }
        assertNull(requireNotNull(unquotedChange).amount)
        assertNull(unquotedChange.percentagePoints)
        assertEquals(listOf(amortization), unquotedChange.principalEvents)
        assertNull(math.overview(day("2026-11-20")).premiumChange)
        assertNull(math.overview(day("2026-11-30")).premiumChange)

        val sold = buy.copy(id = "sell", side = TradeSide.SELL, date = sunday.date, price = "1020")
        val closed = PortfolioMath(Portfolio(listOf(bond), listOf(buy, sold), quotes = listOf(friday.copy(cleanPercent = "99"), sunday)))
        val soldChange = requireNotNull(closed.overview(day(sunday.date)).premiumChange)
        assertMoney("20", soldChange.amount)
        assertEquals(0L, soldChange.issues.single().quantity)
    }

    @Test
    fun showsPartialResultFromIssuesWithKnownValuationsAndCashFlows() {
        val noAccrued = bond.copy(isin = "RU000A10C5Z7")
        val unknownCost = bond.copy(isin = "RU000A10GDW3")
        val redeemed = bond.copy(isin = "RU000A10DZK8")
        val secondAccount = NamedPortfolio("second", "Второй")
        val buy = Trade("buy", isin, TradeSide.BUY, 2, "2026-11-02", null, PriceUnit.RUB_WITH_ACCRUED,
            "950", null, null, "0")
        val data = Portfolio(
            listOf(bond, noAccrued, unknownCost, redeemed),
            listOf(buy, buy.copy(id = "no-accrued", isin = noAccrued.isin, portfolioId = secondAccount.id),
                buy.copy(id = "unknown-cost", isin = unknownCost.isin, quantity = 1, unit = PriceUnit.PERCENT,
                    price = "100", portfolioId = secondAccount.id),
                buy.copy(id = "redeemed", isin = redeemed.isin, quantity = 1, price = "900")),
            listOf(Payment("coupon", isin, PaymentKind.COUPON, "2026-11-20", null, "10"),
                Payment("unpriced-coupon", noAccrued.isin, PaymentKind.COUPON, "2026-11-20", null, "30"),
                Payment("redemption", redeemed.isin, PaymentKind.REDEMPTION, "2026-11-20", null, "1000")),
            listOf(Quote(isin, "2026-11-20", "100", "1000", "0"),
                Quote(noAccrued.isin, "2026-11-20", "1.79", "1000", null),
                Quote(unknownCost.isin, "2026-11-20", "100", "1000", "0")),
            listOf(defaultPortfolio, secondAccount)
        )
        val today = day("2026-11-21")
        val math = PortfolioMath(data)
        val total = math.overview(today)
        val point = total.points.last()
        assertMoney("3035.80", point.value)
        assertTrue(point.valueIsPartial)
        val unvalued = total.holdings.single { it.bond.isin == noAccrued.isin }
        assertMoney("35.80", unvalued.value)
        assertNull(unvalued.accruedValue)
        assertEquals("1.79", unvalued.quote?.cleanPercent)
        assertEquals("2026-11-20", unvalued.quoteDate)
        assertMoney("80", total.receivedCoupons)
        assertMoney("1000", total.receivedPrincipal)
        assertMoney("220", point.result)
        assertEquals(2, point.issuesWithResult)
        assertEquals(4, point.issuesTracked)
        assertTrue(point.resultIsPartial)
        val details = math.resultExclusions(today).associateBy { it.bond.isin }
        assertEquals(setOf(noAccrued.isin, unknownCost.isin), details.keys)
        assertEquals(ValuationIssue.MissingFields(listOf(QuoteField.ACCRUED)), details[noAccrued.isin]?.holding?.accruedIssue)
        assertEquals("unknown-cost", details[unknownCost.isin]?.incompleteTrades?.single()?.id)
        assertNull(details[unknownCost.isin]?.holding)

        val missingRedemption = data.copy(payments = data.payments.map {
            if (it.isin == redeemed.isin) it.copy(amountPerBond = null) else it
        })
        val redemptionDetails = PortfolioMath(missingRedemption).resultExclusions(today).single { it.bond.isin == redeemed.isin }
        assertNull(redemptionDetails.holding)
        assertEquals("redemption", redemptionDetails.incompletePayments.single().id)
        assertTrue(math.resultExclusions(day("2026-11-19")).all { it.incompletePayments.isEmpty() })

        val first = PortfolioMath(data.scoped(DEFAULT_PORTFOLIO_ID)).overview(today).points.last()
        assertMoney("220", first.result)
        assertFalse(first.resultIsPartial)
        val second = PortfolioMath(data.scoped(secondAccount.id)).overview(today).points.last()
        assertNull(second.result)
        assertEquals(0, second.issuesWithResult)
    }

    @Test
    fun keepsPoliplastValuedAfterTheCouponAndUsesTheNextExchangeQuote() {
        val poliplastIsin = "RU000A10DZK8"
        val poliplast = Bond(poliplastIsin, poliplastIsin, "ПолипП2Б13", "TQCB", currency = "RUB")
        val buy = Trade("buy", poliplastIsin, TradeSide.BUY, 200, "2026-11-20", null, PriceUnit.RUB_WITH_ACCRUED,
            "700", null, null, "0")
        val oldQuote = Quote(poliplastIsin, "2026-11-20", "69.31", "1000", "15.45")
        val paid = Payment("paid", poliplastIsin, PaymentKind.COUPON, "2026-11-21", "2026-11-20", "15.99",
            periodStart = "2026-10-22", nominalBefore = "1000")
        val next = paid.copy(id = "next", date = "2026-12-21", recordDate = "2026-12-18", periodStart = paid.date)
        val data = Portfolio(listOf(poliplast), listOf(buy), listOf(paid, next), listOf(oldQuote))
        val math = PortfolioMath(data)
        val onCoupon = math.overview(day(paid.date))
        assertFalse(onCoupon.points.last().valueIsPartial)
        assertMoney("138620", onCoupon.holdings.single().value)
        assertMoney("0", onCoupon.holdings.single().estimatedAccrued)
        assertEquals(oldQuote.date, onCoupon.holdings.single().quoteDate)
        assertMoney("3198", onCoupon.receivedCoupons)
        assertMoney("141710", onCoupon.points.first().value)
        assertFalse(onCoupon.points.first().usesEstimatedValuation)
        assertMoney("138620", onCoupon.points.last().value)
        assertMoney("138620", onCoupon.points.first().cleanValue)
        assertMoney("138620", onCoupon.points.last().cleanValue)
        assertMoney("1818", onCoupon.points.last().result)
        assertTrue(onCoupon.points.last().usesEstimatedValuation)

        val flaggedData = data.copy(bonds = listOf(poliplast.copy(defaultStatus = BondDefaultStatus.TECHNICAL_DEFAULT)))
        val unverified = PortfolioMath(flaggedData).overview(day(paid.date))
        assertEquals(ValuationIssue.CouponUnverified(paid.date), unverified.holdings.single().accruedIssue)
        assertMoney("138620", unverified.points.last().value)
        assertNull(unverified.holdings.single().estimatedAccrued)

        val later = math.overview(day("2026-11-22"))
        assertMoney("0.53", later.holdings.single().estimatedAccrued)
        assertMoney("138726", later.points.last().value)
        assertMoney("139260", math.overview(day("2026-11-27")).points.last().value)
        assertEquals(ValuationIssue.OldQuote, math.overview(day("2026-11-28")).holdings.single().cleanIssue)

        val fresh = Quote(poliplastIsin, "2026-11-23", "70", "1000", "1.60")
        val refreshed = PortfolioMath(data.copy(quotes = data.quotes + fresh)).overview(day(fresh.date))
        assertMoney("140320", refreshed.holdings.single().value)
        assertNull(refreshed.holdings.single().estimatedAccrued)
        assertFalse(refreshed.points.last().usesEstimatedValuation)
        assertTrue(refreshed.points[1].usesEstimatedValuation)

        val amortization = paid.copy(id = "amortization", kind = PaymentKind.AMORTIZATION, amountPerBond = "100")
        val acrossAmortization = PortfolioMath(data.copy(payments = data.payments + amortization)).overview(day(paid.date))
        assertEquals(ValuationIssue.CouponAccrualUnknown(paid.date), acrossAmortization.holdings.single().accruedIssue)
        assertMoney("124758", acrossAmortization.points.last().value)
        val withAccrued = PortfolioMath(data.copy(payments = listOf(paid, amortization, next.copy(nominalBefore = "900"))))
            .overview(day("2026-11-22")).points.last()
        assertMoney("106", withAccrued.accruedValue)
        assertMoney("124864", withAccrued.value)
        assertTrue(withAccrued.usesEstimatedCleanPrice)
        assertFalse(withAccrued.valueIsPartial)

        val changed = data.copy(payments = listOf(paid, next.copy(nominalBefore = "900")))
        assertMoney("138620", PortfolioMath(changed).overview(day(paid.date)).holdings.single().value)
        val unknownCoupon = data.copy(payments = listOf(paid, next.copy(amountPerBond = null)))
        assertEquals(ValuationIssue.CouponAccrualUnknown(paid.date),
            PortfolioMath(unknownCoupon).overview(day("2026-11-22")).holdings.single().accruedIssue)
    }

    private fun assertMoney(expected: String, actual: BigDecimal?) {
        assertEquals(0, BigDecimal(expected).compareTo(requireNotNull(actual)))
    }
}
