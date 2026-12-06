package app.surrealar.domain.repository

import app.surrealar.domain.model.ExternalConnectionType
import app.surrealar.domain.model.LocationSourceType
import io.github.pennstatecs.geokit.gnss.capture.GnssCaptureSettings
import app.surrealar.gnss.settings.GnssReceiverSettings
import app.surrealar.settings.model.AppearanceSettings
import app.surrealar.settings.model.ArDisplaySettings
import app.surrealar.settings.model.CoordinateDisplaySettings
import app.surrealar.settings.model.DeveloperSettings
import app.surrealar.settings.model.ExternalReceiverProfile
import app.surrealar.settings.model.ExternalReceiverSettings
import app.surrealar.settings.model.StakeoutSettings
import kotlinx.coroutines.flow.Flow

/**
 * Focused (role-segregated) settings interfaces.
 *
 * Each interface exposes ONE settings area so a consumer can depend only on what it actually uses
 * instead of the broad aggregate [SettingsRepository]. They are pure subsets: [SettingsRepository]
 * extends all of them, every member lives in exactly one of these, and they are all backed by the
 * single [app.surrealar.data.settings.repository.SettingsRepositoryImpl] over the one
 * Preferences DataStore (see `di/SettingsModule.kt`). Prefer these in new ViewModels/consumers; the
 * aggregate remains for screens that genuinely touch several areas. See `docs/settings-architecture.md`.
 */

/** Selected location/GNSS source (Internal / External / Simulator). */
interface LocationSourceSettingsRepository {
    val locationSource: Flow<LocationSourceType>
    suspend fun setLocationSource(v: LocationSourceType)
}

/** External GNSS receiver configuration (profile, transport, TCP host/port/name). */
interface ExternalReceiverSettingsRepository {
    val externalConnType: Flow<ExternalConnectionType>
    val externalTcpHost: Flow<String?>
    val externalTcpPort: Flow<Int?>
    val externalTcpName: Flow<String?>
    val externalReceiverProfile: Flow<ExternalReceiverProfile>
    /** Typed, sanitized aggregate of the external receiver settings (preferred over the individual flows). */
    val externalReceiverSettings: Flow<ExternalReceiverSettings>

    suspend fun setExternalReceiverProfile(profile: ExternalReceiverProfile)

    /**
     * Settings → Receiver → "Compensated NMEA output (Emlid Flow)" (RS4 / RS4 Pro). Defaults keep test fakes
     * and older implementations compiling: UNKNOWN, and a no-op setter.
     */
    val compensatedNmeaOutput: Flow<app.surrealar.settings.model.CompensatedOutputSetting>
        get() = kotlinx.coroutines.flow.flowOf(app.surrealar.settings.model.CompensatedOutputSetting.DEFAULT)
    suspend fun setCompensatedNmeaOutput(value: app.surrealar.settings.model.CompensatedOutputSetting) {}

    /**
     * Phase 5: who chose the stored profile (`external_receiver_profile_origin`; see
     * [app.surrealar.settings.model.ProfileOrigin.resolve] for installs without the key). The default (test fakes,
     * older implementations) is USER, the reading that never allows an automatic profile change.
     */
    val externalReceiverProfileOrigin: Flow<app.surrealar.settings.model.ProfileOrigin>
        get() = kotlinx.coroutines.flow.flowOf(app.surrealar.settings.model.ProfileOrigin.USER)

    /** Writes the profile and its origin together. Default: the profile only (implementations without origin). */
    suspend fun setExternalReceiverProfile(
        profile: ExternalReceiverProfile,
        origin: app.surrealar.settings.model.ProfileOrigin,
    ) { setExternalReceiverProfile(profile) }

    /** Phase 5: receivers that connected successfully (`external_recent_receivers`), newest first. Default: none. */
    val externalRecentReceivers: Flow<List<app.surrealar.settings.model.RecentReceiver>>
        get() = kotlinx.coroutines.flow.flowOf(emptyList())
    suspend fun setExternalRecentReceivers(list: List<app.surrealar.settings.model.RecentReceiver>) {}

    suspend fun setExternalReceiverSettings(settings: ExternalReceiverSettings)
    suspend fun setExternalConnType(v: ExternalConnectionType)
    suspend fun setExternalTcp(host: String, port: Int, name: String = "")
    suspend fun clearExternalTcp()

    /**
     * Bluetooth RFCOMM/SPP transport: the paired receiver's address (MAC) and a friendly name.
     * Defaults keep test fakes and older implementations compiling (no device, no-op setter); the
     * real implementation persists them and sets the connection type to [ExternalConnectionType.BT].
     */
    val externalBtAddress: Flow<String?>
        get() = kotlinx.coroutines.flow.flowOf(null)
    val externalBtName: Flow<String?>
        get() = kotlinx.coroutines.flow.flowOf(null)
    suspend fun setExternalBt(address: String, name: String = "") {}
    suspend fun clearExternalBt() {}

