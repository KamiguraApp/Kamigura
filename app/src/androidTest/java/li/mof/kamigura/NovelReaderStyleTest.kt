package li.mof.kamigura

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import li.mof.kamigura.reader.novel.NovelPageView
import li.mof.kamigura.reader.novel.NovelPosition
import li.mof.kamigura.reader.novel.NovelReaderPreferences
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class NovelReaderStyleTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun readerGeometryWinsOverImportantScopedBodyRulesInBothWritingModes() {
        lateinit var view: NovelPageView
        var position: NovelPosition? = null
        val wide = mutableStateOf(false)
        val prose = (1..160).joinToString("") { "<p id='p$it'>Original paragraph $it for scoped CSS pagination and retained prose.</p>" }
        val html = "<div><style>.book-content {padding:0!important;column-gap:0!important;column-width:40px!important;" +
            "column-count:99!important;width:2400px!important;height:80px!important;box-sizing:content-box!important;" +
            "column-fill:balance!important;font-size:8px!important;writing-mode:vertical-rl!important;direction:rtl!important;" +
            "color:white!important;background:black!important;line-height:20px!important;transform:translateX(10000px)!important;}</style>" +
            prose + "</div>"
        compose.setContent { AndroidView(factory = { NovelPageView(it).also { v -> view=v; v.onPosition={position=it} } },
            modifier = Modifier.requiredSize(if(wide.value)700.dp else 360.dp,if(wide.value)360.dp else 700.dp)) }
        for(landscape in listOf(false,true)) for(vertical in listOf(false,true)) {
            compose.runOnIdle { wide.value=landscape };compose.waitForIdle();Thread.sleep(300)
            position=null
            compose.runOnIdle { view.open(html,"http://127.0.0.1",1,null,false,vertical,
                preferences=NovelReaderPreferences(fontSize=125,lineSpacing=150)) }
            compose.waitUntil(20_000){position!=null}
            val geometry=JSONObject(js(view,"""(()=>{const b=document.querySelector('.book-content'),s=getComputedStyle(b),r=b.getBoundingClientRect();return {
                width:r.width,height:r.height,viewportWidth:innerWidth,viewportHeight:innerHeight,font:s.fontSize,top:parseFloat(s.paddingTop),bottom:parseFloat(s.paddingBottom),left:parseFloat(s.paddingLeft),right:parseFloat(s.paddingRight),gap:parseFloat(s.columnGap),cutout:window.novelCutout,
                line:getComputedStyle(b.firstElementChild).lineHeight,color:getComputedStyle(document.querySelector('p')).color,
                important:['padding','column-gap','column-width','column-count','width','height','box-sizing','column-fill','font-size','writing-mode','direction','transform'].every(p=>b.style.getPropertyPriority(p)==='important')};})()"""))
            assertEquals(geometry.getDouble("viewportWidth"),geometry.getDouble("width"),.5)
            assertEquals(geometry.getDouble("viewportHeight"),geometry.getDouble("height"),.5)
            assertEquals("20px",geometry.getString("font"))
            for(edge in listOf("left","top","right","bottom")) {
                val inset=geometry.getJSONObject("cutout").getDouble(edge)
                assertEquals(maxOf(20.0,if(inset>0)inset+8 else 0.0),geometry.getDouble(edge),.5)
            }
            assertEquals(if(vertical)geometry.getDouble("top")+geometry.getDouble("bottom") else geometry.getDouble("left")+geometry.getDouble("right"),geometry.getDouble("gap"),.5)
            assertEquals("30px",geometry.getString("line"));assertEquals("rgb(16, 16, 16)",geometry.getString("color"))
            assertTrue(geometry.toString(),geometry.getBoolean("important"));assertTrue(position!!.count>6)
            val count=position!!.count
            compose.runOnIdle { view.turn(1){fail("Premature boundary")} };compose.waitUntil(5_000){position!!.screen==1}
            val anchor=position!!.anchor
            val jumped=CountDownLatch(1)
            compose.runOnIdle{view.jumpToBookmark("id(\"p80\")"){assertNull(it);jumped.countDown()}}
            assertTrue(jumped.await(5,TimeUnit.SECONDS))
            assertEquals("true",js(view,"Array.from(document.getElementById('p80').getClientRects()).some(r=>r.right>0&&r.left<innerWidth&&r.bottom>0&&r.top<innerHeight)"))
            compose.runOnIdle { view.setTypography(150, 150) };js(view,"window.novelReader.reflow()")
            assertEquals("30px",JSONObject("{\"v\":"+js(view,"getComputedStyle(document.querySelector('.book-content').firstElementChild).lineHeight")+"}").getString("v"))
            assertTrue(anchor.isNotBlank())
            position=null
            compose.runOnIdle{view.open("<div><style>.book-content{line-height:20px!important;}</style>$prose</div>",
                "http://127.0.0.1",1,null,false,vertical,preferences=NovelReaderPreferences(fontSize=125,lineSpacing=150))}
            compose.waitUntil(20_000){position!=null}
            assertEquals("Book geometry must not add blank screens",count,position!!.count)
        }
        compose.runOnIdle{view.dispose()}
    }
    private fun js(view:NovelPageView,script:String):String {
        val done=CountDownLatch(1);var value=""
        compose.runOnIdle{view.evaluateJavascript(script){value=it;done.countDown()}}
        assertTrue(done.await(5,TimeUnit.SECONDS));return value
    }
}
