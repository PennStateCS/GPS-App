package app.surrealar.ui.home

import app.surrealar.domain.model.LocationSourceType
import app.surrealar.receiver.selection.LiveSourceKind
import app.surrealar.receiver.selection.LiveSourceState
import io.github.pennstatecs.geokit.gnss.model.Fix
import io.github.pennstatecs.geokit.gnss.model.Provider

/** Require the receiver core to attribute the very observation we display. Do not use wall time
 * to judge liveness: the switchboard owns receive-time expiry and generation fencing.
 */
internal object HomeAttributedFix {
    fun select(fix:Fix?,source:LocationSourceType,live:LiveSourceState):Fix? {
        if(fix==null || live.fix!==fix || fix.latDeg !in -90.0..90.0 ||
            fix.lonDeg !in -180.0..180.0)return null
        return fix.takeIf {
            when(live.kind) {
                LiveSourceKind.NONE -> false
                LiveSourceKind.DEVICE -> source==LocationSourceType.INTERNAL && fix.provider==Provider.INTERNAL
                LiveSourceKind.EXTERNAL -> source!=LocationSourceType.INTERNAL && live.external!=null &&
                    (fix.provider==Provider.EXTERNAL_TCP || fix.provider==Provider.EXTERNAL_BT)
                LiveSourceKind.REPLAY -> fix.provider==Provider.REPLAY
            }
        }
    }
}
