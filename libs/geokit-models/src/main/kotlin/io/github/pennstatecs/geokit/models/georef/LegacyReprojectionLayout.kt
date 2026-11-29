package io.github.pennstatecs.geokit.models.georef

import io.github.pennstatecs.geokit.ellipsoid.Ellipsoid
import io.github.pennstatecs.geokit.local.LocalEnu
import io.github.pennstatecs.geokit.models.mesh.MeshPoint
import java.nio.ByteBuffer
import org.json.JSONObject
import kotlin.math.*

/** Strict subset for the legacy baked-degree convention. A nonlinear geographic
 * map cannot be commuted with a glTF node transform. Reject nonidentity nodes,
 * animation, skinning, morphs, cameras and geometry extensions rather than guess.
 */
internal object LegacyReprojectionLayout {
    internal data class Layout(val start:Long,val stride:Long,val count:Int,val width:Int,val id:Int) {
        val end:Long get()=start+(count-1L)*stride+width
    }
    /** A primitive's triangle source: its index accessor (null = non-indexed) and glTF mode. */
    internal data class Prim(val indices:Layout?,val mode:Int)
    internal data class Directions(val position:Layout,val normal:Layout?,val tangent:Layout?,val primitives:List<Prim> = emptyList())
    
    fun inspect(root:JSONObject,positions:Set<Int>,binLength:Long,src:ByteBuffer,binStart:Long):List<Directions> {
        fun empty(key:String)=!root.has(key)||root.getJSONArray(key).length()==0
        require(empty("animations")&&empty("skins")&&empty("cameras")&&empty("extensionsRequired"))
        require(!root.has("extensions"))
        // Allow only known material extensions whose meaning survives a change of model units and axes: unitless
        // factors, UV-space transforms and tangent-space directions (tangents are transformed with the geometry).
        // KHR_materials_volume is excluded: thicknessFactor / attenuationDistance are model-space distances that
        // reprojection would silently change (degrees or feet become metres). Unknown semantics fail closed.
        val allowed=setOf("KHR_materials_unlit","KHR_materials_clearcoat","KHR_materials_transmission",
            "KHR_materials_ior","KHR_materials_specular","KHR_materials_sheen","KHR_materials_emissive_strength",
            "KHR_texture_transform","KHR_materials_anisotropy")
        root.optJSONArray("extensionsUsed")?.let{a->for(i in 0 until a.length())require(a.getString(i) in allowed)}
        root.optJSONArray("nodes")?.let{nodes->
            for(i in 0 until nodes.length()){
                val n=nodes.getJSONObject(i)
                require(!n.has("skin")&&!n.has("weights")&&!n.has("camera")&&!n.has("extensions"))
                fun identity(key:String,expected:DoubleArray){
                    if(!n.has(key))return
                    val a=n.getJSONArray(key);require(a.length()==expected.size)
                    for(k in expected.indices)require((a.get(k) as Number).toDouble()==expected[k])
                }
                identity("translation",doubleArrayOf(0.0,0.0,0.0))
                identity("scale",doubleArrayOf(1.0,1.0,1.0))
                if(n.has("rotation")){
                    val a=n.getJSONArray("rotation");require(a.length()==4)
                    require((0..2).all{(a.get(it) as Number).toDouble()==0.0}&&abs((a.get(3) as Number).toDouble())==1.0)
                }
                identity("matrix",DoubleArray(16){if(it%5==0)1.0 else 0.0})
            }
        }
        val acc=root.getJSONArray("accessors");val views=root.getJSONArray("bufferViews")
        val buffers=root.getJSONArray("buffers")
        require(buffers.length()==1&&!buffers.getJSONObject(0).has("uri"))
        fun integer(o:JSONObject,k:String,default:Long?=null):Long {
            if(!o.has(k))return requireNotNull(default)
            val v=(o.get(k) as? Number)?.toDouble()?:throw IllegalArgumentException(k)
            require(v.isFinite()&&v>=0&&v<=Int.MAX_VALUE&&v==v.toLong().toDouble());return v.toLong()
        }
        // Validate the complete forest, including nodes outside the default scene.
        val nodes=root.optJSONArray("nodes")
        val nodeCount=nodes?.length()?:0
        require(nodeCount<=65536)
        val parent=IntArray(nodeCount){-1}
        val children=Array(nodeCount){IntArray(0)}
        val meshCount=root.getJSONArray("meshes").length()
        for(i in 0 until nodeCount){
            val n=requireNotNull(nodes).getJSONObject(i)
            require(!n.has("matrix")||(!n.has("translation")&&!n.has("rotation")&&!n.has("scale")))
            if(n.has("mesh"))require(integer(n,"mesh")<meshCount)
            if(n.has("children")){
                val a=n.getJSONArray("children")
                require(a.length()<=nodeCount)
                children[i]=IntArray(a.length()){j->
                    val v=(a.get(j) as? Number)?.toDouble()?:throw IllegalArgumentException("child")
                    require(v>=0&&v<nodeCount&&v==v.toInt().toDouble())
                    val k=v.toInt();require(parent[k]==-1&&k!=i);parent[k]=i;k
                }
            }
        }
        val queue=java.util.ArrayDeque<Int>()
        for(i in 0 until nodeCount)if(parent[i]==-1)queue.add(i)
        var visited=0
        while(queue.isNotEmpty()){val i=queue.removeFirst();visited++;for(k in children[i])queue.add(k)}
        require(visited==nodeCount){"Cyclic node graph"}
        val scenes=root.optJSONArray("scenes")
        if(root.has("scene"))require(integer(root,"scene")<(scenes?.length()?:0))
        if(scenes!=null)for(i in 0 until scenes.length()){
            val a=scenes.getJSONObject(i).optJSONArray("nodes")?:continue
            val seen=HashSet<Int>()
            for(j in 0 until a.length()){
                val v=(a.get(j) as? Number)?.toDouble()?:throw IllegalArgumentException("root")
                require(v>=0&&v<nodeCount&&v==v.toInt().toDouble())
                val k=v.toInt();require(parent[k]==-1&&seen.add(k))
            }
        }
        fun layout(id:Int,width:Int,strict:Boolean):Layout {
            val a=acc.getJSONObject(id)
            if(strict)require(integer(a,"componentType")==5126L&&a.getString("type")== (if(width==12)"VEC3" else "VEC4"))
            require(!a.has("sparse")&&!a.has("extensions")&&(!strict||!a.optBoolean("normalized",false)))
            val v=views.getJSONObject(integer(a,"bufferView").toInt())
            require(integer(v,"buffer")==0L&&!v.has("extensions"))
            val offset=integer(v,"byteOffset",0);val len=integer(v,"byteLength")
            val inside=integer(a,"byteOffset",0);val count=integer(a,"count")
            val stride=integer(v,"byteStride",width.toLong()).let{if(it==0L)width.toLong()else it}
            require(count>0&&stride>=width&&offset+len<=binLength&&offset+len<=integer(buffers.getJSONObject(0),"byteLength",binLength))
            require(inside+(count-1)*stride+width<=len)
            val alignment=when(integer(a,"componentType")){5120L,5121L->1;5122L,5123L->2;5125L,5126L->4;else->throw IllegalArgumentException("component")}
            require((offset+inside)%alignment==0L&&stride%alignment==0L)
            require(!v.has("byteStride")||v.getLong("byteStride")==0L||stride in 4L..252L)
            return Layout(offset+inside,stride,count.toInt(),width,id)
        }
        require(acc.length()<=4096&&views.length()<=4096&&positions.size<=4096)
        val positionLayouts=positions.map{layout(it,12,true)}
        val out=ArrayList<Directions>();val usage=HashMap<Int,Pair<String,Int>>()
        val meshes=root.getJSONArray("meshes")
        for(i in 0 until meshes.length()){
            val m=meshes.getJSONObject(i);require(!m.has("weights")&&!m.has("extensions"))
            val ps=m.getJSONArray("primitives")
            for(j in 0 until ps.length()){
                val prim=ps.getJSONObject(j)
                require(!prim.has("targets")&&!prim.has("extensions"))
                require(prim.optInt("mode",4) in 0..6)
                val attrs=prim.getJSONObject("attributes")
                require(attrs.has("POSITION"))
                val pos=integer(attrs,"POSITION").toInt()
                val pl=positionLayouts.first{it.id==pos}
                fun direction(name:String,width:Int):Layout? {
                    if(!attrs.has(name))return null
                    val id=integer(attrs,name).toInt();require(id !in positions)
                    val prior=usage.put(id,name to pos)
                    require(prior==null||prior==(name to pos))
                    require(!acc.getJSONObject(id).has("min")&&!acc.getJSONObject(id).has("max"))
                    return layout(id,width,true).also{require(it.count==pl.count)}
                }
                val n=direction("NORMAL",12);val t=direction("TANGENT",16)
                require(t==null||n!=null)
                val indexLayout=if(prim.has("indices")){
                    val ia=acc.getJSONObject(integer(prim,"indices").toInt())
                    val w=when(integer(ia,"componentType")){5121L->1;5123L->2;5125L->4;else->throw IllegalArgumentException("index type")}
                    layout(integer(prim,"indices").toInt(),w,false)
                }else null
                if(n!=null)out.add(Directions(pl,n,t,listOf(Prim(indexLayout,prim.optInt("mode",4)))))
                val keys=attrs.keys()
                while(keys.hasNext()){
                    val key=keys.next() as String
                    require(key=="POSITION"||key=="NORMAL"||key=="TANGENT"||key.startsWith("TEXCOORD_")||key.startsWith("COLOR_"))
                    if(key!="POSITION"&&key!="NORMAL"&&key!="TANGENT"){
                        val id=integer(attrs,key).toInt();require(id !in positions&&id !in usage)
                        val a=acc.getJSONObject(id);require(integer(a,"count")==pl.count.toLong())
                        val type=a.getString("type");val ct=integer(a,"componentType")
                        require(if(key.startsWith("TEXCOORD_"))type=="VEC2" else type=="VEC3"||type=="VEC4")
                        require(ct==5126L&&!a.optBoolean("normalized",false)||(ct==5121L||ct==5123L)&&a.optBoolean("normalized",false))
                    }
                }
                if(prim.has("indices")){
                    val id=integer(prim,"indices").toInt();require(id !in positions&&id !in usage)
                    val a=acc.getJSONObject(id);require(a.getString("type")=="SCALAR"&&!a.optBoolean("normalized",false))
                    val width=when(integer(a,"componentType")){5121L->1;5123L->2;5125L->4;else->throw IllegalArgumentException("index type")}
                    val ix=layout(id,width,false);require(ix.stride==width.toLong())
                    for(k in 0 until ix.count){
                        val at=(binStart+ix.start+k.toLong()*ix.stride).toInt()
                        val value=when(width){1->src.get(at).toLong() and 255L;2->src.getShort(at).toLong() and 65535L;else->src.getInt(at).toLong() and 0xffffffffL}
                        require(value<pl.count){"Index outside POSITION"}
                    }
                }
            }
        }
        // Every non-rewritten accessor must be disjoint from rewritten bytes.
        // Conservative range check permits same-stride disjoint interleaved fields.
        val writes=positionLayouts+out.flatMap{listOfNotNull(it.normal,it.tangent)}.distinctBy{it.id}
        fun disjoint(a:Layout,b:Layout):Boolean {
            if(a.end<=b.start||b.end<=a.start)return true
            if(a.stride!=b.stride)return false
            val d=Math.floorMod(b.start-a.start,a.stride)
            return d>=a.width&&d+b.width<=a.stride
        }
        for(i in writes.indices)for(j in 0 until i){
            val a=writes[i];val b=writes[j]
            val samePosition=a.id in positions&&b.id in positions&&a.start==b.start&&a.stride==b.stride&&a.count==b.count
            require(samePosition||disjoint(a,b))
        }
        for(i in 0 until acc.length()){
            if(writes.any{it.id==i})continue
            val a=acc.getJSONObject(i)
            val component=when(a.getInt("componentType")){5120,5121->1;5122,5123->2;5125,5126->4;else->throw IllegalArgumentException("component")}
            val count=when(a.getString("type")){"SCALAR"->1;"VEC2"->2;"VEC3"->3;"VEC4"->4;else->throw IllegalArgumentException("accessor type")}
            val other=layout(i,component*count,false)
            require(writes.all{disjoint(it,other)})
        }
        // Images must never alias rewritten vertex bytes.
        root.optJSONArray("images")?.let{images->for(i in 0 until images.length()){
            val image=images.getJSONObject(i)
            if(image.has("bufferView")){
                val v=views.getJSONObject(image.getInt("bufferView"))
                val start=integer(v,"byteOffset",0);val end=start+integer(v,"byteLength")
                require(integer(v,"buffer")==0L&&end<=binLength)
                require(writes.all{it.end<=start||it.start>=end})
            }
        }}
        // A semantic alias via the same accessor is also invalid.
        for(i in 0 until meshes.length()){
            val ps=meshes.getJSONObject(i).getJSONArray("primitives")
            for(j in 0 until ps.length()){
                val prim=ps.getJSONObject(j);val attrs=prim.getJSONObject("attributes");val keys=attrs.keys()
                while(keys.hasNext()){
                    val key=keys.next() as String;val id=integer(attrs,key).toInt()
                    if(key!="POSITION"&&key!="NORMAL"&&key!="TANGENT")require(id !in usage&&id !in positions)
                }
                if(prim.has("indices"))require(prim.getInt("indices") !in usage&&prim.getInt("indices") !in positions)
            }
        }
        // One record per (POSITION, NORMAL, TANGENT); keep every primitive's triangles as geometric evidence.
        return out.groupBy{Triple(it.position.id,it.normal?.id,it.tangent?.id)}.values
            .map{g->g.first().copy(primitives=g.flatMap{it.primitives})}
    }

