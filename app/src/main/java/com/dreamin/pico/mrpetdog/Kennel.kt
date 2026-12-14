@file:OptIn(com.pico.spatial.core.annotation.ExperimentalSpatialApi::class)
package com.dreamin.pico.mrpetdog

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.Log
import com.pico.spatial.core.ecs.*
import com.pico.spatial.core.ecs.animation.AnimationPlayConfig
import com.pico.spatial.core.ecs.animation.AnimationPlaybackController
import com.pico.spatial.core.ecs.animation.AnimationTransitionMode
import com.pico.spatial.core.ecs.resource.*
import com.pico.spatial.core.ecs.simulation.CollisionResponseMode
import com.pico.spatial.core.math.*
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File
import kotlin.math.*

internal fun V.sdk()=Vector3(x,y,z)
internal fun Vector3.toV()=V(x,y,z)
internal fun Entity.move(p:V){ components[TransformComponent::class.java]?.position=p.sdk() }
internal fun Entity.turn(x:Float=0f,y:Float=0f,z:Float=0f){components[TransformComponent::class.java]?.quaternion=EulerAngles(x,y,z).toQuat()}
internal fun Entity.size(x:Float,y:Float,z:Float){components[TransformComponent::class.java]?.scaleVector=Vector3(x,y,z)}
private fun Entity.group()=Entity().also(::addChild)

/** 金毛的四肢、耳朵和尾巴共用一副蒙皮骨架，状态改变时才切换动作。 */
internal class DogRig(art:Entity,private val jaw:Map<String,List<V>>) {
    private class Track(val actor:Entity) {
        val clips=actor.getAnimationResources().associateBy { it.getName().substringAfterLast('|').lowercase() }
        private var active:AnimationPlaybackController?=null
        private var tempo=1f
        fun play(key:String,seconds:Float) {
            val clip=clips[key]?:error("缺少动物动作 $key")
            val prev=active
            active=actor.playAnimation(clip,AnimationPlayConfig(
                transitionDuration=if(prev==null)0f else seconds,
                transitionMode=AnimationTransitionMode.CROSSFADE))
            tempo=1f
            prev?.close()
        }
        fun pace(next:Float){
            if(abs(next-tempo)<.035f)return
            active?.let{if(it.valid)it.setSpeed(next)}
            tempo=next
        }
        fun seconds()=active?.takeIf{it.valid}?.getTime()?.takeIf{it.isFinite()}?:0f
        fun close(){
            active?.close()
            clips.values.forEach{it.close()}
        }
    }
    // 模型完成装配前仍处于隐藏状态。只驱动蒙皮，避免根节点重复播放同一动作。
    private val tracks=(art.findSkinnedMeshEntity(true).asList()+art.findSkinnedMeshEntity(false).asList())
        .distinctBy{it.id}.map{Track(it)}.filter{it.clips.isNotEmpty()}
    private val available=tracks.map{it.clips.keys.toSet()}.reduceOrNull{a,b->a intersect b}?:emptySet()
    private var key=""
    private var turn=0f
    private var run=false
    private var previous=V(0f,.554f,.512f)
    private var contact=previous
    private var blendTime=0f
    init{
        Log.i("MRPet","蒙皮=${tracks.size} 动作=$available")
        check("idle" in available){"模型没有可播放的待机片段"}
        check(available.all{(jaw[it]?.size?:0)>1}){"动作与下颌采样不匹配"}
    }
    fun animate(p:Playground,dt:Float){
        turn+=(p.turnRate-turn)*(1f-exp(-dt*12f))
        run=p.speed>if(run)1.66f else 1.96f
        val steer=when{turn>1.24f->"_left";turn < -1.24f->"_right";else->""}
        val preferred=when{
            p.lowering->"idle"
            p.petting>0f->"play"
            run->"run"+steer
            p.speed>.14f || abs(turn)>1f->"walk"+steer
            else->"idle"
        }
        val next=when {
            preferred in available->preferred
            preferred.substringBefore('_') in available->preferred.substringBefore('_')
            else->"idle"
        }
        if(next!=key){
            previous=contact
            blendTime=if(key.isEmpty()).14f else 0f
            tracks.forEach{it.play(next,.14f)}
            key=next
            Log.i("MRPet","动作片段=$key")
        }
        val rate=when{
            key.startsWith("walk")->(p.speed/1.05f).coerceIn(.63f,1.55f)
            key.startsWith("run")->(p.speed/2.65f).coerceIn(.53f,1.40f)
            else->1f
        }
        tracks.forEach{it.pace(rate)}
        blendTime=min(.14f,blendTime+dt)
        if(p.carrying){
            // 与模型使用同一个动画时钟，即使播放速度和跑步方向变化，玩具也跟随下颌。
            val curve=jaw.getValue(key)
            val frame=(tracks.first().seconds().coerceAtLeast(0f)*30f)%(curve.size-1)
            val i=frame.toInt()
            val sample=curve[i].blend(curve[i+1],frame-i)
            contact=previous.blend(sample,blendTime/.14f)
        }
    }
    fun heldPosition(p:Playground):V {
        if(!p.carrying)return p.item
        val f=p.forward
        val atJaw=p.dog+V(f.z,0f,-f.x)*contact.x+V(y=contact.y)+
            f*(contact.z+if(p.toy==Toy.DISC).099f else .014f)
        val t=p.duck
        return atJaw.blend(p.item,t*t*(3f-2f*t))
    }
    fun close(){tracks.forEach{it.close()}}
}

