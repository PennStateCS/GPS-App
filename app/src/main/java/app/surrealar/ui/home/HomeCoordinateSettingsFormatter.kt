package app.surrealar.ui.home

import app.surrealar.settings.model.CoordinateSystemSettings
import app.surrealar.settings.model.HorizontalSystem
import io.github.pennstatecs.geokit.projection.SpcsZones

/**
 * Home "Coordinate settings" card: the settings that decide how coordinates are shown and exported, one short line
 * each, as they are actually USED (effective values: a beta choice saved while the preview is off shows the
 * default it is replaced by, with a note). Pure (no Android) so it is unit-tested.
 */
object HomeCoordinateSettingsFormatter {

    data class Row(val label: String, val value: String, val heading:Boolean=false)
    data class Summary(val rows: List<Row>, val note: String?)

    /** Use the already converted toolbar result only for the same live source and settings. */
    fun withLiveHealth(s:CoordinateSystemSettings,frame:app.surrealar.ui.toolbar.ToolbarFrame?,
        source:app.surrealar.domain.model.LocationSourceType,receiverKey:String,
        live:app.surrealar.receiver.selection.LiveSourceState):Summary {
        val base=summary(s)
        val fix=live.fix
        val state=(frame?.result as? app.surrealar.ui.toolbar.ToolbarMapResult.Render)?.state
        val inputs=frame?.inputs
        if(fix==null || HomeAttributedFix.select(fix,source,live)==null)
            return base.copy(rows=base.rows+Row("Live conversion","",heading=true)+Row("Status","Waiting for position"))
        val matching=inputs!=null && inputs.coordSettings==s && inputs.source==source &&
            inputs.fix?.provider==fix.provider &&
            inputs.fix?.provenance?.connectionGeneration==fix.provenance?.connectionGeneration &&
            (source==app.surrealar.domain.model.LocationSourceType.INTERNAL || inputs.receiverKey==receiverKey) &&
            state!=null && !state.isWaiting && !state.isStale
        if(!matching)return base.copy(rows=base.rows+Row("Live conversion","",heading=true)+Row("Status","Awaiting current conversion"))
        val p=frame?.coords
        val rows=buildList {
            addAll(base.rows)
            add(Row("Live conversion","",heading=true))
            if(p==null) add(Row("Status","Unavailable"))
            else {
                add(Row("Actual output",p.horizontal.label+" · "+app.surrealar.coords.CoordinateFormat.datumLabel(p)))
                if(p.zoneLabel!=null)add(Row("Live grid",p.zoneLabel+(if(p.outsideZone)" · outside zone" else "")))
                add(Row("Height availability",when {
                    p.heightLoading -> "Model data loading"
                    p.height==null -> p.heightUnavailableReason ?: "Unavailable"
                    else -> "Available · "+p.verticalLabel
                }))
                p.systemNote?.let { add(Row("Conversion note",it)) }
            }
            add(Row("Live receiver frame",fix.provenance?.sourceDatum?.name ?: "Not recorded"))
            add(Row("Live position frame",fix.provenance?.outputDatum?.name ?: "Not recorded"))
            fix.provenance?.transformation?.let { add(Row("Transformation",it)) }
            fix.provenance?.coordinateEpochYear?.takeIf { it.isFinite() }?.let {
                add(Row("Normalization epoch",String.format(java.util.Locale.US,"%.3f",it)))
            }
        }
        return base.copy(rows=rows)
    }

    fun summary(s: CoordinateSystemSettings): Summary {
        val h = s.effectiveHorizontal
        val system = when (h) {
            HorizontalSystem.STATE_PLANE ->
                SpcsZones.byEpsg(s.spcsZoneEpsg)?.let { "SPCS83 · ${it.label}" } ?: h.label
            HorizontalSystem.SPCS2022 ->
                s.spcs2022Zone?.substringAfter(':')?.takeIf { it.isNotBlank() }?.let { "SPCS2022 (beta) · zone $it" } ?: h.label
            else -> h.label
        }
        val datum = when (h) {
            // SPCS2022: the zone's own 2022 frame (NATRF/PATRF/CATRF/MATRF2022), at each position's epoch.
            HorizontalSystem.SPCS2022 -> "Zone's 2022 frame (beta)"
            else -> s.effectiveDatum.label
        }
        val rows = buildList {
            add(Row("System", system))
            add(Row("Datum", datum))
            add(Row("Units", s.unit.label))
            add(Row("Height", s.effectiveVertical.menuLabel))
            add(Row("Receiver datum", s.externalReceiverDatum.label))
            if (s.nsrs2022Preview) add(Row("NSRS 2022 preview", "On (beta)"))
        }
        val note = when {
            s.betaHorizontalSuspended || s.betaDatumSuspended || s.betaVerticalSuspended ->
                "A saved beta choice is not in use; defaults are shown (Settings → Coordinates)."
            else -> null
        }
        return Summary(rows, note)
    }
}