    /** Columns of the analytic Jacobian in output west/up/north axes, source
     * X=longitude degrees, Y=ellipsoidal metres, Z=negative latitude degrees. */
    private fun jacobian(enu:LocalEnu,lon:Double,h:Double,negativeLat:Double):Array<MeshPoint>{
        val lat=-negativeLat;val phi=Math.toRadians(lat);val lam=Math.toRadians(lon)
        val sp=sin(phi);val cp=cos(phi);val sl=sin(lam);val cl=cos(lam)
        val e=Ellipsoid.WGS84
        val eastScale=(e.primeVerticalRadiusM(lat)+h)*cp*Math.PI/180
        val northScale=(e.meridianRadiusM(lat)+h)*Math.PI/180
        require(eastScale>1e-6&&northScale>0)
        fun output(x:Double,y:Double,z:Double):MeshPoint{
            val v=enu.enuFromEcefDelta(x,y,z);return MeshPoint(-v[0],v[2],v[1])
        }
        return arrayOf(output(-sl*eastScale,cl*eastScale,0.0),
            output(cp*cl,cp*sl,sp),
            output(sp*cl*northScale,sp*sl*northScale,-cp*northScale))
    }
    /** Per-vertex triangle evidence for the normal-convention vote. [normals]: area-weighted normals of the
     * non-degenerate triangles in SOURCE coordinates (glTF winding), float precision (12 B per vertex; votes only),
     * zero for a vertex no rendered triangle uses. [nonTriangle]: vertices referenced by point or line primitives. */
    private class Evidence(val normals:FloatArray,val nonTriangle:java.util.BitSet)

