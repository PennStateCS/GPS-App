package app.surrealar.ui.openinar

import android.content.Context

/** Per model-linked anchor policy until the app has a separate project entity. */
internal object RegistrationCriteriaStore {
    private fun prefs(ctx:Context)=ctx.getSharedPreferences("registration_quality_v1",Context.MODE_PRIVATE)
    fun load(ctx:Context,id:String):RegistrationQuality.Criteria {
        val p=prefs(ctx);val d=RegistrationQuality.Criteria()
        fun number(key:String,default:Double)=p.getString("$id:$key",null)?.toDoubleOrNull() ?: default
        return RegistrationQuality.Criteria(number("fit",d.maxFitRmsM),number("check",d.maxCheckRmsM),
            number("point",d.maxCheckPointM),p.getInt("$id:count",d.minChecks),
            number("heading",d.maxHeadingSigmaDeg),number("sigma",d.maxParameterSigmaM),
            number("huber",d.robustCutoffM),p.getBoolean("$id:enforce",d.enforce))
    }
    fun save(ctx:Context,id:String,c:RegistrationQuality.Criteria):Boolean =
        prefs(ctx).edit().putString("$id:fit",c.maxFitRmsM.toString())
            .putString("$id:check",c.maxCheckRmsM.toString()).putString("$id:point",c.maxCheckPointM.toString())
            .putInt("$id:count",c.minChecks).putString("$id:heading",c.maxHeadingSigmaDeg.toString())
            .putString("$id:sigma",c.maxParameterSigmaM.toString()).putString("$id:huber",c.robustCutoffM.toString())
            .putBoolean("$id:enforce",c.enforce).commit()
}
