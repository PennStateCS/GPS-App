package io.github.pennstatecs.geokit.gnss.rtcm

/** RTCM3 CRC-24Q, polynomial 0x1864CFB, initial value zero, no final XOR. */
public object Crc24Q {
    public fun compute(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): Int {
        require(offset in 0..bytes.size && length in 0..(bytes.size-offset))
        var crc=0
        for(i in offset until offset+length){
            crc=crc xor ((bytes[i].toInt() and 255) shl 16)
            repeat(8){
                crc=crc shl 1
                if(crc and 0x1000000 != 0)crc=crc xor 0x1864CFB
            }
        }
        return crc and 0xFFFFFF
    }
}

/** A CRC-validated RTCM3 transport frame. Message number is the first 12 payload bits,
 * null if fewer than two payload bytes. This does not validate message body semantics.
 */
public class RtcmFrame internal constructor(payload: ByteArray) {
    private val data=payload.copyOf()
    public val messageType: Int? get()=if(data.size<2)null else
        ((data[0].toInt() and 255) shl 4) or ((data[1].toInt() and 255) ushr 4)
    public fun payload(): ByteArray=data.copyOf()
}

/** RTCM version 3 transport framing, not raw satellite observation decoding. */
public object Rtcm3 {
    public fun encode(payload: ByteArray): ByteArray {
        require(payload.size<=1023)
        val frame=ByteArray(payload.size+6)
        frame[0]=0xD3.toByte()
        frame[1]=(payload.size ushr 8).toByte();frame[2]=payload.size.toByte()
        payload.copyInto(frame,3)
        val crc=Crc24Q.compute(frame,0,frame.size-3)
        frame[frame.size-3]=(crc ushr 16).toByte()
        frame[frame.size-2]=(crc ushr 8).toByte()
        frame[frame.size-1]=crc.toByte()
        return frame
    }

    /** Returns null for malformed length, reserved bits, preamble or CRC. */
    public fun decode(bytes: ByteArray): RtcmFrame? {
        if(bytes.size<6||bytes[0]!=0xD3.toByte()||(bytes[1].toInt() and 0xFC)!=0)return null
        val n=((bytes[1].toInt() and 3) shl 8) or (bytes[2].toInt() and 255)
        if(bytes.size!=n+6)return null
        val crc=((bytes[n+3].toInt() and 255) shl 16) or ((bytes[n+4].toInt() and 255) shl 8) or (bytes[n+5].toInt() and 255)
        if(Crc24Q.compute(bytes,0,n+3)!=crc)return null
        return RtcmFrame(bytes.copyOfRange(3,n+3))
    }
}

/** Incremental RTCM3 stream decoder. Retains at most 1029 bytes between calls.
 * Accepts arbitrary chunk boundaries; skips noise and retries from the next candidate
 * preamble after invalid headers/CRC. A plausible incomplete frame waits for more bytes.
 * Not thread-safe; serialize calls. Reset on disconnect before feeding a new stream.
 */
public class RtcmStreamDecoder {
    private val buffer=ByteArray(1029)
    private var used=0
    public var validFrames: Long=0
        private set
    public var invalidCandidates: Long=0
        private set
    public var discardedBytes: Long=0
        private set

    public fun feed(bytes: ByteArray): List<RtcmFrame> {
        val frames=ArrayList<RtcmFrame>()
        for(b in bytes){
            buffer[used++]=b
            while(used>0){
                if(buffer[0]!=0xD3.toByte()){discard();continue}
                if(used<2)break
                if((buffer[1].toInt() and 0xFC)!=0){invalidCandidates++;discard();continue}
                if(used<3)break
                val size=6+((buffer[1].toInt() and 3) shl 8)+(buffer[2].toInt() and 255)
                if(used<size)break
                val f=Rtcm3.decode(buffer.copyOf(size))
                if(f==null){invalidCandidates++;discard();continue}
                frames.add(f);validFrames++
                buffer.copyInto(buffer,0,size,used);used-=size
            }
        }
        return frames
    }
    private fun discard(){buffer.copyInto(buffer,0,1,used);used--;discardedBytes++}
    public fun reset(){used=0;validFrames=0;invalidCandidates=0;discardedBytes=0}
}