    private fun triangleEvidence(r:Directions,src:ByteBuffer,binStart:Long,read:(Layout,Int)->MeshPoint):Evidence {
        val acc=FloatArray(r.position.count*3);val nonTriangle=java.util.BitSet()
        fun index(p:Prim,k:Int):Int{
            val ix=p.indices?:return k
            val at=(binStart+ix.start+k.toLong()*ix.stride).toInt()
            return when(ix.width){1->src.get(at).toInt() and 255;2->src.getShort(at).toInt() and 65535;else->src.getInt(at)}
        }
        fun add(i:Int,j:Int,k:Int){
            if(i==j||j==k||i==k)return
            val a=read(r.position,i);val b=read(r.position,j);val c=read(r.position,k)
            val f=(b-a).cross(c-a)
            if(!(f.norm()>0))return
            for(v in intArrayOf(i,j,k)){acc[3*v]+=f.x.toFloat();acc[3*v+1]+=f.y.toFloat();acc[3*v+2]+=f.z.toFloat()}
        }
        for(p in r.primitives){
            val n=p.indices?.count?:r.position.count
            when(p.mode){
                4->for(t in 0 until n/3)add(index(p,3*t),index(p,3*t+1),index(p,3*t+2))
                5->for(t in 0 until n-2)if(t%2==0)add(index(p,t),index(p,t+1),index(p,t+2)) else add(index(p,t+1),index(p,t),index(p,t+2))
                6->for(t in 1 until n-1)add(index(p,0),index(p,t),index(p,t+1))
                else->for(k in 0 until n)nonTriangle.set(index(p,k))
            }
        }
        return Evidence(acc,nonTriangle)
    }

