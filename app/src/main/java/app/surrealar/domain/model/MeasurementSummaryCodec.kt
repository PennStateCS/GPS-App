package app.surrealar.domain.model

import io.github.pennstatecs.geokit.gnss.capture.CaptureMeasurementSummary
import io.github.pennstatecs.geokit.gnss.model.MeasurementOrigin
import org.json.JSONObject

/** Versioned bounded encoding for stored capture metadata; invalid imported summaries are unknown. */
object MeasurementSummaryCodec {
    /**
     * Statement-style puts, not a fluent chain. Android's org.json returns `this` from [JSONObject.put],
     * but the mockable android.jar stub returns null under `unitTests.isReturnDefaultValues`, so a chain
     * NPEs in every pure-JVM unit test that reaches a capture save. Key insertion order is unchanged.
     */
    fun encode(s: CaptureMeasurementSummary): String {
        val o = JSONObject()
        o.put("v",1)
        o.put("heightNmea",s.ellipsoidalNmea)
        o.put("heightPlatform",s.ellipsoidalPlatform)
        o.put("heightOther",s.ellipsoidalOther)
        o.put("geoidNmea",s.geoidNmea)
        o.put("geoidPlatform",s.geoidPlatform)
        o.put("geoidMixed",s.geoidMixed)
        o.put("geoidOther",s.geoidOther)
        o.put("horizontalOrigin",s.lastHorizontalAccuracy?.name ?: JSONObject.NULL)
        o.put("verticalOrigin",s.lastVerticalAccuracy?.name ?: JSONObject.NULL)
        return o.toString()
    }

    fun decode(raw: String?, samples: Int?): CaptureMeasurementSummary? {
        if (raw == null || raw.length > 2048 || samples == null || samples <= 0) return null
        return runCatching {
            val o = JSONObject(raw)
            require(o.getInt("v") == 1)
            fun count(key: String): Int {
                val value = o.get(key) as Number
                val n = value.toDouble()
                require(n.isFinite() && n >= 0 && n <= samples && n == n.toInt().toDouble())
                return n.toInt()
            }
            fun origin(key: String): MeasurementOrigin? =
                if (o.isNull(key)) null else MeasurementOrigin.valueOf(o.getString(key))
            val s = CaptureMeasurementSummary(count("heightNmea"),count("heightPlatform"),count("heightOther"),
                count("geoidNmea"),count("geoidPlatform"),count("geoidMixed"),count("geoidOther"),
                origin("horizontalOrigin"),origin("verticalOrigin"))
            require(s.ellipsoidalNmea.toLong()+s.ellipsoidalPlatform+s.ellipsoidalOther == samples.toLong())
            require(s.geoidNmea.toLong()+s.geoidPlatform+s.geoidMixed+s.geoidOther <= samples.toLong())
            s
        }.getOrNull()
    }

    fun validated(raw: String?, samples: Int?): String? = decode(raw,samples)?.let(::encode)
}
