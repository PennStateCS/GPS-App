package io.github.pennstatecs.geokit.receiver.emlid.simulation

import io.github.pennstatecs.geokit.gnss.bus.adapters.NmeaFuser
import io.github.pennstatecs.geokit.gnss.capture.AveragingPolicy
import io.github.pennstatecs.geokit.gnss.capture.EpochReference
import io.github.pennstatecs.geokit.gnss.capture.ObservationSession
import io.github.pennstatecs.geokit.gnss.capture.OccupationReferenceGate
import io.github.pennstatecs.geokit.gnss.model.Fix
import io.github.pennstatecs.geokit.gnss.model.Provider
import io.github.pennstatecs.geokit.gnss.nmea.parse.DefaultNmeaRegistry
import io.github.pennstatecs.geokit.gnss.simulation.ReceiverEventKind
import io.github.pennstatecs.geokit.gnss.simulation.ReceiverScenario
import io.github.pennstatecs.geokit.receiver.emlid.EmlidReachModel
import io.github.pennstatecs.geokit.receiver.emlid.nmea.EmlidNmea
import io.github.pennstatecs.geokit.receiver.emlid.tilt.CompensatedNmeaOutput
import io.github.pennstatecs.geokit.receiver.emlid.tilt.EmlidEpochReference
import io.github.pennstatecs.geokit.receiver.emlid.tilt.EmlidPositionReference
import io.github.pennstatecs.geokit.receiver.emlid.tilt.EmlidTiltAssociator
import io.github.pennstatecs.geokit.receiver.emlid.tilt.EmlidTiltState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import java.time.Instant