    /**
     * Source normals are interpreted as covectors of the SOURCE coordinates (X, Y, Z in their declared units), so
     * they transform with J⁻ᵀ. An exporter could instead have stored metric normals while baking positions in
     * anisotropic units (degrees with metres, feet with metres); the two conventions disagree for oblique normals
     * (they coincide for axis-aligned normals and for conformal maps). Rather than guess, the stored normals must be
     * shown to follow the coordinate convention by the triangle geometry, per record (position + normal accessor):
     *
     * - a vertex is *sensitive* when its two interpretations differ by more than [AMBIGUITY_RAD];
     * - a sensitive vertex used by a rendered (non-degenerate) triangle votes "coordinate" only when its coordinate
     *   interpretation is within [AGREEMENT_RAD] of the area-weighted geometric normal AND closer to it than the
     *   metric interpretation (the two conventions are compared, not only one against a loose bound);
     * - at least 90 % of the voting vertices must vote "coordinate";
     * - a sensitive vertex used only by point or line primitives has no geometric evidence: the file is rejected;
     * - a vertex no rendered triangle, point or line uses does not vote (its normal is never displayed).
     *
     * This is a heuristic consistency test, not proof of the exporter's convention: it can reject legitimately
     * authored normals that deviate strongly from the geometry (bent / artist normals), and it cannot detect a
     * convention error below [AMBIGUITY_RAD]. An explicit normal convention in the declaration would replace it.
     */
    private class ConventionVote {
        var voting=0;var coordinate=0;var unevaluable=0
    }
    private val AMBIGUITY_RAD=Math.toRadians(1.0)
    private val AGREEMENT_RAD=Math.toRadians(45.0)

