@file:OptIn(com.pico.spatial.core.annotation.ExperimentalSpatialApi::class)
package com.dreamin.pico.mrpetdog

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.*
import com.pico.spatial.core.ecs.*
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.sense.base.AnchorUpdate
import com.pico.spatial.sense.plane.PlaneTrackingManager
import com.pico.spatial.tracking.controller.*
import com.pico.spatial.tracking.hand.HandTrackingProvider
import com.pico.spatial.tracking.hmd.HMDTrackingProvider
import com.pico.spatial.ui.foundation.gesture.SpatialPointerInfo
import kotlinx.coroutines.*
import java.util.UUID
import kotlin.math.*

internal class PetScene(private val context:Context){
    val root=Entity()
    private val kennel=Kennel(context,root)
    private val hmd=HMDTrackingProvider()
    private val hands=HandTrackingProvider()
    private val pads=ControllerTrackingProvider()
    private val prefs=context.getSharedPreferences("play",Context.MODE_PRIVATE)
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val floors=mutableMapOf<UUID,Float>()
    private val walls=mutableMapOf<UUID,Fence>()
    private val furniture=mutableMapOf<UUID,Footprint>()
    private val furnitureTypes=setOf("BED","TABLE","CHAIR","CABINET","SOFA","DESK")
    private val audio=SoundPool.Builder().setMaxStreams(4).setAudioAttributes(AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()).build()
    private val clips=listOf("woof0","woof1","reward","cast","drop").map { key->
        context.assets.openFd("$key.wav").use{audio.load(it,1)}
    }
    var volume by mutableStateOf(prefs.getBoolean("sound",true))
    var compact by mutableStateOf(false)
    var count by mutableIntStateOf(prefs.getInt("success",0))
    var active by mutableStateOf(Toy.BONE)
    var hint by mutableStateOf("黑豆正在跑过来")
    var charge by mutableIntStateOf(0)
    var loaded by mutableStateOf(false)
    var failed by mutableStateOf(false)
    var follow by mutableStateOf(true)
    private var lastPat=0L
    private var lastInput=0L
    private var number=0
    private var grabbed=false
    private var blocked=false
    private var held=false
    private var lastLeft=false
    private var switchHeld=false
    private var handNearby=false
    private var logTime=0f
    private var frames=0
    private var previous=Mode.READY
    private var pinch=false
    @Volatile private var actions:ControllerActionData?=null
    private val events=object:ControllerTrackingProvider.ControllerActionListener{
        override fun onControllerAction(data:ControllerActionData){actions=data}
    }
    val game=Playground(::cue)
    private val planes=PlaneTrackingManager.subscribeAnchorUpdate { e->
        scope.launch{
            val a=e.anchor;val key=a.anchorUUID
            walls.remove(key);floors.remove(key);furniture.remove(key)
            if(e.event!=AnchorUpdate.Event.REMOVED){
                val t=a.transform
                val rot=t.rotation.toQuat()
                val v=a.vertices.map{(t.position+rot.rotateVector(it)).toV()}
                if(v.size>=3){
                    val center=v.fold(V()){s,p->s+p}*(1f/v.size)
                    if(a.semantics.name in furnitureTypes){
                        val bounds=Footprint(v.minOf{it.x},v.maxOf{it.x},v.minOf{it.z},v.maxOf{it.z})
                        if(bounds.x1-bounds.x0>.18f && bounds.z1-bounds.z0>.18f)furniture[key]=bounds
                    }
                    if(a.semantics.name=="FLOOR" && center.y.isFinite())floors[key]=center.y
                    if(a.semantics.name=="WALL"){
                        val edge=v.maxByOrNull{(it-center).flat().len()}!!-center
                        val n=V(-edge.z,0f,edge.x).unit()
                        if(edge.flat().len()>.12f)walls[key]=Fence(center,n,edge.flat().len())
                    }
                }
            }
            game.fences=walls.values.toList()
            game.furniture=furniture.values.toList()
        }
    }
    fun start(){
        root.enabled=false
        hmd.start()
        runCatching{pads.addControllerActionListener(events);pads.start()}.onFailure{Log.w(TAG,"手柄暂不可用")}
        runCatching{hands.start()}.onFailure{Log.w(TAG,"手势暂不可用")}
        runCatching{PlaneTrackingManager.start()}.onFailure{Log.w(TAG,"暂时使用追踪原点所在的地面")}
        scope.launch{
            try {
                kennel.load()
                game.completed=count
                loaded=true
            }catch(e:CancellationException){throw e}
            catch(e:Exception){failed=true;hint="没能载入黑豆，请重新打开";Log.e(TAG,"载入失败",e)}
        }
    }
    private fun cue(cue:Cue){
        val clip=when(cue){
            Cue.PET-> {kennel.celebrate(); number++%2}
            Cue.THROW->3
            Cue.LAND->4
            Cue.CATCH->4
            Cue.WIN->{kennel.celebrate();count++;prefs.edit().putInt("success",count).apply();2}
            Cue.CALL->1
        }
        if(volume){
            val pan=(game.dog-game.eye).unit().dot(game.right).coerceIn(-1f,1f)*.48f
            val gain=if(clip<2).49f else .42f
            audio.play(clips[clip],gain*(1-pan),gain*(1+pan),1,0,if(cue==Cue.CATCH)1.45f else 1f)
        }
        Log.i(TAG,"动作=$cue 玩具=${game.toy} 已寻回=$count")
    }
    fun touchDog(){
        val now=SystemClock.uptimeMillis()
        if(now-lastPat<650)return
        lastPat=now;blocked=true;game.cancelPress();game.pet()
    }
    fun choose(t:Toy){
        game.select(t);active=game.toy
    }
    fun press(command:String){
        if(!loaded)return
        lastInput=SystemClock.uptimeMillis();blocked=true
        when(command){
            "pet"->touchDog()
            "call"->game.call()
            "wait"->{if(game.stay)game.call() else if(game.rest)game.stay=true}
            "throw"->{game.toss();active=game.toy}
            "bone"->choose(Toy.BONE)
            "disc"->choose(Toy.DISC)
            "empty"->choose(Toy.NONE)
            "sound"->{volume=!volume;prefs.edit().putBoolean("sound",volume).apply()}
            "panel"->compact=!compact
        }
        Log.i(TAG,"操作=$command")
    }
    fun pointer(list:List<SpatialPointerInfo>):Boolean {
        if(!loaded)return false
        var used=false
        for(event in list){
            val id=event.targetedEntity?.id
            if(event.isDownEvent()){
                if((id==kennel.dogTarget.id||id==kennel.headTarget.id)&&game.nearby){
                    touchDog();used=true
                }else if(id==kennel.toyTarget.id){
                    game.grab();grabbed=true;used=true
                }
            }
            if(event.isUpEvent()&&grabbed){game.up();grabbed=false;used=true}
        }
        return used
    }
    private fun tracking():Boolean {
        val pose=hmd.latestData?.hmdPose ?: return false
        val pos=pose.position.toV()
        if(!pos.len().isFinite())return false
        val look=pose.rotation.rotateVector(Vector3(0f,0f,-1f)).toV()
        if(look.flat().len()>.16f)game.ahead=look.flat().unit()
        game.eye=pos
        game.ground=floors.values.filter { pos.y-it in .38f..2.45f }.maxOrNull() ?: 0f
        val ctl=pads.latestData?.right
        val data=hands.latestData
        val pin=data?.rightPinch
        val h=data?.rightAim
        val ctrlPos=ctl?.position?.toV()
        val ctrlOk=ctrlPos!=null && ctrlPos.len()>.03f && (ctrlPos-pos).len() in .08f..1.55f
        val grip=data?.right?.handJoints?.getOrNull(0)?.position?.toV()
        val handOk=grip!=null && grip.len()>.04f && (grip-pos).len() in .10f..1.39f
        val aimPose=if(handOk&&h?.isReady==true)h.aimPose else null
        val rawForward=Vector3(0f,0f,-1f)
        val dir=when{
            aimPose!=null->aimPose.rotation.rotateVector(rawForward).toV()
            ctrlOk->ctl!!.rotation.rotateVector(rawForward).toV()
            else->game.ahead
        }
        game.aim=if(dir.len().isFinite()&&dir.len()>.3f)dir.unit() else game.ahead
        val controllerHand=when{
            handOk->grip!!
            ctrlOk->ctrlPos!!
            else->null
        }
        val resting=pos+game.right*.37f+game.ahead*.67f+V(y=-.46f)
        game.hand=if(controllerHand!=null&&(game.pressing||game.mode==Mode.HELD||game.mode==Mode.RECALL))
            (controllerHand+game.aim*.13f).let{it.at(max(it.y,game.ground+.12f))}
        else resting
        val ac=actions
        val leftGrip=ac?.left?.triggerPressed==true||ac?.left?.xButtonPressed==true||ac?.right?.bButtonPressed==true
        val leftPin=data?.leftPinch
        val left=leftGrip || (leftPin?.isReady==true&&leftPin.pinchValue>(if(lastLeft).43f else .82f))
        if(left&&!lastLeft)choose(game.toy.next())
        lastLeft=left
        val shortcut=ac?.right?.aButtonPressed==true
        if(shortcut&&!switchHeld)press("throw")
        switchHeld=shortcut
        pinch=handOk&&pin!=null&&pin.pinchValue>(if(pinch).40f else .83f)
        val down=pinch||ac?.right?.triggerPressed==true||(ac?.right?.triggerValue?:0f)>(if(held).36f else .70f)
        if(down&&!held&&!blocked&&SystemClock.uptimeMillis()-lastInput>280L){
            val toDog=game.dog+V(y=.45f)+game.forward*.13f-(controllerHand?:pos)
            val nearRay=toDog.dot(game.aim)>0 && (toDog-game.aim*toDog.dot(game.aim)).len()<.31f
            if(nearRay&&game.nearby)touchDog() else game.down()
        }
        if(!down){
            if(held&&!blocked)game.up()
            blocked=false
        }
        held=down
        val atHead=game.dog+game.forward*.38f+V(y=.69f)
        val touching=handOk&&(grip!!-atHead).len()<.236f
        if(touching&&!handNearby)touchDog()
        handNearby=touching
        return true
    }
    fun frame(dt:Float){
        if(!loaded)return
        if(!tracking()&&!game.initialized){hint="正在定位地面";return}
        if(!game.initialized){game.reset();root.enabled=true;Log.i(TAG,"进入房间 身高=${game.eye.y-game.ground} 地面数=${floors.size}")}
        game.tick(dt)
        follow=!game.stay
        kennel.show(game,dt)
        val info=game.note
        if(hint!=info)hint=info
        charge=(game.charge*100).toInt()
        if(game.mode!=previous){
            previous=game.mode
            Log.i(TAG,"阶段=$previous 玩具=${game.toy} 数量=$count")
        }
        frames++;logTime+=dt
        if(logTime>5f){
            Log.i(TAG,"画面=${(frames/logTime).roundToInt()} 地面=${floors.size} 墙面=${walls.size} 高度=${game.eye.y-game.ground} 距离=${(game.eye-game.dog).flat().len()} 模式=${game.mode}")
            logTime=0f;frames=0
        }
    }
    fun close(){
        loaded=false;scope.cancel()
        planes.cancel();PlaneTrackingManager.stop();hmd.stop()
        pads.removeControllerActionListener(events);pads.stop();hands.stop()
        audio.release();kennel.close()
    }
    companion object {const val TAG="MRPet"}
}

class PetSystem:com.pico.spatial.core.ecs.System(){
    override fun update(context:SceneUpdateContext){live?.frame(context.deltaTime)}
    companion object {internal var live:PetScene?=null}
}
