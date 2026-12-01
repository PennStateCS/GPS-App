package io.github.pennstatecs.geokit.models.georef

import io.github.pennstatecs.geokit.datum.ReferenceFrame
import io.github.pennstatecs.geokit.ellipsoid.Ellipsoid
import io.github.pennstatecs.geokit.ellipsoid.GeodeticPosition
import io.github.pennstatecs.geokit.local.LocalEnu
import io.github.pennstatecs.geokit.projection.*
import io.github.pennstatecs.geokit.models.mesh.*
import kotlin.math.*

/** Source axes after explicit caller mapping: longitude/latitude/height,
 * easting/northing/height, or geocentric XYZ. No axis guessing. */
public enum class ModelCoordinateKind { GEOGRAPHIC, UTM, STATE_PLANE_83, ECEF }
/** How a model's vertical coordinate is referenced: ellipsoidal height, orthometric height (which
 *  requires a named vertical datum), or unknown. */
public enum class ModelHeightReference { ELLIPSOIDAL, ORTHOMETRIC, UNKNOWN }

/** State Plane EPSG identifies the metre CRS, even for input in feet.
 * Geographic angles are degrees. Epoch is descriptive; no propagation. */
public class ModelCoordinateReference(
    public val kind:ModelCoordinateKind,public val frameId:String,public val epochYear:Double?,
    public val horizontalMetresPerUnit:Double,public val verticalMetresPerUnit:Double,
    public val heightReference:ModelHeightReference,public val verticalDatum:String?,
    public val utmZone:Int?,public val utmHemisphere:Char?,public val statePlaneEpsg:Int?
) {
    init {
        val frame=requireNotNull(ReferenceFrame.fromId(frameId)){"Unknown reference frame"}
        require(epochYear==null||epochYear.isFinite())
        require(horizontalMetresPerUnit.isFinite()&&horizontalMetresPerUnit>0)
        require(verticalMetresPerUnit.isFinite()&&verticalMetresPerUnit>0)
        require(if(heightReference==ModelHeightReference.ORTHOMETRIC)!verticalDatum.isNullOrBlank() else verticalDatum==null)
        when(kind){
            ModelCoordinateKind.GEOGRAPHIC->require(horizontalMetresPerUnit==1.0)
            ModelCoordinateKind.UTM->{
                require(utmZone!=null&&utmZone in 1..60&&(utmHemisphere=='N'||utmHemisphere=='S'))
                require(frame.ellipsoid==Ellipsoid.WGS84){"UTM uses WGS84 ellipsoid"}
            }
            ModelCoordinateKind.STATE_PLANE_83->{
                require(frame==ReferenceFrame.NAD83_2011)
                require(statePlaneEpsg!=null&&SpcsZones.byEpsg(statePlaneEpsg)!=null)
            }
            ModelCoordinateKind.ECEF->{
                require(heightReference==ModelHeightReference.ELLIPSOIDAL)
                require(horizontalMetresPerUnit==verticalMetresPerUnit)
            }
        }
        if(kind!=ModelCoordinateKind.UTM)require(utmZone==null&&utmHemisphere==null)
        if(kind!=ModelCoordinateKind.STATE_PLANE_83)require(statePlaneEpsg==null)
    }
}

/** Origin in the source frame and epoch, ellipsoidal metres. */
public class ModelEnuOrigin(public val latitudeDeg:Double,public val longitudeDeg:Double,
    public val ellipsoidalHeightM:Double,public val frameId:String,public val epochYear:Double?) {
    init {
        require(latitudeDeg in -90.0..90.0&&longitudeDeg in -180.0..180.0&&ellipsoidalHeightM.isFinite())
        require(ReferenceFrame.fromId(frameId)!=null&&(epochYear==null||epochYear.isFinite()))
    }
}

/** Explicit caller-supplied undulation in the declared source frame and vertical datum.
 * Null means unavailable; never substitute a different model. */
public fun interface ModelUndulation {
    public fun undulationM(latitudeDeg:Double,longitudeDeg:Double):Double?
}

/** Same-frame conversion only. Orthometric input requires the caller to establish
 * the correct geoid dataset/version and frame. Unknown height reference fails closed. */
