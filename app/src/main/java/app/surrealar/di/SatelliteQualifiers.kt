package app.surrealar.di

import javax.inject.Qualifier

/**
 * Qualifier for SatelliteInventory used by InternalAdapter.
 * Ensures separate satellite tracking per GNSS provider.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class InternalSatellites

/**
 * Qualifier for SatelliteInventory used by ExternalAdapter.
 * Ensures separate satellite tracking per GNSS provider.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ExternalSatellites

/**
 * Qualifier for the Bluetooth external receiver's SatelliteInventory — separate from the TCP
 * external inventory so switching transports never carries stale satellite state across.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ExternalBtSatellites

/** Qualifier for the Bluetooth RFCOMM [io.github.pennstatecs.geokit.gnss.bus.adapters.NmeaSource]. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ExternalBtSource

/** Qualifier for the Bluetooth external [app.surrealar.gnss.external.ExternalAdapter] and its reconnectable. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ExternalBtAdapter