/**
 * Virtual receiver test harness: replays a [ReceiverScenario] (virtual milliseconds, connection generations) through
 * the REAL GeoKit processing chain on a coroutine test scheduler — strict NMEA registry with the Emlid parsers,
 * [NmeaFuser] with ingestion-time provenance, TcpNmeaSource's generation rules (a line from a non-current reader is
 * never fused; a fix is published only while the connection that delivered it is current; end of stream flushes a
 * held GGA), [EmlidTiltAssociator] (real waiting on virtual time), [EmlidPositionReference] classification,
 * [OccupationReferenceGate] and [ObservationSession] with the generation-bound admission SurReal AR uses (evidence
 * revision read before classification; token commit + averaging under the associator's lock via runIfCurrent).
 *
 * It is not a production receiver provider and opens no socket. TCP socket ownership is tested separately with
 * loopback sockets (TcpNmeaSourceLifecycleTest); app-only policy (settings watchers, UI) is tested in the app.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class VirtualReceiverHarness(
    private val scope: TestScope,
    var model: EmlidReachModel? = EmlidReachModel.RS4,
    var output: CompensatedNmeaOutput = CompensatedNmeaOutput.DISABLED,
    var firmware: String? = "34.10",
    etcWaitMs: Long = 300,
) {
    val clock: () -> Long = { scope.testScheduler.currentTime }
    /** Virtual time at creation: [play] schedules trace events relative to it (several harnesses may share a scheduler). */
    val startMs: Long = clock()
    /** Virtual time each generation connected. */
    val connectedAt: MutableMap<Long, Long> = LinkedHashMap()
    private val registry = DefaultNmeaRegistry.create(verifyChecksum = true, requireChecksum = true, extraParsers = EmlidNmea.parsers)
    val associator = EmlidTiltAssociator(clock, etcWaitMs)

    /** Generation of the connected reader; null while disconnected. */
    var currentGeneration: Long? = null
        private set
    val published = ArrayList<Fix>()
    private val publishedFlow = MutableSharedFlow<Fix>(extraBufferCapacity = 4096)
    var staleLinesDropped = 0; private set
    var unparseableLines = 0; private set

    private val fuser = NmeaFuser(Provider.EXTERNAL_TCP, registry,
        onFix = { f ->
            val g = f.provenance?.connectionGeneration
            if (g != null && g == currentGeneration) { published += f; publishedFlow.tryEmit(f) }
        },
        onGsv = {}, clock = clock)

    fun connect(generation: Long) {
        connectedAt[generation] = clock()
        fuser.reset(); currentGeneration = generation; associator.beginConnection(generation)
    }

    /** End of stream of [generation]: a held GGA is flushed (published if that connection is still current). */
    fun disconnect(generation: Long) {
        if (generation != currentGeneration) return
        fuser.flush(); currentGeneration = null
    }

    fun line(generation: Long, line: String) {
        if (generation != currentGeneration) { staleLinesDropped++; return }
        val arrival = clock()
        val sentence = runCatching { registry.parse(line) }.getOrNull()
        if (sentence == null) { unparseableLines++; return }
        associator.onSentence(sentence, generation)
        fuser.accept(line, arrival, generation)
    }

    /** A receiver profile / output / firmware change: evidence reset (as ReceiverTiltMonitor does). */
    fun settingsChanged(model: EmlidReachModel? = this.model, output: CompensatedNmeaOutput = this.output, firmware: String? = this.firmware) {
        this.model = model; this.output = output; this.firmware = firmware
        associator.reset()
    }

    /** Replays [scenario], advancing virtual time to each event (the 100 ms GST hold ticker runs meanwhile). */
    fun play(scenario: ReceiverScenario) {
        for (e in scenario.events) {
            advanceTo(startMs + e.elapsedMs)
            when (e.kind) {
                ReceiverEventKind.CONNECT -> connect(e.generation)
                ReceiverEventKind.DISCONNECT -> disconnect(e.generation)
                ReceiverEventKind.LINE -> line(e.generation, e.line!!)
            }
            scope.runCurrent()
        }
    }

    fun advanceTo(ms: Long) {
        while (clock() < ms) {
            val step = minOf(100L, ms - clock())
            scope.advanceTimeBy(step); scope.runCurrent()
            fuser.flushIfStale()
        }
    }

    // ------------------------------------------------------------------------------------------------ occupation

    class Admitted(val fix: Fix, val admission: OccupationReferenceGate.Admission, val revision: Long)

    inner class Occupation(policy: AveragingPolicy, noValidEpochsMs: Long, referenceLossMs: Long) {
        val gate = OccupationReferenceGate(noValidEpochsMs, referenceLossMs)
        val averaged = ArrayList<Fix>()
        val classified = ArrayList<Pair<Fix, EpochReference>>()
        var last: Admitted? = null
        val session: ObservationSession = ObservationSession(scope.backgroundScope,
            publishedFlow.filter { classifyAndDecide(it) }, policy, monotonicNowMs = clock,
            admit = { f, average ->
                val a = last
                if (a == null || a.fix !== f) false else {
                    last = null
                    associator.runIfCurrent(f, a.revision) { if (gate.commit(a.admission)) { average(); averaged += f; true } else false }
                }
            })

        private suspend fun classifyAndDecide(fix: Fix): Boolean {
            val revision = associator.evidenceRevision
            val tilt = associator.associate(fix)
            val reference = if (!associator.isCurrent(fix)) EpochReference.MAY_BE_COMPENSATED else {
                val tiltOnBefore = associator.latestReading()?.state?.let { it != EmlidTiltState.OFF } == true
                val result = EmlidPositionReference.classify(model, output, firmware, tilt, tiltOnBefore)
                val ref = EmlidEpochReference.of(result)
                classified += fix to ref
                val st = session.state.value
                if (st is ObservationSession.State.Complete || st is ObservationSession.State.Paused) return false
                val n = (st as? ObservationSession.State.Capturing)?.samples ?: 0
                return when (gate.decide(EmlidEpochReference.evidence(ref, result, tilt), n, clock())) {
                    is OccupationReferenceGate.Decision.Accept -> { last = gate.lastAdmission?.let { Admitted(fix, it, revision) }; true }
                    else -> false
                }
            }
            classified += fix to reference
            gate.decide(EmlidEpochReference.evidence(reference, null, tilt), 0, clock())
            return false
        }
    }

    fun startOccupation(
        policy: AveragingPolicy = AveragingPolicy(minDurationSec = 0, maxDurationSec = 600, minSamples = 1_000,
            requiredMinStatus = io.github.pennstatecs.geokit.gnss.model.RtkStatus.FIX, maxFixAgeSec = 3, maxDiffAgeSec = 10),
        noValidEpochsMs: Long = 10_000, referenceLossMs: Long = 10_000,
    ): Occupation = Occupation(policy, noValidEpochsMs, referenceLossMs).also { it.session.start(); scope.runCurrent() }

    companion object {
        /** 17:00 UTC today: GGA carries no date, so the fuser dates it from the device clock (as on a live receiver). */
        val DAY0: Instant = java.time.LocalDate.now(java.time.ZoneOffset.UTC).atTime(17, 0).toInstant(java.time.ZoneOffset.UTC)
    }
}
