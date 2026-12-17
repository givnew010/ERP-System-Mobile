package com.example.data.local

import androidx.room.TypeConverter
import com.example.util.MoneyMath
import com.squareup.moshi.FromJson
import com.squareup.moshi.JsonAdapter
import com.squareup.moshi.JsonReader
import com.squareup.moshi.JsonWriter
import com.squareup.moshi.ToJson
import java.math.BigDecimal

class DecimalConverters {
    @TypeConverter
    fun fromBigDecimal(value: BigDecimal?): String? {
        if (value == null) return null
        return MoneyMath.canonical(value).toPlainString()
    }

    @TypeConverter
    fun toBigDecimal(value: String?): BigDecimal? {
        val raw = value?.trim().orEmpty()
        if (raw.isEmpty()) return null
        return try {
            MoneyMath.canonical(BigDecimal(raw))
        } catch (_: NumberFormatException) {
            null
        }
    }
}

/**
 * Moshi adapter that writes BigDecimal as normalized plain decimal strings
 * and reads BOTH legacy JSON numbers (Double/Int/Long) and JSON strings.
 */
class BigDecimalJsonAdapter : JsonAdapter<BigDecimal>() {
    @FromJson
    override fun fromJson(reader: JsonReader): BigDecimal? {
        return when (reader.peek()) {
            JsonReader.Token.NULL -> reader.nextNull()
            JsonReader.Token.STRING -> {
                val raw = reader.nextString().trim()
                if (raw.isEmpty()) BigDecimal.ZERO else MoneyMath.canonical(BigDecimal(raw))
            }
            JsonReader.Token.NUMBER -> {
                val raw = reader.nextString().trim()
                if (raw.isEmpty()) BigDecimal.ZERO else MoneyMath.canonical(BigDecimal(raw))
            }
            else -> throw IllegalArgumentException("قيمة رقمية عشرية غير صالحة في JSON: ${reader.peek()}")
        }
    }

    @ToJson
    override fun toJson(writer: JsonWriter, value: BigDecimal?) {
        if (value == null) {
            writer.nullValue()
        } else {
            writer.value(MoneyMath.canonical(value).toPlainString())
        }
    }
}
