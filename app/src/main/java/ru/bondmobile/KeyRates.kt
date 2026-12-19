package ru.bondmobile

import androidx.room.Entity
import androidx.room.PrimaryKey
import java.io.StringReader
import java.math.BigDecimal
import java.math.RoundingMode
import java.net.URI
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.TreeMap
import javax.net.ssl.HttpsURLConnection
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.xml.sax.InputSource

@Entity(tableName = "key_rates")
data class KeyRateDay(@PrimaryKey val date: String, val percent: String)

internal data class KeyRateForecast(val average: BigDecimal, val asOf: LocalDate)

class KeyRateHistory(days: List<KeyRateDay> = emptyList()) {
    private val rates = TreeMap<LocalDate, BigDecimal>().apply {
        days.forEach { put(LocalDate.parse(it.date), it.percent.toBigDecimal()) }
    }

    internal fun rateOn(date: LocalDate): BigDecimal? = rates.floorEntry(date)?.value
    internal val lastDate: LocalDate? get() = if (rates.isEmpty()) null else rates.lastKey()

    internal fun forecast(start: LocalDate, end: LocalDate, today: LocalDate): KeyRateForecast? {
        if (start > today || end <= today) return null
        val latest = rates.floorKey(today) ?: return null
        var rate = rateOn(start) ?: return null
        var since = start
        var sum = BigDecimal.ZERO
        // Each change takes effect on its date. Carry the last observed rate through the remaining days.
        for ((day, next) in rates.subMap(start, false, today, true)) {
            if (rate.compareTo(next) == 0) continue
            sum += rate * ChronoUnit.DAYS.between(since, day).toBigDecimal()
            since = day
            rate = next
        }
        sum += rate * ChronoUnit.DAYS.between(since, end).toBigDecimal()
        val days = ChronoUnit.DAYS.between(start, end).toBigDecimal()
        return KeyRateForecast(sum.divide(days, 8, RoundingMode.HALF_UP), latest)
    }
}

internal object BankOfRussia {
    val firstDay: LocalDate = LocalDate.of(2013, 9, 17)

    fun history(from: LocalDate, today: LocalDate): List<KeyRateDay> {
        val body = """
            <soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/">
              <soap:Body><KeyRateXML xmlns="http://web.cbr.ru/">
                <fromDate>${from}T00:00:00</fromDate><ToDate>${today}T00:00:00</ToDate>
              </KeyRateXML></soap:Body>
            </soap:Envelope>
        """.trimIndent()
        val connection = URI("https://www.cbr.ru/DailyInfoWebServ/DailyInfo.asmx").toURL().openConnection() as HttpsURLConnection
        try {
            connection.connectTimeout = 8_000
            connection.readTimeout = 12_000
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "text/xml; charset=utf-8")
            connection.setRequestProperty("SOAPAction", "\"http://web.cbr.ru/KeyRateXML\"")
            connection.outputStream.use { it.write(body.toByteArray()) }
            check(connection.responseCode == 200)
            val xml = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            return decode(xml, from, today)
        } finally {
            connection.disconnect()
        }
    }

    internal fun decode(xml: String, from: LocalDate, today: LocalDate): List<KeyRateDay> {
        require(!xml.contains("<!DOCTYPE", ignoreCase = true))
        val builder = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        val document = builder.parse(InputSource(StringReader(xml)))
        val rows = document.getElementsByTagName("KR")
        val days = (0 until rows.length).map { index ->
            val row = rows.item(index) as Element
            fun field(name: String) = requireNotNull(row.getElementsByTagName(name).item(0)).textContent.trim()
            val day = LocalDate.parse(field("DT").substringBefore('T'))
            require(day in from..today)
            KeyRateDay(day.toString(), requireNotNull(field("Rate").decimalOrNull()).toPlainString())
        }.sortedBy { it.date }
        // Requests start at the first day of the series or at the last cached observation.
        require(days.firstOrNull()?.date == from.toString())
        require(days.zipWithNext().all { (a, b) -> a.date < b.date })
        return days
    }
}