    fun transformDirections(records:List<Directions>,src:ByteBuffer,binStart:Long,enu:LocalEnu,dst:ByteBuffer,outBinStart:Long, differential:((MeshPoint)->Array<MeshPoint>)?=null){
        fun write(offset:Long,x:Double,y:Double,z:Double){
            val at=(outBinStart+offset).toInt();dst.putFloat(at,x.toFloat());dst.putFloat(at+4,y.toFloat());dst.putFloat(at+8,z.toFloat())
        }
        fun offset(l:Layout,i:Int)=l.start+i.toLong()*l.stride
        fun read(l:Layout,i:Int):MeshPoint{
            val at=(binStart+offset(l,i)).toInt()
            return MeshPoint(src.getFloat(at).toDouble(),src.getFloat(at+4).toDouble(),src.getFloat(at+8).toDouble())
        }
        val written=HashSet<Int>()
        for(r in records){
            val n=requireNotNull(r.normal)
            val writeNormal=written.add(n.id)
            val writeTangent=r.tangent?.let{written.add(it.id)}?:false
            var evidence:Evidence?=null;val vote=ConventionVote()
            for(i in 0 until r.position.count){
                val p=read(r.position,i);val normal=read(n,i)
                require(abs(normal.norm()-1)<0.01)
                val (a,b,c)=differential?.invoke(p)?:jacobian(enu,p.x,p.y,p.z)   // once per vertex
                val det=a.dot(b.cross(c));require(det.isFinite()&&det>1e-12)
                fun covector(v:MeshPoint)=(b.cross(c)*v.x+c.cross(a)*v.y+a.cross(b)*v.z)*(1/det)
                val unit=covector(normal).unit()
                val metric=(a.unit()*normal.x+b.unit()*normal.y+c.unit()*normal.z).unit()
                if(unit.dot(metric)<cos(AMBIGUITY_RAD)){
                    val e=evidence?:triangleEvidence(r,src,binStart,::read).also{evidence=it}
                    val g=MeshPoint(e.normals[3*i].toDouble(),e.normals[3*i+1].toDouble(),e.normals[3*i+2].toDouble())
                    if(g.norm()>0){
                        val geo=covector(g).unit()
                        vote.voting++
                        if(unit.dot(geo)>=cos(AGREEMENT_RAD)&&unit.dot(geo)>metric.dot(geo))vote.coordinate++
                    }else if(e.nonTriangle.get(i))vote.unevaluable++
                }
                if(writeNormal)write(offset(n,i),unit.x,unit.y,unit.z)
                r.tangent?.let{t->
                    val v=read(t,i);require(abs(v.norm()-1)<0.01&&abs(v.dot(normal))<0.01)
                    val w=src.getFloat((binStart+offset(t,i)+12).toInt());require(w==1f||w == -1f)
                    val raw=a*v.x+b*v.y+c*v.z
                    val u=(raw-unit*raw.dot(unit)).unit()
                    if(writeTangent){write(offset(t,i),u.x,u.y,u.z);dst.putFloat((outBinStart+offset(t,i)+12).toInt(),if(det<0)-w else w)}
                }
            }
            // Output written above is staged (discarded by the caller on rejection).
            require(vote.unevaluable==0){"Normal convention cannot be established: normals on points or lines only"}
            require(vote.voting==0||vote.coordinate>=0.9*vote.voting){
                "Normals do not follow the source-coordinate convention (${vote.coordinate} of ${vote.voting})"}
        }
    }
}