public class ModelCoordinateMapper(
    public val reference:ModelCoordinateReference,public val origin:ModelEnuOrigin,
    private val undulation:ModelUndulation?
) {
    private val frame=requireNotNull(ReferenceFrame.fromId(reference.frameId))
    private val local=LocalEnu(origin.latitudeDeg,origin.longitudeDeg,origin.ellipsoidalHeightM,frame.ellipsoid)
    private val zone=reference.statePlaneEpsg?.let{SpcsZones.byEpsg(it)}
    init {
        require(origin.frameId==reference.frameId&&origin.epochYear==reference.epochYear){"Origin frame/epoch mismatch"}
        require(reference.heightReference!=ModelHeightReference.UNKNOWN)
        require((reference.heightReference==ModelHeightReference.ORTHOMETRIC)==(undulation!=null))
        require(zone==null||zone.projection is Lcc2||zone.projection is Tm){"State Plane inverse unavailable"}
    }
    internal fun geographic(point:MeshPoint):GeodeticPosition {
        val h=point.z*reference.verticalMetresPerUnit
        val x=point.x*reference.horizontalMetresPerUnit
        val y=point.y*reference.horizontalMetresPerUnit
        require(h.isFinite()&&x.isFinite()&&y.isFinite())
        if(reference.kind==ModelCoordinateKind.ECEF){
            require(hypot(hypot(x,y),h) in 6_000_000.0..7_000_000.0){"ECEF outside terrestrial domain"}
            return frame.ellipsoid.fromEcef(x,y,h)
        }
        val (lat,lon)=when(reference.kind){
            ModelCoordinateKind.GEOGRAPHIC->point.y to point.x
            ModelCoordinateKind.UTM->Utm.inverse(x,y,requireNotNull(reference.utmZone),requireNotNull(reference.utmHemisphere))
            ModelCoordinateKind.STATE_PLANE_83->when(val projection=requireNotNull(zone).projection){
                is Lcc2->projection.inverse(x,y)
                is Tm->projection.inverse(x,y)
                else->error("State Plane inverse unavailable")
            }
            ModelCoordinateKind.ECEF->error("Handled above")
        }
        require(lat in -90.0..90.0&&lon in -180.0..180.0)
        if(reference.kind==ModelCoordinateKind.UTM){
            val hemi=requireNotNull(reference.utmHemisphere);val z=requireNotNull(reference.utmZone)
            require(lat in (if(hemi=='N')-1e-9..84.0 else -80.0..1e-9))
            require(abs(((lon-Utm.centralMeridianDeg(z)+540)%360)-180)<=3.0+1e-8){"Outside declared UTM zone"}
            val check=Utm.projection(z,hemi).forward(lat,lon)
            require(hypot(check.first-x,check.second-y)<=0.001){"UTM inverse closure failed"}
        }
        if(zone!=null){
            require(zone.contains(lat,lon)){"Outside State Plane area-of-use envelope"}
            val check=zone.projection.forward(lat,lon)
            require(hypot(check.first-x,check.second-y)<=0.001){"State Plane inverse closure failed"}
        }
        val n=if(undulation==null)0.0 else requireNotNull(undulation.undulationM(lat,lon)){"Height model unavailable"}
        require(n.isFinite()&&(h+n).isFinite())
        return GeodeticPosition(lat,lon,h+n)
    }
    public fun toEnu(point:MeshPoint):MeshPoint {
        val q=geographic(point)
        require(q.latDeg in -90.0..90.0&&q.lonDeg in -180.0..180.0&&q.heightM.isFinite())
        val e=local.toEnu(q.latDeg,q.lonDeg,q.heightM)
        return MeshPoint(e[0],e[1],e[2])
    }
    /** Returns longitude, latitude, ellipsoidal height, not projected coordinates. */
    public fun enuToGeographic(point:MeshPoint):MeshPoint {
        val q=local.toGeodetic(point.x,point.y,point.z)
        return MeshPoint(q.lonDeg,q.latDeg,q.heightM)
    }
    /** Vertex-wise conversion, preserving indices. No curved-edge subdivision,
     * normals, textures or material preservation. Caller establishes source winding.
     * Maximum radius bounds the intended local working domain. */
    public fun reproject(mesh:TriangleMesh,maxLocalRadiusM:Double):TriangleMesh {
        require(maxLocalRadiusM.isFinite()&&maxLocalRadiusM>0)
        val xyz=DoubleArray(mesh.vertexCount*3)
        for(i in 0 until mesh.vertexCount){
            val q=toEnu(mesh.vertex(i))
            require(q.norm()<=maxLocalRadiusM){"Model exceeds local radius budget"}
            xyz[3*i]=q.x;xyz[3*i+1]=q.y;xyz[3*i+2]=q.z
        }
        return TriangleMesh(xyz,mesh.indices())
    }
}
