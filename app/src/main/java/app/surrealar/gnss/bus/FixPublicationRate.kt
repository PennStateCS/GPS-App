package app.surrealar.gnss.bus

/** Fixed-memory measurement of successfully published observations, not receiver raw
 * output frequency. Owned by the switchboard publish lock; no UI collector counts fixes.
 */
internal class FixPublicationRate {
    private var start:Long?=null
    private var count=0L
    fun reset(){start=null;count=0}
    fun record(now:Long):Double? {
        val first=start
        if(first==null || now<first){start=now;count=0;return null}
        count++
        val elapsed=now-first
        if(elapsed<2000L)return null
        val rate=count.toDouble()*1000.0/elapsed
        start=now;count=0
        return rate
    }
}
