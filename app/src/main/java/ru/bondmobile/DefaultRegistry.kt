package ru.bondmobile

import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime

// Allow for long holiday breaks without treating a previous monthly coupon as the missed one.
private const val MAX_POSSIBLE_SHIFT_DAYS = 14L

internal data class DefaultEvent(val isin: String, val date: String, val kind: PaymentKind?) {
    fun matches(payment: Payment): Boolean = payment.isScheduled && payment.isin == isin &&
        (payment.kind == kind || payment.kind == PaymentKind.PRINCIPAL &&
            (kind == PaymentKind.AMORTIZATION || kind == PaymentKind.REDEMPTION))
}

internal class DefaultRegistry private constructor(private val issuers: Map<Long, List<DefaultEvent>>) {
    fun events(issuerId: Long?): List<DefaultEvent> = issuers[issuerId].orEmpty()

    companion object {
        const val PAGE_SIZE = 1000

        suspend fun load(today: LocalDate, page: suspend (Int) -> JSONObject): DefaultRegistry {
            val ids = mutableSetOf<Long>()
            val events = mutableMapOf<Long, MutableList<DefaultEvent>>()
            var number = 0
            var total: Int? = null
            do {
                val response = page(number)
                val info = response.getJSONObject("page")
                val count = info.getInt("totalElements")
                val size = info.getInt("size")
                val rows = response.getJSONArray("list")
                require(count in 1..100_000 && (total == null || total == count))
                require(size in 1..PAGE_SIZE && info.getInt("number") == number && number * size == ids.size)
                require(info.getInt("totalPages") == (count + size - 1) / size)
                require(rows.length() == minOf(size, count - ids.size))
                total = count
                for (i in 0 until rows.length()) {
                    val row = rows.getJSONObject(i)
                    require(ids.add(row.getLong("id")))
                    val issuer = row.getLong("organizationId")
                    require(issuer > 0)
                    events.getOrPut(issuer) { mutableListOf() }.add(decodeEvent(row, today))
                }
                number++
            } while (ids.size < count)
            return DefaultRegistry(events)
        }

        private fun decodeEvent(row: JSONObject, today: LocalDate): DefaultEvent {
            val isin = row.getString("instrumentIsin")
            require(isinPattern.matches(isin))
            val date = LocalDateTime.parse(row.getString("technicalDefaultDate")).toLocalDate()
            require(date in earliestDate..today)
            val status = row.getString("defaultState")
            require(BondDefaultStatus.entries.any { it.label == status })
            val kind = when (row.getString("liabilityType")) {
                PaymentKind.COUPON.label -> PaymentKind.COUPON
                "Амортизация номинальной стоимости" -> PaymentKind.AMORTIZATION
                PaymentKind.REDEMPTION.label -> PaymentKind.REDEMPTION
                "Оферта" -> null
                else -> error("Неизвестный вид обязательства")
            }
            return DefaultEvent(isin, date.toString(), kind)
        }
    }
}

internal fun Bond.withDefaultHistory(events: List<DefaultEvent>): Bond {
    if (!hasDefaultHistory) return this
    val first = events.minOfOrNull { it.date } ?: return this
    // A later entry cannot explain an older flag or erase previously recorded defaults.
    if (paymentsUnverifiedThrough != null && first > paymentsUnverifiedThrough) return this
    return copy(firstDefaultDate = minOf(first, firstDefaultDate ?: first))
}

internal fun List<Payment>.matchDefaults(events: List<DefaultEvent>): List<Payment> {
    if (events.isEmpty()) return this
    val dueDates = mutableMapOf<String, String>()
    for (event in events.sortedBy { it.date }) {
        if (event.kind == null) continue
        // The register can use the next working day while ISS keeps the calendar date.
        val earliest = LocalDate.parse(event.date).minusDays(MAX_POSSIBLE_SHIFT_DAYS).toString()
        val candidates = filter { event.matches(it) && it.date in earliest..event.date }
        val closest = candidates.maxOfOrNull { it.date } ?: continue
        for (candidate in candidates) {
            if (candidate.date == closest) dueDates.putIfAbsent(candidate.id, event.date)
        }
    }
    return map { payment ->
        val previous = payment.defaultDueDate
        val due = dueDates[payment.id]
        when {
            due != null -> payment.copy(defaultDueDate = due)
            previous != null && previous != payment.date && events.any { it.date == previous && it.matches(payment) } ->
                payment.copy(defaultDueDate = null)
            else -> payment
        }
    }
}
