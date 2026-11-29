package io.github.pennstatecs.geokit.gnss.accuracy

import io.github.pennstatecs.geokit.gnss.model.RtkStatus

/** Numerical solution classification, not independent verification of field accuracy. */
public enum class SolutionQuality { HIGH_ACCURACY, FIX_UNVERIFIED, ACCURACY_BELOW_TARGET, FLOAT, LOW_ACCURACY, POSITION_AVAILABLE }

public object SolutionQualityClassifier {
    public fun classify(status: RtkStatus, horizontalM: Double?, estimated: Boolean,
        targetM: Double, lowAccuracyM: Double): SolutionQuality {
        require(targetM.isFinite() && targetM > 0 && lowAccuracyM.isFinite() && lowAccuracyM >= targetM)
        val reported = horizontalM?.takeIf { !estimated && it.isFinite() && it > 0 }
        return when (status) {
            RtkStatus.FIX -> when {
                reported == null -> SolutionQuality.FIX_UNVERIFIED
                reported <= targetM -> SolutionQuality.HIGH_ACCURACY
                else -> SolutionQuality.ACCURACY_BELOW_TARGET
            }
            RtkStatus.FLOAT -> SolutionQuality.FLOAT
            else -> if (reported != null && reported > lowAccuracyM) SolutionQuality.LOW_ACCURACY else SolutionQuality.POSITION_AVAILABLE
        }
    }
}
