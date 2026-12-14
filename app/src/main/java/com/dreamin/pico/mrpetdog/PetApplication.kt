@file:OptIn(com.pico.spatial.core.annotation.ExperimentalSpatialApi::class)
package com.dreamin.pico.mrpetdog

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.core.ecs.*
import com.pico.spatial.core.ecs.anchor.AnchorTarget
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.dsl.DefaultStage
import com.pico.spatial.ui.foundation.dsl.launch
import com.pico.spatial.ui.foundation.dsl.registerSystem
import com.pico.spatial.ui.foundation.dsl.unregisterSystem
import com.pico.spatial.ui.foundation.gesture.TargetEntity
import com.pico.spatial.ui.foundation.gesture.detectSpatialPointerEvent
import com.pico.spatial.ui.platform.stub.SpatialLaunchActivity

class PetApplication:Application(){
    override fun onCreate(){
        super.onCreate()
        launch { DefaultStage { PetRoom() } }
    }
}
class LaunchActivity:SpatialLaunchActivity()

@Composable
private fun PetRoom(){
    val context=LocalContext.current
    val pet=remember{PetScene(context.applicationContext)}
    DisposableEffect(pet){
        PetSystem.live=pet
        registerSystem<PetSystem>()
        pet.start()
        onDispose{
            unregisterSystem<PetSystem>();PetSystem.live=null;pet.close()
        }
    }
    SpatialView(
        modifier=Modifier.fillMaxSize().pointerInput(pet,context){
            detectSpatialPointerEvent(context,TargetEntity.any()){pet.pointer(it)}
        },
        initial={space,attachments->
            space.addEntity(pet.root)
            val camera=AnchorEntity(AnchorTarget.createCameraTarget())
            camera.components[AnchorComponent::class.java]?.positionOffset=V(-.60f,-.14f,-1.35f).sdk()
            attachments.entity("play")?.let{panel->panel.size(1.76f,1.76f,1.76f);camera.addChild(panel)}
            space.addEntity(camera)
        },
        attachments={AttachmentPanel(id="play"){PlayPanel(pet)}}
    )
}

private val ink=Color(0xff25342f)
private val pine=Color(0xff19473f)
private val mint=Color(0xffd8ebd9)
private val gold=Color(0xffffb951)
private val cream=Color(0xfffff8e9)
@Composable
private fun Chip(text:String,shade:Color,fg:Color=ink,wide:Int=80,press:()->Unit){
    Box(Modifier.width(wide.dp).height(50.dp).background(shade,RoundedCornerShape(19.dp)).clickable(onClick=press),
        contentAlignment=Alignment.Center){
        Text(text,color=fg,fontSize=18.sp,fontWeight=FontWeight.Bold)
    }
}

@Composable
private fun PlayPanel(p:PetScene){
    if(p.compact){
        Chip("黑豆  +",pine,cream,126){p.press("panel")}
        return
    }
    Column(Modifier.width(400.dp).background(cream,RoundedCornerShape(30.dp)).padding(20.dp),
        verticalArrangement=Arrangement.spacedBy(12.dp)){
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
            Text("黑豆",color=pine,fontSize=32.sp,fontWeight=FontWeight.Bold)
            Text("寻回  ${p.count}",color=pine,fontSize=18.sp)
            Chip(if(p.volume)"有声" else "静音",mint,wide=74){p.press("sound")}
            Chip("收起",mint,wide=74){p.press("panel")}
        }
        Text(p.hint,color=ink,fontSize=18.sp)
        if(p.charge>0)Box(Modifier.fillMaxWidth().height(5.dp).background(mint)){
            Box(Modifier.fillMaxWidth(p.charge/100f).height(5.dp).background(gold))
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            for(t in Toy.entries)Chip(t.label,if(p.active==t)pine else mint,if(p.active==t)cream else ink,114){
                p.press(when(t){Toy.BONE->"bone";Toy.DISC->"disc";Toy.NONE->"empty"})
            }
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            Chip("摸摸",mint,wide=78){p.press("pet")}
            Chip("过来",mint,wide=78){p.press("call")}
            Chip(if(p.follow)"等我" else "跟随",mint,wide=78){p.press("wait")}
            Chip(if(p.active==Toy.NONE)"拿骨头" else "抛出",gold,wide=98){
                if(p.active==Toy.NONE)p.press("bone")else p.press("throw")
            }
        }
    }
}
