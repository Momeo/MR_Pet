package com.dreamin.pico.mrpetdog

import kotlin.math.*

/** 以米为单位，Y 轴向上。与渲染解耦，回放和手柄输入共用同一份模拟。 */
internal data class V(val x:Float=0f,val y:Float=0f,val z:Float=0f) {
    operator fun plus(p:V) = V(x+p.x,y+p.y,z+p.z)
    operator fun minus(p:V) = V(x-p.x,y-p.y,z-p.z)
    operator fun times(s:Float) = V(x*s,y*s,z*s)
    fun dot(p:V) = x*p.x+y*p.y+z*p.z
    fun len() = sqrt(dot(this))
    fun unit() = this*(1f/max(.0001f,len()))
    fun flat() = V(x,0f,z)
    fun at(h:Float) = V(x,h,z)
    fun blend(v:V,t:Float)=this+(v-this)*t.coerceIn(0f,1f)
}

internal enum class Toy(val label:String,val g:Float,val launch:Float) {
    BONE("骨头",9.8f,6f), DISC("飞盘",3f,8.5f), NONE("空手",0f,0f);
    fun next()=entries[(ordinal+1)%entries.size]
}
internal enum class Mode { READY, RECALL, HELD, FLIGHT, SEEK, RETURN, GIFT }
internal enum class Cue { PET, THROW, LAND, WIN, CATCH, CALL }
private const val PI2 = 6.2831853f
private fun ease(t:Float)=t*t*(3-2*t)
private fun wrap(rad:Float)=atan2(sin(rad),cos(rad))
internal data class Fence(val p:V,val normal:V,val radius:Float)
/** 家具的水平投影。沿投掷方向裁切，避免把落点放到床下或柜子里。 */
internal data class Footprint(val x0:Float,val x1:Float,val z0:Float,val z1:Float){
    fun entry(o:V,d:V,r:Float):Float {
        var first=0f
        var last=1f
        fun clip(x:Float,v:Float,lo:Float,hi:Float):Boolean {
            if(abs(v)<.00001f)return x in (lo-r)..(hi+r)
            val a=(lo-r-x)/v
            val b=(hi+r-x)/v
            first=max(first,min(a,b));last=min(last,max(a,b))
            return first<=last
        }
        // 坐在床边时允许离开家具区域。
        if(!clip(o.x,d.x,x0,x1)||!clip(o.z,d.z,z0,z1)||first==0f)return 1f
        return first
    }
    fun corners(r:Float)=listOf(V(x0-r,0f,z0-r),V(x0-r,0f,z1+r),V(x1+r,0f,z0-r),V(x1+r,0f,z1+r))
}