/** 材质、阴影和投掷轨迹按场景分配一次，更新时只写节点变换。 */
internal class Kennel(private val context:Context,val world:Entity) {
    private val owned=ArrayList<Resource>()
    private fun <T:Resource> keep(r:T):T {owned+=r;return r}
    private val sphere=keep(MeshResource.createSphere(1f))
    private val unitBox=keep(MeshResource.createBox(Vector3(1f,1f,1f)))
    private fun painted(c:Color4)=keep(PhysicallyBasedMaterial.create()).apply{setBaseColor(c);setRoughness(.57f)}
    private fun flat(c:Color4)=keep(UnlitMaterial.create()).apply{setBaseColor(c);setApplyToneMapping(false)}
    private val ivory=painted(Color4(.99f,.78f,.42f,1f))
    private val cyan=painted(Color4(.018f,.63f,.61f,1f))
    private val stripe=painted(Color4(.98f,.41f,.095f,1f))
    private val bright=flat(Color4(.15f,.99f,.77f,1f))
    private val glitter=flat(Color4(1f,.58f,.115f,1f))
    private fun shape(parent:Entity,mat:Material,v:V,a:Float,b:Float,c:Float,mesh:MeshResource=sphere)=
        ModelEntity(mesh,mat).also{parent.addChild(it);it.size(a,b,c);it.move(v)}
    val actor=world.group()
    private val dogVisual=actor.group()
    val prop=world.group()
    private val bone=prop.group()
    private val disc=prop.group()
    private val trail=List(14){shape(world,bright,V(),.013f,.013f,.013f).apply{enabled=false}}
    private val glints=List(9){i->shape(world,if(i%2==0)glitter else bright,V(),.024f,.024f,.024f,unitBox).apply{enabled=false}}
    private val physics=keep(PhysicsMaterialResource())
    private fun hitArea(at:Entity,radius:Float,center:V)=at.group().apply{
        move(center)
        components.set(InteractableComponent())
        components.set(CollisionComponent(collisionShape=listOf(keep(ShapeResource.createSphere(radius))),physicsMaterial=physics,
            collisionResponseMode=CollisionResponseMode.TRIGGER_LITE))
    }
    val dogTarget=hitArea(actor,.36f,V(0f,.49f,.14f))
    val headTarget=hitArea(actor,.212f,V(0f,.69f,.38f))
    val toyTarget=hitArea(prop,.138f,V())
    private val blob=keep(MeshResource.createWithMeshModel(MeshModel(
        listOf(Vector3(-1f,0f,-1f),Vector3(1f,0f,-1f),Vector3(-1f,0f,1f),Vector3(1f,0f,1f)),
        listOf(0,2,1,1,2,3),normals=List(4){Vector3(0f,1f,0f)},
        uv0=listOf(Vector2(0f,1f),Vector2(1f,1f),Vector2(0f,0f),Vector2(1f,0f))),name="contact"))
    private val shade=keep(UnlitMaterial.create(BlendingMode.TRANSPARENT)).apply{
        val bitmap=Bitmap.createBitmap(128,128,Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawRect(0f,0f,128f,128f,Paint().apply{
            shader=RadialGradient(64f,64f,64f,intArrayOf(0xbd0d0a14.toInt(),0x810d0a14.toInt(),0x000d0a14),floatArrayOf(0f,.36f,1f),Shader.TileMode.CLAMP)
        })
        setCullingMode(MaterialCullingMode.NONE)
        setBaseColor(Color4(1f,1f,1f,1f))
        setBaseColorTexture(keep(TextureResource.create(bitmap)));setDepthWrite(false);setApplyToneMapping(false)
    }
    private val shadow=shape(world,shade,V(),.50f,1f,.65f,blob)
    private val tiny=shape(world,shade,V(),.21f,1f,.135f,blob)
    private var rig:DogRig?=null
    private var burst=0f
    private var lastToy:Toy?=null
    fun celebrate(){burst=.9f}

    init{
        // 统一在真实世界坐标中打光，保证转身时背毛的冷暖层次稳定。
        world.addChild(Entity().apply {
            components.set(DirectionalLightComponent(Color4(1f,.93f,.81f,1f),1520f))
            turn(-43f,-38f)
        })
        world.addChild(Entity().apply {
            components.set(DirectionalLightComponent(Color4(.74f,.83f,1f,1f),830f))
            turn(-23f,130f)
        })
        shape(bone,ivory,V(),.226f,.053f,.051f,unitBox)
        for(side in listOf(-1,1))for(k in listOf(-1,1))shape(bone,ivory,V(side*.108f,k*.023f),.044f,.039f,.038f)
        shape(bone,stripe,V(),.072f,.067f,.059f,unitBox)
        shape(disc,cyan,V(),.158f,.024f,.158f)
        shape(disc,ivory,V(y=.013f),.114f,.014f,.114f)
        shape(disc,cyan,V(y=.019f),.093f,.011f,.093f)
        shape(disc,stripe,V(.035f,.029f,0f),.025f,.004f,.025f)
        // 足底小范围的接触影随身体转向，落在同一个地平面上。
        for(side in listOf(-1,1))for(z in listOf(-.22f,.19f)){
            shape(actor,shade,V(side*.10f,.009f,z),.115f,1f,.138f,blob)
        }
    }
    suspend fun load(){
        val jaw=withContext(Dispatchers.IO){
            val data=context.assets.open("muzzle.json").bufferedReader().use{JSONObject(it.readText())}
            data.keys().asSequence().associateWith { key->
                val points=data.getJSONArray(key)
                List(points.length()){i->
                    val mm=points.getJSONArray(i)
                    V(mm.getInt(0)*.001f,mm.getInt(1)*.001f,mm.getInt(2)*.001f)
                }
            }
        }
        val file=withContext(Dispatchers.IO){
            File(context.cacheDir,"mine-golden-v3.glb").apply{
                context.assets.open("heidou.glb").use{src->outputStream().use{dst->src.copyTo(dst)}}
            }
        }
        val art=Entity.loadSuspend(file)
        // 只变换外层坐标系，保留导入模型的单位、朝向和骨骼绑定姿势。
        dogVisual.turn(y=180f)
        dogVisual.size(1.15f,1.15f,1.15f)
        dogVisual.move(V(0f,.001f,.075f))
        dogVisual.addChild(art)
        rig=DogRig(art,jaw)
        Log.i("MRPet","模型节点就绪")
    }
    fun show(p:Playground,dt:Float){
        actor.move(p.dog);actor.turn(y=p.heading*57.29578f)
        shadow.move(p.dog+V(y=.006f));shadow.turn(y=p.heading*57.29578f)
        rig?.animate(p,dt)
        if(lastToy!=p.toy){
            prop.enabled=p.toy!=Toy.NONE;bone.enabled=p.toy==Toy.BONE;disc.enabled=p.toy==Toy.DISC
            lastToy=p.toy
        }
        val propSize=if(p.mode==Mode.READY).76f else 1f
        prop.size(propSize,propSize,propSize)
        val toyCenter=rig?.heldPosition(p)?:p.item
        prop.move(toyCenter)
        val angle=p.spin*57.29578f
        val facing=if(p.carrying)p.heading*57.29578f else atan2(-p.ahead.x,-p.ahead.z)*57.29578f
        if(p.toy==Toy.DISC)prop.turn(if(p.mode==Mode.READY)32f else 0f,facing+angle,0f)
        else prop.turn(angle,facing,if(p.mode==Mode.READY)-23f else 0f)
        tiny.enabled=p.toy!=Toy.NONE && toyCenter.y-p.ground<.86f
        tiny.move(toyCenter.at(p.ground+.007f))
        trail.forEachIndexed{i,entity->
            val pos=p.arc.getOrNull(i);entity.enabled=pos!=null
            if(pos!=null){
                entity.move(pos.at(max(pos.y,p.ground+.025f)))
                val size=if(i==13).055f else .011f+.005f*sin(p.time*9f-i*.7f)
                entity.size(size,if(i==13).012f else size,size)
            }
        }
        burst=max(0f,burst-dt)
        glints.forEachIndexed{i,entity->
            entity.enabled=burst>0f
            if(burst>0f){
                val a=i*2.399f
                val size=.026f*sqrt(burst)
                entity.size(size,size*1.5f,size);entity.turn(i*20f,p.time*270f,45f)
                entity.move(p.dog+V(sin(a)*(.28f+.2f*(1-burst)),.81f+(1-burst)*.43f+.085f*cos(a*2),cos(a)*.24f))
            }
        }
    }
    fun close(){rig?.close();world.destroy();owned.asReversed().forEach{it.close()}}
}
