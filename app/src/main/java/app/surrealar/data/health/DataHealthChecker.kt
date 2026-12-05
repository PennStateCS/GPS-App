package app.surrealar.data.health

import app.surrealar.data.local.dao.CoordinateDao
import app.surrealar.data.local.dao.ModelDao
import app.surrealar.data.local.entity.CoordinateEntity
import app.surrealar.data.local.entity.ModelEntity
import app.surrealar.domain.model.CaptureMethod
import app.surrealar.domain.model.CoordinateModelLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import kotlin.math.abs
import app.surrealar.coords.StoredDatum
import app.surrealar.domain.model.validCoordinateEpochOrNull
import app.surrealar.ui.openinar.placement.CanonicalPlacement
import io.github.pennstatecs.geokit.validation.LatLonValidation
import io.github.pennstatecs.geokit.datum.ReferenceFrame

/** Severity of a single health finding. */
enum class HealthSeverity { ERROR, WARNING }

/** One actionable health finding, including the offending record's name/id. */
data class HealthIssue(
    val severity: HealthSeverity,
    val category: String,
    val message: String
)

/** Result of a data health scan: totals plus the list of findings. */
data class DataHealthReport(
    val coordinateCount: Int,
    val modelCount: Int,
    val issues: List<HealthIssue>
) {
    val errorCount: Int get() = issues.count { it.severity == HealthSeverity.ERROR }
    val warningCount: Int get() = issues.count { it.severity == HealthSeverity.WARNING }

    /** Human-readable, grouped report suitable for a log or a dialog. */
    fun format(): String = buildString {
        appendLine("Data Health Report")
        appendLine("Coordinates: $coordinateCount   Models: $modelCount")
        appendLine("Errors: $errorCount   Warnings: $warningCount")
        if (issues.isEmpty()) {
            appendLine()
            appendLine("No issues found. ✅")
            return@buildString
        }
        issues.groupBy { it.category }.toSortedMap().forEach { (category, items) ->
            appendLine()
            appendLine("── $category (${items.size}) ──")
            items.forEach { appendLine("  [${it.severity}] ${it.message}") }
        }
    }
}

/**
 * Developer/diagnostic scan over the coordinate and model tables plus their files on disk.
 *
 * This is **read-only** — it never modifies or deletes data. It is intended for debug/dev use
 * (the caller is responsible for gating it to debug builds).
 */
