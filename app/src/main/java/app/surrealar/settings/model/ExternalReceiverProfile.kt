package app.surrealar.settings.model

import io.github.pennstatecs.geokit.gnss.nmea.parse.SentenceParser
import io.github.pennstatecs.geokit.gnss.nmea.sentence.NmeaSentence
import io.github.pennstatecs.geokit.gnss.receiver.AccuracyClass
import io.github.pennstatecs.geokit.gnss.receiver.ReceiverCapabilities
import io.github.pennstatecs.geokit.gnss.receiver.ReceiverVendor
import io.github.pennstatecs.geokit.receiver.emlid.EmlidReachModel
import io.github.pennstatecs.geokit.receiver.emlid.nmea.EmlidNmea

/**
 * Selectable external-receiver *profile*. This is metadata only — every profile uses the same live
 * External TCP NMEA pipeline (TcpNmeaSource → ExternalAdapter → NmeaFuser → FixSwitchboard). A
 * profile carries defaults, display labels and what the receiver is: its [vendor], [accuracyClass]
 * (selects the DOP × UERE fallback row), [capabilities] (battery / device / corrections status,
 * discovery) and any proprietary NMEA sentences it sends ([extraParsers]). It does NOT create a new
 * GNSS source.
 *
 * Persisted by [prefKey] (a stable string) in DataStore; never rename the keys. Default is
 * [REACH_RS2_PLUS] so existing installs keep their current "RS2+" labelling. The default TCP port
 * is 9000 — Emlid's position-streaming / NMEA output; 9001 is typically the base/corrections
 * (RTCM) output, not NMEA.
 */
enum class ExternalReceiverProfile(
    val prefKey: String,
    /** Full label, e.g. shown on the Settings receiver card and diagnostics. */
    val label: String,
    /** Short label for the space-constrained toolbar source token. */
    val shortLabel: String,
    /** Default TCP port applied when this profile is selected. */
    val defaultPort: Int,
    /** Optional setup hint shown under the profile selector; null = no hint. */
    val hint: String?,
    /** Receiver manufacturer. */
    val vendor: ReceiverVendor,
    /** Accuracy class used for the DOP × UERE fallback when the receiver reports no accuracy. */
    val accuracyClass: AccuracyClass,
    /**
     * Height (metres) of the antenna phase centre (L1) above the antenna reference point on the
     * bottom of the receiver: what the receiver's reported height refers to, relative to the point
     * users measure to. Null when unknown (the user enters it on the Receiver page). Vendor values
     * come from the receiver library (Emlid: geokit-receiver-emlid's EmlidReachModel).
     */
    val emlidModel: EmlidReachModel?,
    /** What the receiver reports beyond NMEA (drives which status UI is shown). */
    val capabilities: ReceiverCapabilities,
    /**
     * Proprietary NMEA sentence parsers this receiver needs, keyed by sentence tag. The live registry
     * is built once (TcpNmeaSource holds it for the app's lifetime), so it registers the union of
     * every profile's parsers; see GnssModule.provideNmeaRegistry.
     */
    val extraParsers: () -> Map<String, SentenceParser<out NmeaSentence>>,
) {
    GENERIC_NMEA_TCP(
        prefKey = "generic_nmea_tcp",
        label = "Generic NMEA TCP",
        shortLabel = "EXT",
        defaultPort = 9000,
        hint = null,
        vendor = ReceiverVendor.GENERIC,
        // Could be anything: assume single-frequency rather than survey grade.
        accuracyClass = AccuracyClass.SINGLE_FREQUENCY,
        emlidModel = null,
        capabilities = ReceiverCapabilities.NONE,
        extraParsers = { emptyMap() },
    ),
    REACH_RS2_PLUS(
        prefKey = "reach_rs2_plus",
        label = "Emlid Reach RS2+",
        shortLabel = "RS2+",
        defaultPort = 9000,
        hint = null,
        vendor = ReceiverVendor.EMLID,
        accuracyClass = AccuracyClass.SURVEY_MULTIBAND,
        emlidModel = EmlidReachModel.RS2_PLUS,   // 134 mm
        capabilities = ReceiverCapabilities.ALL,
        extraParsers = ::emlidParsers,
    ),
    REACH_RS4(
        prefKey = "reach_rs4",
        label = "Emlid Reach RS4",
        shortLabel = "RS4",
        defaultPort = 9000,
        hint = "Configure Emlid Flow → Position Streaming 1 as a TCP server with NMEA format.",
        vendor = ReceiverVendor.EMLID,
        accuracyClass = AccuracyClass.SURVEY_MULTIBAND,
        emlidModel = EmlidReachModel.RS4,        // 95 mm (L1)
        capabilities = ReceiverCapabilities.ALL,
        extraParsers = ::emlidParsers,
    ),
    REACH_RS4_PRO(
        prefKey = "reach_rs4_pro",
        label = "Emlid Reach RS4 Pro",
        shortLabel = "RS4 Pro",
        defaultPort = 9000,
        hint = "Configure Emlid Flow → Position Streaming 1 as a TCP server with NMEA format.",
        vendor = ReceiverVendor.EMLID,
        accuracyClass = AccuracyClass.SURVEY_MULTIBAND,
        emlidModel = EmlidReachModel.RS4_PRO,    // unknown (null): user enters it
        capabilities = ReceiverCapabilities.ALL,
        extraParsers = ::emlidParsers,
    );

    val phaseCenterOffsetM: Double? get() = emlidModel?.phaseCenterOffsetM

    companion object {
        fun fromEmlidModel(model: EmlidReachModel?): ExternalReceiverProfile? =
            model?.let { m -> entries.firstOrNull { it.emlidModel == m } }

        val DEFAULT = REACH_RS2_PLUS

        /** Resolves a persisted [prefKey] back to a profile; unknown/blank → [DEFAULT]. */
        fun fromPrefKey(key: String?): ExternalReceiverProfile =
            entries.firstOrNull { it.prefKey == key } ?: DEFAULT

        /** The profile whose [label] is [label] (as stored in a point's sourceDevice), or null. */
        fun fromLabel(label: String?): ExternalReceiverProfile? =
            label?.trim()?.let { l -> entries.firstOrNull { it.label.equals(l, ignoreCase = true) } }

        /** Parsers for every profile's proprietary sentences (what the single live registry registers). */
        fun allExtraParsers(): Map<String, SentenceParser<out NmeaSentence>> =
            entries.fold(emptyMap()) { acc, p -> acc + p.extraParsers() }

        /**
         * The port to use after the user switches from [previousProfile] to [newProfile]. Applies the
         * new profile's [defaultPort] only when [currentPort] is missing/invalid or was still following
         * the previous profile's default (i.e. not user-customized). A port the user typed is preserved
         * even when it happens to equal some profile's default (e.g. 9000) — switching profiles never
         * silently overwrites it.
         */
        fun portForProfileChange(currentPort: Int?, previousProfile: ExternalReceiverProfile,
            newProfile: ExternalReceiverProfile): Int {
            val following = currentPort == null || currentPort !in 1..65535 ||
                currentPort == previousProfile.defaultPort
            return if (following) newProfile.defaultPort else currentPort
        }
    }
}

/** Emlid Reach EBP / ETC messages from geokit-receiver-emlid (diagnostics only; they never affect fixes). */
private fun emlidParsers(): Map<String, SentenceParser<out NmeaSentence>> = EmlidNmea.parsers
