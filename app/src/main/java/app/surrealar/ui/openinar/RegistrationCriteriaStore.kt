package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.ar.calibration.RegistrationQuality

import android.content.Context

/** Per model-linked anchor policy until the app has a separate project entity. */
internal object RegistrationCriteriaStore {
    private fun prefs(ctx:Context)=ctx.getSharedPreferences("registration_quality_v1",Context.MODE_PRIVATE)
    private val NUMBER_KEYS=listOf("fit","check","point","heading","sigma","huber")

    /**
     * Loads the saved acceptance criteria for [id], or the defaults when nothing was ever saved.
     *
     * All-or-nothing on purpose. A per-field fallback would let partial corruption — above all a
     * lost `enforce` entry — silently relax the policy to the permissive defaults while the other
     * stored limits still looked authoritative. So once any key for [id] exists, every key must be
     * present and valid; otherwise this throws and the caller is expected to fall back to an
     * enforcing policy and tell the user.
     *
     * @throws IllegalArgumentException if the stored record is incomplete, unparseable or invalid.
     */
    fun load(ctx:Context,id:String):RegistrationQuality.Criteria {
        val p=prefs(ctx)
        val keys=NUMBER_KEYS.map { "$id:$it" }+listOf("$id:count","$id:enforce")
        val present=keys.count { p.contains(it) }
        if (present==0) return RegistrationQuality.Criteria()
        require(present==keys.size) { "Saved registration criteria are incomplete" }
        fun number(key:String):Double {
            val raw=requireNotNull(p.getString("$id:$key",null)) { "Missing criterion $key" }
            return requireNotNull(raw.toDoubleOrNull()) { "Criterion $key is not a number" }
        }
        // getInt/getBoolean throw ClassCastException for a wrong stored type; map it to this
        // function's documented contract so the caller's single catch covers every corruption.
        return try {
            RegistrationQuality.Criteria(number("fit"),number("check"),number("point"),
                p.getInt("$id:count",0),number("heading"),number("sigma"),number("huber"),
                p.getBoolean("$id:enforce",true))
        } catch (e:ClassCastException) {
            throw IllegalArgumentException("Saved registration criteria have the wrong type",e)
        }
    }

    fun save(ctx:Context,id:String,c:RegistrationQuality.Criteria):Boolean =
        prefs(ctx).edit().putString("$id:fit",c.maxFitRmsM.toString())
            .putString("$id:check",c.maxCheckRmsM.toString()).putString("$id:point",c.maxCheckPointM.toString())
            .putInt("$id:count",c.minChecks).putString("$id:heading",c.maxHeadingSigmaDeg.toString())
            .putString("$id:sigma",c.maxParameterSigmaM.toString()).putString("$id:huber",c.robustCutoffM.toString())
            .putBoolean("$id:enforce",c.enforce).commit()
}
