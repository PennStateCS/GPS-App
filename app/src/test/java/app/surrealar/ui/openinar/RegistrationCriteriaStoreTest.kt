package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.ar.calibration.RegistrationQuality

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Acceptance criteria are a safety policy, so a damaged record must never silently resolve to the
 * permissive defaults. [RegistrationCriteriaStore.load] is all-or-nothing: the caller is expected
 * to fall back to an enforcing policy and warn the user.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RegistrationCriteriaStoreTest {

    private val ctx: Context get() = ApplicationProvider.getApplicationContext()
    private fun prefs() = ctx.getSharedPreferences("registration_quality_v1", Context.MODE_PRIVATE)

    private val custom = RegistrationQuality.Criteria(
        maxFitRmsM = .04, maxCheckRmsM = .05, maxCheckPointM = .06, minChecks = 3,
        maxHeadingSigmaDeg = .5, maxParameterSigmaM = .07, robustCutoffM = .08, enforce = true)

    @Test fun nothingSavedYieldsTheDefaults() {
        assertEquals(RegistrationQuality.Criteria(), RegistrationCriteriaStore.load(ctx, "fresh-anchor"))
    }

    @Test fun roundTripsEveryField() {
        assertTrue(RegistrationCriteriaStore.save(ctx, "a1", custom))
        assertEquals(custom, RegistrationCriteriaStore.load(ctx, "a1"))
    }

    @Test fun perAnchorIsolation() {
        RegistrationCriteriaStore.save(ctx, "a1", custom)
        RegistrationCriteriaStore.save(ctx, "a2", custom.copy(maxFitRmsM = .5, enforce = false))
        assertEquals(.04, RegistrationCriteriaStore.load(ctx, "a1").maxFitRmsM, 1e-12)
        assertEquals(.5, RegistrationCriteriaStore.load(ctx, "a2").maxFitRmsM, 1e-12)
        assertTrue(RegistrationCriteriaStore.load(ctx, "a1").enforce)
    }

    /** The defect this pins: a lost `enforce` entry used to silently disable enforcement. */
    @Test fun aMissingEnforceEntryIsRejectedRatherThanDisablingEnforcement() {
        RegistrationCriteriaStore.save(ctx, "a1", custom)
        prefs().edit().remove("a1:enforce").commit()
        val e = runCatching { RegistrationCriteriaStore.load(ctx, "a1") }.exceptionOrNull()
        assertTrue("expected rejection, got $e", e is IllegalArgumentException)
    }

    @Test fun anyMissingFieldIsRejected() {
        for (key in listOf("fit", "check", "point", "count", "heading", "sigma", "huber")) {
            RegistrationCriteriaStore.save(ctx, "a1", custom)
            prefs().edit().remove("a1:$key").commit()
            assertTrue("removing $key should be rejected",
                runCatching { RegistrationCriteriaStore.load(ctx, "a1") }.isFailure)
        }
    }

    @Test fun unparseableNumberIsRejectedNotDefaulted() {
        RegistrationCriteriaStore.save(ctx, "a1", custom)
        prefs().edit().putString("a1:fit", "abc").commit()
        val e = runCatching { RegistrationCriteriaStore.load(ctx, "a1") }.exceptionOrNull()
        assertTrue("expected rejection, got $e", e is IllegalArgumentException)
    }

    @Test fun outOfRangeStoredValueIsRejectedByCriteriaValidation() {
        RegistrationCriteriaStore.save(ctx, "a1", custom)
        prefs().edit().putString("a1:fit", "-1.0").commit()
        assertTrue(runCatching { RegistrationCriteriaStore.load(ctx, "a1") }.isFailure)
    }

    @Test fun wrongStoredTypeIsReportedAsIllegalArgument() {
        RegistrationCriteriaStore.save(ctx, "a1", custom)
        // enforce stored as a String instead of a Boolean: getBoolean would throw ClassCastException.
        prefs().edit().putString("a1:enforce", "true").commit()
        val e = runCatching { RegistrationCriteriaStore.load(ctx, "a1") }.exceptionOrNull()
        assertTrue("expected IllegalArgumentException, got $e", e is IllegalArgumentException)
    }
}