class DataHealthChecker @Inject constructor(
    private val coordinateDao: CoordinateDao,
    private val modelDao: ModelDao
) {

    /**
     * Reads all coordinates and models and returns a [DataHealthReport] of detected issues. Runs on
     * the IO dispatcher and only reads — it never repairs or deletes anything; acting on the findings
     * is the caller's responsibility.
     */
    suspend fun check(): DataHealthReport = withContext(Dispatchers.IO) {
        analyze(coordinateDao.getAllCoordinatesList(), modelDao.getAllModelsList())
    }

    /** Read-only advisory inventory; absent ownership is not permission to delete audit evidence. */
    suspend fun registrationStorage(context: android.content.Context): String = withContext(Dispatchers.IO) {
        val points = coordinateDao.getAllCoordinatesList()
        val models = modelDao.getAllModelsList()
        val modelIds = models.mapTo(HashSet()) { it.id }
        val owners = points.associate { point ->
            app.surrealar.ui.openinar.RegistrationStorageInventory.ownerKey(point.id) to
                (CoordinateModelLink.resolveModelId(point.modelId,point.icon)?.let { it in modelIds } == true)
        }
        app.surrealar.ui.openinar.RegistrationStorageInventory.scan(context.noBackupFilesDir,owners)
            .format(coordinateDao.countPlacementSaveReceipts()) + "\n\n" +
            app.surrealar.ui.openinar.RegistrationRevisionAudit.scan(context.noBackupFilesDir,points,models,
                coordinateDao.readRegistrationGeneration()).format() + "\n\n" +
            app.surrealar.ui.openinar.RegistrationStorageBudget.usage(context).format()
    }

    internal suspend fun obsoleteRegistrationJournals(context:android.content.Context) =
        app.surrealar.ui.openinar.RegistrationDraftStore.obsoleteJournals(context,coordinateDao.registrationGeneration())

    internal suspend fun abandonRegistrationJournal(context:android.content.Context,
        selected:app.surrealar.ui.openinar.RegistrationDraftStore.ObsoleteJournal):Boolean =
        app.surrealar.ui.openinar.RegistrationDraftStore.abandonObsolete(context,selected,
            coordinateDao::registrationGeneration) { operation ->
            coordinateDao.placementSaveReceipt(operation)?.let {
                check(it.coordinateId==selected.anchorId) { "Receipt anchor mismatch" }
                check(it.databaseGeneration==selected.generation) { "Receipt generation mismatch" }
                true
            } ?: false
        }

    internal suspend fun registrationOrphans(context: android.content.Context) = withContext(Dispatchers.IO) {
        app.surrealar.ui.openinar.RegistrationOrphanReview.list(context.noBackupFilesDir,
            coordinateDao.getAllCoordinatesList().mapTo(HashSet()) { it.id })
    }

    internal suspend fun discardRegistrationOrphan(context: android.content.Context,
        selected: app.surrealar.ui.openinar.RegistrationOrphanReview.Candidate): Boolean = withContext(Dispatchers.IO) {
        check(coordinateDao.getById(selected.anchorId) == null) { "Anchor exists again" }
        when (selected.kind) {
            app.surrealar.ui.openinar.RegistrationOrphanReview.Kind.DRAFT ->
                app.surrealar.ui.openinar.RegistrationDraftStore.discardOrphan(context,selected) { action ->
                    coordinateDao.whileAnchorAbsent(selected.anchorId,action)
                }
            app.surrealar.ui.openinar.RegistrationOrphanReview.Kind.ARCHIVE ->
                coordinateDao.whileAnchorAbsent(selected.anchorId) {
                    app.surrealar.ui.openinar.RegistrationArchive.discardOrphan(context,selected)
                }
        }
    }

    /** Explicit maintenance; no current, legacy, or journal-referenced receipt is removed. */
    suspend fun retireRegistrationReceipts(context: android.content.Context): Int =
        app.surrealar.ui.openinar.RegistrationDraftStore.withProtectedOperations(context) { protected ->
            val generation = coordinateDao.registrationGeneration()
            coordinateDao.retireHistoricalReceipts(generation,protected)
        }

    /**
     * Pure, read-only analysis over already-loaded records. Extracted from [check] so it can be
     * unit-tested without DAOs. Touches the filesystem only to check model file/thumbnail existence.
     */
    fun analyze(coords: List<CoordinateEntity>, models: List<ModelEntity>): DataHealthReport {
        val modelIds = models.mapTo(HashSet()) { it.id }
        val now = System.currentTimeMillis()
        val issues = mutableListOf<HealthIssue>()

        for (c in coords) {
            val tag = "'${c.name}' (${c.id})"

            val latOk = LatLonValidation.isValidLatitude(c.latitude)
            val lonOk = LatLonValidation.isValidLongitude(c.longitude)
            if (!latOk || !lonOk) {
                issues += HealthIssue(HealthSeverity.ERROR, "Coordinate position",
                    "$tag has out-of-range lat/lon (${c.latitude}, ${c.longitude})")
            } else if (LatLonValidation.isNullIsland(c.latitude,c.longitude)) {
                issues += HealthIssue(HealthSeverity.ERROR, "Coordinate position",
                    "$tag is at 0,0 (null island)")
            }

            // altitude sanity (ellipsoidal height, metres)
            if (!c.altitude.isFinite()) {
                issues += HealthIssue(HealthSeverity.ERROR, "Coordinate altitude",
                    "$tag has a non-finite altitude (${c.altitude})")
            } else if (c.altitude == 0.0 && c.altitudeMsl == null && c.geoidSeparationM == null) {
                // Exact 0.0 with no MSL/geoid metadata is the classic "missing altitude saved as zero"
                // placeholder rather than a real sea-level measurement.
                issues += HealthIssue(HealthSeverity.WARNING, "Coordinate altitude",
                    "$tag has exactly 0.0 m altitude and no MSL/geoid metadata (possible missing-altitude placeholder)")
            }
            // h = H + N consistency when all three are present.
            val msl = c.altitudeMsl; val sep = c.geoidSeparationM
            if (c.altitude.isFinite() && msl != null && sep != null && msl.isFinite() && sep.isFinite()) {
                if (abs(c.altitude - (msl + sep)) > GEOID_TOLERANCE_M) {
                    issues += HealthIssue(HealthSeverity.WARNING, "Coordinate altitude",
                        "$tag fails h = H + N: altitude=${c.altitude}, MSL=$msl, geoidSep=$sep")
                }
            }

            // captureMethod present and recognized
            if (c.captureMethod.isNullOrBlank()) {
                issues += HealthIssue(HealthSeverity.WARNING, "Coordinate provenance",
                    "$tag has no captureMethod")
            } else if (CaptureMethod.fromStorage(c.captureMethod) == null) {
                issues += HealthIssue(HealthSeverity.WARNING, "Coordinate provenance",
                    "$tag has unrecognized captureMethod '${c.captureMethod}'")
            }
            // provider that couldn't be classified
            if (c.provider.name == "OTHER") {
                issues += HealthIssue(HealthSeverity.WARNING, "Coordinate provenance",
                    "$tag has unclassified provider (OTHER)")
            }

            // Null legacy provenance is allowed; explicit but inconsistent metadata is not.
            if (c.crsEpsg != null && StoredDatum.knownDatum(c.crsEpsg) == null)
                issues += HealthIssue(HealthSeverity.WARNING, "Coordinate provenance",
                    "$tag has unsupported stored geographic EPSG ${c.crsEpsg}")
            if (c.sourceFrame != null && !StoredDatum.hasConsistentFrame(c.crsEpsg,c.sourceFrame))
                issues += HealthIssue(HealthSeverity.WARNING, "Coordinate provenance",
                    "$tag has inconsistent or unknown source frame '${c.sourceFrame}'")
            if (c.receiverFrame != null && ReferenceFrame.fromId(c.receiverFrame) == null)
                issues += HealthIssue(HealthSeverity.WARNING, "Coordinate provenance",
                    "$tag has unknown receiver frame '${c.receiverFrame}'")
            if (c.coordinateEpoch != null && validCoordinateEpochOrNull(c.coordinateEpoch) == null)
                issues += HealthIssue(HealthSeverity.WARNING, "Coordinate provenance",
                    "$tag has invalid coordinate epoch ${c.coordinateEpoch}")

            // timestamps
            if (c.timestamp <= 0L) {
                issues += HealthIssue(HealthSeverity.WARNING, "Coordinate timestamp",
                    "$tag has a missing/zero timestamp")
            } else if (c.timestamp > now + FUTURE_SKEW_MS) {
                issues += HealthIssue(HealthSeverity.WARNING, "Coordinate timestamp",
                    "$tag has a future timestamp (${c.timestamp})")
            }

            // model link integrity
            val linkedId = CoordinateModelLink.resolveModelId(c.modelId, c.icon)
            if (linkedId != null && linkedId !in modelIds) {
                issues += HealthIssue(HealthSeverity.ERROR, "Model link",
                    "$tag links missing model id '$linkedId'")
            }
            if (c.modelId.isNullOrBlank() && c.icon.startsWith(CoordinateModelLink.LEGACY_MODEL_ICON_PREFIX)) {
                issues += HealthIssue(HealthSeverity.WARNING, "Model link",
                    "$tag still uses legacy icon=\"model:…\" (modelId not set)")
            }

            // suspicious accuracy
            for ((axis, value) in listOf("horizontal" to c.horizontalAccuracyM, "vertical" to c.verticalAccuracyM)) {
                val acc = value ?: continue
                if (!acc.isFinite() || acc < 0.0 || acc > SUSPICIOUS_ACCURACY_M) {
                    issues += HealthIssue(HealthSeverity.WARNING, "Coordinate quality",
                        "$tag has suspicious $axis accuracy ${acc}m")
                }
            }

            // per-coordinate model placement sanity. The adjustment is the canonical record (quaternion +
            // scale + EUS translation); a torn or invalid one is flagged, never silently reinterpreted (§9).
            when (val state = CanonicalPlacement.readColumns(
                c.modelQuatW, c.modelQuatX, c.modelQuatY, c.modelQuatZ,
                c.modelAdjScale, c.modelAdjEusXM, c.modelAdjEusYM, c.modelAdjEusZM,
            )) {
                is CanonicalPlacement.ColumnState.Incomplete ->
                    issues += HealthIssue(HealthSeverity.ERROR, "Coordinate placement",
                        "$tag has a torn canonical placement (${state.presentCount}/8 columns set); the model will not render")
                is CanonicalPlacement.ColumnState.Invalid ->
                    issues += HealthIssue(HealthSeverity.ERROR, "Coordinate placement",
                        "$tag has an invalid canonical placement (${state.reason}); the model will not render")
                CanonicalPlacement.ColumnState.Absent, is CanonicalPlacement.ColumnState.Present -> Unit
            }
            // Retained anchoring metadata sanity.
            val offsets = listOf(
                "modelVerticalOffsetM" to c.modelVerticalOffsetM,
                "modelOriginOffsetXM" to c.modelOriginOffsetXM,
                "modelOriginOffsetYM" to c.modelOriginOffsetYM,
                "modelOriginOffsetZM" to c.modelOriginOffsetZM,
            )
            for ((label, v) in offsets) v?.let {
                if (!it.isFinite()) {
                    issues += HealthIssue(HealthSeverity.WARNING, "Coordinate placement",
                        "$tag has a non-finite $label ($it)")
                } else if (abs(it) > SUSPICIOUS_OFFSET_M) {
                    issues += HealthIssue(HealthSeverity.WARNING, "Coordinate placement",
                        "$tag has a suspicious $label (${it}m)")
                }
            }
        }

        for (m in models) {
            val tag = "'${m.name}' (${m.id})"
            if (m.filePath.isBlank()) {
                issues += HealthIssue(HealthSeverity.ERROR, "Model file",
                    "$tag has a blank file path")
            } else if (!File(m.filePath).exists()) {
                issues += HealthIssue(HealthSeverity.ERROR, "Model file",
                    "$tag file is missing on disk: ${m.filePath}")
            }
            if (m.thumbnailFilePath.isNullOrBlank()) {
                issues += HealthIssue(HealthSeverity.WARNING, "Model thumbnail",
                    "$tag has no thumbnail")
            } else if (!File(m.thumbnailFilePath).exists()) {
                issues += HealthIssue(HealthSeverity.WARNING, "Model thumbnail",
                    "$tag thumbnail is missing on disk: ${m.thumbnailFilePath}")
            }
            if (!m.defaultScale.isFinite() || m.defaultScale <= 0.0 || m.defaultScale > SUSPICIOUS_SCALE) {
                issues += HealthIssue(HealthSeverity.WARNING, "Model placement",
                    "$tag has a suspicious defaultScale (${m.defaultScale})")
            }
            if (listOf(m.originOffsetXM,m.originOffsetYM,m.originOffsetZM).any { !it.isFinite() } ||
                abs(m.originOffsetXM) > SUSPICIOUS_OFFSET_M ||
                abs(m.originOffsetYM) > SUSPICIOUS_OFFSET_M ||
                abs(m.originOffsetZM) > SUSPICIOUS_OFFSET_M) {
                issues += HealthIssue(HealthSeverity.WARNING, "Model placement",
                    "$tag has a suspicious origin offset " +
                        "(${m.originOffsetXM}, ${m.originOffsetYM}, ${m.originOffsetZM})")
            }
        }

        return DataHealthReport(coords.size, models.size, issues)
    }

    private companion object {
        const val FUTURE_SKEW_MS = 24L * 60 * 60 * 1000   // 1 day clock-skew allowance
        const val SUSPICIOUS_ACCURACY_M = 50.0
        const val GEOID_TOLERANCE_M = 1.0                 // h = H + N agreement tolerance
        const val SUSPICIOUS_SCALE = 1000.0
        const val SUSPICIOUS_OFFSET_M = 10_000.0
    }
}
