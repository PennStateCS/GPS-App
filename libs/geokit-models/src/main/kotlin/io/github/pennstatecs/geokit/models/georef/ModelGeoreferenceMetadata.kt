package io.github.pennstatecs.geokit.models.georef

import org.json.JSONObject

/** Caller-declared provenance for a source model and its local ENU output.
 * Geoid identification is required for orthometric source heights. No accuracy
 * claim or verification of the declared source reference is implied.
 */
public class ModelGeoreferenceMetadata(public val reference:ModelCoordinateReference,
    public val origin:ModelEnuOrigin,public val geoidModelId:String?,public val geoidDataVersion:String?,
    public val sourceAxes:String,public val outputAxes:String,public val sourceSha256:String?) {
    init {
        require(reference.frameId==origin.frameId&&reference.epochYear==origin.epochYear)
        require(sourceAxes.isNotBlank()&&outputAxes in setOf("ENU","WEST_UP_NORTH","EAST_UP_SOUTH"))
        require(sourceAxes.length<=256)
        require(if(reference.heightReference==ModelHeightReference.ORTHOMETRIC)
            !geoidModelId.isNullOrBlank()&&!geoidDataVersion.isNullOrBlank()
            else geoidModelId==null&&geoidDataVersion==null)
        require(sourceSha256==null||sourceSha256.matches(Regex("[0-9a-f]{64}")))
    }
}

/** Versioned JSON sidecar, with strict types for the known fields and no inferred defaults. */
public object ModelGeoreferenceCodec {
    public fun encode(m:ModelGeoreferenceMetadata):String {
        val r=m.reference;val o=m.origin
        fun obj(vararg pairs:Pair<String,Any?>):JSONObject=JSONObject().also{j->
            for((k,v) in pairs)j.put(k,v?:JSONObject.NULL)
        }
        return obj("version" to 1,
            "reference" to obj("kind" to r.kind.name,"frameId" to r.frameId,"epochYear" to r.epochYear,
                "horizontalMetresPerUnit" to r.horizontalMetresPerUnit,"verticalMetresPerUnit" to r.verticalMetresPerUnit,
                "heightReference" to r.heightReference.name,"verticalDatum" to r.verticalDatum,
                "utmZone" to r.utmZone,"utmHemisphere" to r.utmHemisphere?.toString(),"statePlaneEpsg" to r.statePlaneEpsg),
            "origin" to obj("latitudeDeg" to o.latitudeDeg,"longitudeDeg" to o.longitudeDeg,
                "ellipsoidalHeightM" to o.ellipsoidalHeightM,"frameId" to o.frameId,"epochYear" to o.epochYear),
            "geoidModelId" to m.geoidModelId,"geoidDataVersion" to m.geoidDataVersion,
            "sourceAxes" to m.sourceAxes,"outputAxes" to m.outputAxes,"sourceSha256" to m.sourceSha256).toString()
    }
    public fun decode(text:String):ModelGeoreferenceMetadata {
        require(text.length<=65536){"Metadata exceeds size budget"}
        // Malformed JSON is invalid input like any other: IllegalArgumentException, not org.json's JSONException.
        val j=io.github.pennstatecs.geokit.models.glb.BoundedJson.parseObject(text,65536)
        fun raw(o:JSONObject,k:String):Any? { require(o.has(k)){"Missing $k"};return if(o.isNull(k))null else o.get(k) }
        fun string(o:JSONObject,k:String):String?=raw(o,k)?.let{require(it is String);it}
        fun number(o:JSONObject,k:String):Double?=raw(o,k)?.let{require(it is Number);it.toDouble().also{v->require(v.isFinite())}}
        fun integer(o:JSONObject,k:String):Int?=number(o,k)?.let{require(it in Int.MIN_VALUE.toDouble()..Int.MAX_VALUE.toDouble()&&it==it.toInt().toDouble());it.toInt()}
        require(integer(j,"version")==1){"Unsupported georeference version"}
        val r=requireNotNull(j.optJSONObject("reference")){"Missing reference"};val o=requireNotNull(j.optJSONObject("origin")){"Missing origin"}
        val ref=ModelCoordinateReference(ModelCoordinateKind.valueOf(requireNotNull(string(r,"kind"))),
            requireNotNull(string(r,"frameId")),number(r,"epochYear"),requireNotNull(number(r,"horizontalMetresPerUnit")),
            requireNotNull(number(r,"verticalMetresPerUnit")),ModelHeightReference.valueOf(requireNotNull(string(r,"heightReference"))),
            string(r,"verticalDatum"),integer(r,"utmZone"),string(r,"utmHemisphere")?.let{require(it.length==1){"utmHemisphere must be one character"};it[0]},integer(r,"statePlaneEpsg"))
        val origin=ModelEnuOrigin(requireNotNull(number(o,"latitudeDeg")),requireNotNull(number(o,"longitudeDeg")),
            requireNotNull(number(o,"ellipsoidalHeightM")),requireNotNull(string(o,"frameId")),number(o,"epochYear"))
        return ModelGeoreferenceMetadata(ref,origin,string(j,"geoidModelId"),string(j,"geoidDataVersion"),
            requireNotNull(string(j,"sourceAxes")),requireNotNull(string(j,"outputAxes")),string(j,"sourceSha256"))
    }
}
