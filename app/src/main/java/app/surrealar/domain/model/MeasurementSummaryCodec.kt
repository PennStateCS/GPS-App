package app.surrealar.domain.model

import io.github.pennstatecs.geokit.gnss.capture.CaptureMeasurementSummary
import io.github.pennstatecs.geokit.gnss.model.MeasurementOrigin
import org.json.JSONObject

/** Versioned bounded encoding for stored capture metadata; invalid imported summaries are unknown. */
object MeasurementSummaryCodec {
    fun encode(s: CaptureMeasurementSummary): String = JSONObject()
        .put("v",1).put("heightNmea",s.ellipsoidalNmea).put("heightPlatform",s.ellipsoidalPlatform)
        .put("heightOther",s.ellipsoidalOther).put("geoidNmea",s.geoidNmea)
        .put("geoidPlatform",s.geoidPlatform).put("geoidMixed",s.geoidMixed).put("geoidOther",s.geoidOther)
        .put("horizontalOrigin",s.lastHorizontalAccuracy?.name ?: JSONObject.NULL)
        .put("verticalOrigin",s.lastVerticalAccuracy?.name ?: JSONObject.NULL).toString()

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