    /**
     * The receiver model the user confirmed for each paired Bluetooth device, by address (MAC) → profile key. A
     * Bluetooth receiver can't self-identify, so its model (and antenna phase-centre offset) is remembered per device
     * and restored on reconnect rather than inheriting whatever profile another receiver left active. Default: none.
     */
    val externalBtProfiles: Flow<Map<String, String>>
        get() = kotlinx.coroutines.flow.flowOf(emptyMap())
    suspend fun setExternalBtProfile(address: String, profileKey: String) {}
}

/** GNSS capture/averaging acceptance policy. */
interface GnssCaptureSettingsRepository {
    val gnssCaptureSettings: Flow<GnssCaptureSettings>
    suspend fun setGnssCaptureSettings(settings: GnssCaptureSettings)
}

/** AR overlay display preferences. */
interface ArDisplaySettingsRepository {
    val arDisplaySettings: Flow<ArDisplaySettings>
    suspend fun setArDisplaySettings(settings: ArDisplaySettings)
}

/** Coordinate list/detail display preferences. */
interface CoordinateDisplaySettingsRepository {
    val coordinateDisplaySettings: Flow<CoordinateDisplaySettings>
    suspend fun setCoordinateDisplaySettings(settings: CoordinateDisplaySettings)

    /** Coordinate system / datum / units / height reference used to express coordinates. */
    val coordinateSystemSettings: Flow<app.surrealar.settings.model.CoordinateSystemSettings>
        get() = kotlinx.coroutines.flow.flowOf(app.surrealar.settings.model.CoordinateSystemSettings())
    suspend fun setCoordinateSystemSettings(settings: app.surrealar.settings.model.CoordinateSystemSettings) {}

    /**
     * Points CSV export option: append the "Position reference" column to EVERY export (blank where not applicable).
     * Default false = the original six-column file.
     */
    val exportCsvPositionReference: Flow<Boolean>
        get() = kotlinx.coroutines.flow.flowOf(false)
    suspend fun setExportCsvPositionReference(enabled: Boolean) {}
}

/** Mock-location publishing toggle. */
interface MockLocationSettingsRepository {
    val mockLocationEnabled: Flow<Boolean>
    suspend fun setMockLocationEnabled(enabled: Boolean)
}

/**
 * AR-only model visibility state (separate from the coordinate `renderEnabled` / map selection).
 * [arVisibilityCustomized] false means "use map selection" (derive visibility from renderEnabled);
 * true means [arVisibleIds] is the authoritative AR-visible set. [arVisibilityMode] is SELECTED / NEARBY / ALL.
 */
interface ArVisibilitySettingsRepository {
    val arVisibilityMode: Flow<String>
    val arVisibilityCustomized: Flow<Boolean>
    val arVisibleIds: Flow<Set<String>>
    suspend fun setArVisibilityMode(mode: String)
    suspend fun setArVisibilityCustomized(customized: Boolean)
    suspend fun setArVisibleIds(ids: Set<String>)
}

/** GNSS receiver runtime preferences (e.g. high-accuracy mode). */
interface GnssReceiverSettingsRepository {
    val gnssReceiverSettings: Flow<GnssReceiverSettings>
    suspend fun setGnssReceiverSettings(settings: GnssReceiverSettings)
}

/** Developer/debug tools toggle. */
interface DeveloperSettingsRepository {
    val developerSettings: Flow<DeveloperSettings>
    suspend fun setDeveloperSettings(settings: DeveloperSettings)

    /** Raw NMEA Recording: the one-time privacy explanation was acknowledged (default false). */
    val rawNmeaPrivacyAcknowledged: Flow<Boolean>
        get() = kotlinx.coroutines.flow.flowOf(false)
    suspend fun setRawNmeaPrivacyAcknowledged(value: Boolean) {}
}

/** Theme/appearance preferences (theme mode, status bar, screen-awake, brightness). */
interface AppearanceSettingsRepository {
    val appearanceSettings: Flow<AppearanceSettings>
    suspend fun setAppearanceSettings(settings: AppearanceSettings)
}

/** Stakeout guidance preferences (tolerance, accuracy warning, haptics/audio, keep-screen-on, heading). */
interface StakeoutSettingsRepository {
    val stakeoutSettings: Flow<StakeoutSettings>
    suspend fun setStakeoutSettings(settings: StakeoutSettings)
}

/** Durable map display defaults (default map type/grid/labels, show-my-location, tools/drawer defaults). */
interface MapSettingsRepository {
    val mapSettings: Flow<app.surrealar.ui.rendermap.MapSettings>
    suspend fun setMapSettings(settings: app.surrealar.ui.rendermap.MapSettings)
}