/** 狗跟随玩家的水平位姿。拾取和放下各留半步距离，让嘴和玩具接触。 */
internal class Playground(private val sound:(Cue)->Unit) {
    var eye=V(0f,1.62f,0f)
    var ahead=V(0f,0f,-1f)
    val right get()=V(-ahead.z,0f,ahead.x)
    var ground=0f
    var fences=listOf<Fence>()
    var furniture=listOf<Footprint>()
    var hand=V(.32f,1.02f,-.56f)
    var aim=V(0f,0f,-1f)
    var dog=V()
    var heading=0f
    val forward get()=V(sin(heading),0f,cos(heading))
    var speed=0f
    var turnRate=0f
    var lowering=false
    var time=0f
    var petting=0f
    var duck=0f
    var happiness=0f
    var completed=0
    var mode=Mode.READY
    var toy=Toy.BONE
    var item=V()
    var spin=0f
    var charge=0f
    var pressing=false
    var arc=emptyList<V>()
    var initialized=false
    var stay=false
    private var stateTime=0f
    private var start=V()
    private var flightEnd=V()
    private var airTime=0f
    private var hop=0f
    private var velocity=V()
    private var moving=false
    private var catchTime=0f
    private var releasePending=false
    private var calling=0f
    private var visit=0f
    private var pendingPet=false
    val nearby get()=(dog-eye).flat().len()<2.5f
    val rest get()=mode==Mode.READY || mode==Mode.GIFT
    val floorY get()=ground+if(toy==Toy.DISC).022f else .043f
    val carrying get()=mode==Mode.RETURN
    val happy get()=max(happiness,petting).coerceIn(0f,1f)
    private val companion get()=limit(eye.flat()+ahead*(if(calling>0f)1.16f else 1.76f)+right*(if(calling>0f)0f else .15f),.52f).at(ground)
    // 从下颌的静止姿态推算接物位置，拾取和交还时逐渐回到玩具高度。
    val mouth get()=dog+forward*(.52f+.096f*duck)+V(y=.578f-.518f*duck)
    val note:String get()=when {
        charge>0f && pressing && mode!=Mode.HELD && mode!=Mode.RECALL -> "召回玩具  "+(charge*100).toInt()+"%"
        mode==Mode.RECALL -> "玩具飞回来啦"
        mode==Mode.HELD -> "瞄准落点，松开投出"
        mode==Mode.FLIGHT -> "黑豆，去捡！"
        mode==Mode.SEEK -> "追上啦，再近一点"
        mode==Mode.RETURN -> "叼回来啦"
        petting>0f -> "汪！再摸摸我吧"
        calling>0f -> "黑豆，来这儿"
        mode==Mode.GIFT && stateTime<3f -> "接得漂亮！"
        stay -> "在这里等你，点「过来」继续跟随"
        toy==Toy.NONE -> "指向黑豆，捏合或扣扳机抚摸"
        else -> "扳机或捏合 3 秒，松开投出"
    }
    fun reset(){
        dog=companion
        heading=atan2(eye.x-dog.x,eye.z-dog.z)
        speed=0f; moving=false; duck=0f; charge=0f; pressing=false; lowering=false;turnRate=0f
        pendingPet=false; releasePending=false; petting=0f; calling=0f
        transition(Mode.READY);item=hand;initialized=true
    }
    private fun transition(m:Mode){mode=m; stateTime=0f; catchTime=0f; arc=emptyList()}
    fun select(t:Toy){
        if(t==toy)return
        toy=t;pressing=false;releasePending=false;charge=0f;spin=0f;item=hand
        transition(Mode.READY)
    }
    fun call(){
        pressing=false;releasePending=false;charge=0f
        stay=false
        if(!carrying)transition(Mode.READY)
        calling=4f;visit=0f;petting=0f;happiness=.65f
        sound(Cue.CALL)
    }
    fun pet(){
        if(petting>3.55f)return
        if(!nearby){call();pendingPet=true;return}
        pendingPet=false;petting=4f;visit=6.5f;happiness=3f
        sound(Cue.PET)
    }
    fun down(){
        if(pressing || toy==Toy.NONE)return
        pressing=true;charge=0f;releasePending=false
    }
    fun up(){
        if(!pressing)return
        pressing=false;charge=0f
        when(mode){Mode.HELD->launch();Mode.RECALL->releasePending=true;else->Unit}
    }
    fun toss(){
        if(toy==Toy.NONE)select(Toy.BONE)
        if(mode==Mode.RECALL){releasePending=true;return}
        pressing=false;charge=0f
        if(mode==Mode.HELD)launch() else {recall();releasePending=true}
    }
    fun grab(){
        if(toy==Toy.NONE)return
        pressing=true;releasePending=false;charge=1f
        recall()
    }
    fun cancelPress(){
        pressing=false;charge=0f;releasePending=false
        if(mode==Mode.RECALL||mode==Mode.HELD)transition(Mode.READY)
    }
    private fun recall(){
        start=item;petting=0f;visit=0f;pendingPet=false;calling=0f
        stay=false
        transition(Mode.RECALL)
    }
    private fun limit(target:V, margin:Float):V {
        val delta=(target-eye).flat()
        var scale=min(1f,3.75f/max(delta.len(),.01f))
        for(w in fences){
            var n=w.normal
            if((eye-w.p).dot(n)<0f)n=n*(-1f)
            val along=delta.dot(n)
            if(along>=-.001f)continue
            val d=(eye-w.p).dot(n)
            if(d<.1f)continue
            val hit=eye+delta*(d/-along)
            if((hit-w.p).flat().len()>w.radius+.10f)continue
            scale=min(scale,max(.1f,d-margin)/-along)
        }
        for(f in furniture)scale=min(scale,f.entry(eye,delta,min(margin,.34f)))
        return (eye+delta*scale).at(target.y)
    }
    private fun waypoint(goal:V):V {
        val from=dog.flat()
        val to=goal.flat()
        val obstacle=furniture.firstOrNull{it.entry(from,to-from,.19f)<1f}?:return goal
        val turns=obstacle.corners(.25f)
        fun clear(a:V,b:V)=furniture.all{it.entry(a,b-a,.19f)>=1f}
        var route=Float.MAX_VALUE
        var next:V?=null
        for(a in turns){
            if(!clear(from,a))continue
            for(b in turns){
                val cost=(from-a).len()+(a-b).len()+(b-to).len()
                if(cost<route && clear(a,b)&&clear(b,to)){next=a;route=cost}
            }
        }
        return next?.at(ground)?:goal
    }
    private fun plan(){
        val dir=aim.flat().let {if(it.len()<.12f)ahead else it.unit()}
        val launchY=if(toy==Toy.DISC) .42f else 1.65f
        val vy=(launchY+aim.y*2.4f).coerceIn(-1.5f,2.4f)
        val y=(hand.y-floorY).coerceAtLeast(.1f)
        val t=(vy+sqrt(vy*vy+2*toy.g*y))/toy.g
        val range=((t*toy.launch)*(.82f+aim.y*.45f)).coerceIn(1.35f,if(toy==Toy.DISC)3.6f else 2.55f)
        var end=limit(hand+dir*range,.45f).at(floorY)
        // 快投优先找前方的空地。手动瞄准则始终遵循抛物线预览。
        if(releasePending && (end-eye).flat().len()<1.8f){
            var best=(end-eye).flat().len()
            for(i in listOf(1,-1,2,-2,3,-3)){
                val angle=i*.30f
                val side=V(-dir.z,0f,dir.x)
                val p=limit(hand+(dir*cos(angle)+side*sin(angle))*range,.45f).at(floorY)
                val score=(p-eye).flat().len()-abs(angle)*.95f
                if(score>best){end=p;best=score}
            }
        }
        start=hand;flightEnd=end;airTime=t
        velocity=(end-hand)*(1/t)+V(y=.5f*toy.g*t)
        arc=(1..14).map {ballistic(it*t/14)}
    }
    private fun ballistic(t:Float)=start+velocity*t+V(y=-.5f*toy.g*t*t)
    private fun launch(){
        plan();spin=0f;hop=0f;transition(Mode.FLIGHT);sound(Cue.THROW)
        pressing=false;releasePending=false;charge=0f;visit=0f;petting=0f
    }
    fun tick(elapsed:Float){
        if(!initialized)reset()
        var remaining=elapsed.coerceIn(0f,.12f)
        while(remaining>1e-6f){val dt=min(remaining,1f/60f);step(dt);remaining-=dt}
    }
    private fun step(dt:Float){
        time+=dt;stateTime+=dt
        petting=max(0f,petting-dt);visit=max(0f,visit-dt);calling=max(0f,calling-dt);happiness=max(0f,happiness-dt)
        if(pendingPet&&nearby)pet()
        if(pressing && mode!=Mode.RECALL && mode!=Mode.HELD){
            charge=min(1f,charge+dt/3f)
            if(charge>=.99999f)recall()
        }
        when(mode){
            Mode.READY -> {item=hand;spin=0f}
            Mode.RECALL -> {
                val t=min(stateTime/.70f,1f)
                item=start.blend(hand,ease(t))+V(y=.27f*sin(t*PI.toFloat()))
                spin=PI2*t
                if(t>=1f){transition(Mode.HELD);if(releasePending)launch()}
            }
            Mode.HELD -> { item=hand;spin=0f;plan() }
            Mode.FLIGHT -> {
                item=ballistic(min(stateTime,airTime))
                spin+=dt*if(toy==Toy.DISC)12f else 6f
                if(stateTime>=airTime){
                    item=flightEnd;hop=if(toy==Toy.BONE)1.05f else .39f;transition(Mode.SEEK);sound(Cue.LAND)
                }
            }
            Mode.SEEK -> {
                hop-=dt*9.81f
                item=item.at(max(floorY,item.y+hop*dt))
                if(item.y<=floorY)hop=0f
                spin=spin*(1-6f*dt)
            }
            Mode.RETURN -> {item=mouth;spin=0f}
            Mode.GIFT -> {
                hop-=dt*9.81f
                item=item.at(max(floorY,item.y+hop*dt))
                if(stateTime>4f)transition(Mode.READY)
            }
        }
        if((dog-eye).flat().len()>9f){reset();return}
        val chase=mode==Mode.SEEK||mode==Mode.FLIGHT
        val home=limit(eye.flat()+ahead*1.32f,.47f).at(ground)
        val prey=(flightEnd-dog).flat()
        val goal=when{
            chase->flightEnd-prey.unit()*.616f
            carrying->home
            stay->dog
            visit>0f && nearby->dog
            else->companion
        }
        val delta=(waypoint(goal)-dog).flat()
        val dist=(goal-dog).flat().len()
        if(!moving&&dist>(if(chase||carrying).055f else .32f))moving=true
        if(moving&&dist<.048f)moving=false
        val look=when{
            chase&&prey.len()<.75f->prey
            stay&&rest->forward
            moving&&dist>.05f->delta
            else->(eye-dog).flat()
        }
        val angle=if(look.len()>.001f)wrap(atan2(look.x,look.z)-heading)else 0f
        val turn=angle.coerceIn(-dt*5.6f,dt*5.6f)
        heading=wrap(heading+turn)
        val mayMove=moving && petting==0f && (!chase || prey.len()>.62f)
        val pace=if(dist>2.5f || chase || carrying)3.4f else 1.3f
        val desired=if(mayMove)min(pace,sqrt(dist*10f))*max(0f,cos(angle)) else 0f
        speed+=(desired-speed).coerceIn(-dt*9f,dt*6f)
        if(mayMove)dog=dog+delta.unit()*min(delta.len(),speed*dt)
        dog=dog.at(ground)
        turnRate=turn/dt
        // 拾取范围须覆盖嘴到地面投影的距离和停步容差。
        val picking=mode==Mode.SEEK&&prey.len()<.685f&&abs(angle)<.34f
        val placing=carrying&&dist<.115f&&abs(angle)<.42f&&stateTime>.35f
        lowering=picking||placing
        duck=(duck+(if(lowering)dt else -dt)/.26f).coerceIn(0f,1f)
        if(picking||placing){
            catchTime+=dt
            if(picking && catchTime>.34f){
                transition(Mode.RETURN);item=mouth;happiness=1f;sound(Cue.CATCH)
            }else if(placing&&catchTime>.34f){
                transition(Mode.GIFT);item=mouth.at(max(mouth.y,floorY+.064f));hop=.56f
                completed++;happiness=3f;visit=3f;sound(Cue.WIN)
            }
        }else catchTime=0f
        if(mode==Mode.RETURN)item=mouth
    }
}
