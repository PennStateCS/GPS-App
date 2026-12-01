/**
 * ViewModel for the Home screen.
 *
 * This demonstrates the basic ViewModel pattern in Android's MVVM architecture:
 * - ViewModels survive configuration changes (screen rotation, etc.)
 * - They separate business logic from UI logic
 * - They use LiveData to automatically update the UI when data changes
 *
 * Key concepts for students:
 * - MutableLiveData: Can be changed internally by the ViewModel
 * - LiveData: Read-only view exposed to the UI (Fragment/Activity)
 * - Observer pattern: UI automatically updates when LiveData changes
 */
package app.surrealar.ui.home

import androidx.lifecycle.ViewModel
import io.github.pennstatecs.geokit.gnss.model.FixSnapshot
import app.surrealar.gnss.diagnostics.DiagnosticData
import app.surrealar.gnss.diagnostics.DiagnosticsService
import io.github.pennstatecs.geokit.gnss.model.Fix
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/**
 * State holder for the Home screen, bridging the live GNSS/source data layer to the Home UI.
 */
@HiltViewModel
class HomeViewModel @Inject constructor(
    private val diagnosticsService: DiagnosticsService
) : ViewModel() {

    /** Direct references to the shared source, without Home-only replay or collection jobs. */
    val diagnosticData:StateFlow<DiagnosticData> = diagnosticsService.diagnosticData
    fun snapshotOf(fix:Fix?):FixSnapshot = fix?.let { FixSnapshots.of(it) } ?: FixSnapshots.EMPTY

    /**
     * Recent (last 60 s) NMEA parse errors for the Field Status card, from the cumulative
     * [DiagnosticData.totalParseErrors] (whose meaning the Developer page keeps). Held here so it survives rotation.
     */
    val parseErrorWindow = RecentCountWindow()
}
