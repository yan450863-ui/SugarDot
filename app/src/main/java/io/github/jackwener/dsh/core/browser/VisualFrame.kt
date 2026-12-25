package io.github.jackwener.dsh.core.browser

import android.graphics.*
import android.webkit.WebView
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import org.json.JSONArray
import java.util.UUID

internal fun unavailable(): Nothing = throw BrowserFailure("visual_unavailable", "页面受限、已变化或无法安全定位。请重新打开，改用文字询问或请用户接管。")
internal fun publicLink(raw: String): String? {
    val u = raw.toHttpUrlOrNull() ?: return null
    if (!u.isHttps || u.port != 443 || u.username.isNotEmpty() || u.password.isNotEmpty() || u.query != null || u.fragment != null ||
        !u.host.matches(Regex("[a-z0-9.-]+\\.[a-z]{2,}")) || u.host.endsWith(".local") || u.host.endsWith(".internal") ||
        Regex("(?i)token|secret|password|checkout|login|captcha|payment|account|[a-z0-9_-]{48}").containsMatchIn(u.encodedPath)) return null
    return u.toString()
}
internal data class PageImage(val owner:String, val page:String, val url:String, val time:Long)
internal object PageImages {
    private val images = LinkedHashMap<String,PageImage>()
    @Synchronized fun issue(image:PageImage):String {
        while (images.size >= 96) images.remove(images.keys.first())
        return ("img_" + UUID.randomUUID().toString().replace("-", "")).also { images[it] = image }
    }
    @Synchronized fun resolve(id:String, owner:String, now:Long = System.currentTimeMillis()) = images[id]?.takeIf {
        owner.isNotBlank() && it.owner == owner && now-it.time in 0L until 1_800_000L
    }
    @Synchronized fun clear(owner:String) { images.entries.removeAll { it.value.owner == owner } }
}
internal data class VisualFrame(val page:String, val sequence:Long, val web:WebView, val data:JSONObject) {
    val targets get() = data.getJSONArray("targets")
    fun identity(i:Int) = targets.getJSONObject(i).getString("identity")
    fun matches(other:VisualFrame) = web === other.web && sequence == other.sequence && page == other.page &&
        data.getString("doc") == other.data.getString("doc") && targets.length() == other.targets.length() &&
        (0 until targets.length()).all { identity(it) == other.identity(it) }
    fun images(owner:String):String {
        val rows = data.getJSONArray("images")
        val result = JSONArray()
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            val url = publicLink(row.remove("url")?.toString().orEmpty()) ?: continue
            val id = PageImages.issue(PageImage(owner,page,url,System.currentTimeMillis()))
            result.put(row.put("imageRef",id))
        }
        return JSONObject().put("images",result).put("status","Page versions only, titles unverified, display only, unknown license. No fallback.").toString()
    }
    fun draw(crop:Boolean):Bitmap {
        val width=web.width; val height=web.height
        if (width<=0 || height<=0 || width.toLong()*height>6_000_000) unavailable()
        val sx=width/data.getDouble("w"); val sy=height/data.getDouble("h")
        if (!sx.isFinite() || !sy.isFinite() || sx<=0 || sy<=0 || kotlin.math.abs(sx/sy-1)>0.08) unavailable()
        fun rect(a:JSONArray) = RectF((sx*a.getDouble(0)).toFloat(), (sy*a.getDouble(1)).toFloat(),(sx*a.getDouble(2)).toFloat(),(sy*a.getDouble(3)).toFloat())
        val boxes=(0 until targets.length()).map { rect(targets.getJSONObject(it).getJSONArray("rect")) }
        val pad=width/24f
        val region=Rect(0,0,width,height)
        if (crop && boxes.isNotEmpty()) {
            val union=RectF(boxes.first()); boxes.forEach { union.union(it) }; union.inset(-pad,-pad); union.roundOut(region)
            if (!region.intersect(0,0,width,height)) unavailable()
        }
        val raw=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
        try {
            val canvas=Canvas(raw); canvas.translate(-web.scrollX.toFloat(),-web.scrollY.toFloat()); web.draw(canvas)
            val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply { color=Color.BLACK }
            val masks=data.getJSONArray("masks")
            val safe=Canvas(raw)
            for (i in 0 until masks.length()) safe.drawRect(rect(masks.getJSONArray(i)).apply { inset(-6f,-6f) },paint)
            val out=Bitmap.createBitmap(region.width(),region.height(),Bitmap.Config.ARGB_8888)
            val c=Canvas(out); c.drawBitmap(raw,-region.left.toFloat(),-region.top.toFloat(),null)
            c.translate(-region.left.toFloat(),-region.top.toFloat())
            boxes.forEachIndexed { i,r ->
                paint.color=Color.rgb(10,88,200); paint.style=Paint.Style.STROKE; paint.strokeWidth=pad/10; c.drawRect(r,paint)
                val y=if(r.top>=pad) r.top-pad/2 else r.bottom+pad/2
                val x=r.centerX().coerceIn(pad/2,width-pad/2)
                paint.style=Paint.Style.FILL; c.drawCircle(x,y,pad*.48f,paint)
                paint.color=Color.WHITE; paint.textSize=pad*.72f; paint.textAlign=Paint.Align.CENTER;c.drawText(('A'+i).toString(),x,y+pad*.25f,paint)
            }
            return out
        } finally { raw.recycle() }
    }
}
internal fun visualScript(labels:List<String>, images:Boolean) = """(()=>{
 const v=visualViewport, w=v.width,h=v.height,x=v.offsetLeft,y=v.offsetTop;
 const reject=()=>JSON.stringify({blocked:true});
 if(document.readyState!=='complete'||!w||!h||document.querySelector('iframe,object,embed,video,canvas,input[type=password],input[autocomplete^=cc-],[autocomplete=one-time-code],[class*=captcha i],[id*=captcha i]')||/支付|验证码|银行卡|密码|captcha|password|checkout|one.time code|credit card|[\w.-]+@[\w.-]+\.[a-z]+|\d{8,}/i.test(document.body.innerText))return reject();
 const rect=e=>{const r=e.getBoundingClientRect();return [r.left-x,r.top-y,r.right-x,r.bottom-y]};
 const text=e=>(e?.innerText||'').trim().replace(/\s+/g,' ');
 const targets=[];
 for(const label of ${JSONArray(labels)}){
   const hits=Array.from(document.querySelectorAll('a[href],button')).filter(e=>{const r=rect(e);return text(e)===label&&e.getClientRects().length&&r[0]>=0&&r[1]>=0&&r[2]<=w&&r[3]<=h&&e.contains(document.elementFromPoint(x+(r[0]+r[2])/2,y+(r[1]+r[3])/2))});
   if(hits.length!==1)return reject();const e=hits[0],r=rect(e);
   if(r[0]<0||r[1]<0||r[2]>w||r[3]>h||r[2]<=r[0]||r[3]<=r[1]||!e.contains(document.elementFromPoint(x+(r[0]+r[2])/2,y+(r[1]+r[3])/2)))return reject();
   targets.push({identity:JSON.stringify([label,e.href||'',e.title,e.getAttribute('aria-label'),text(e.closest('section,article,main')?.querySelector('h1,h2,h3')).slice(0,120)]),rect:r});
 }
 const masks=Array.from(document.querySelectorAll('input,textarea,select,[contenteditable],[data-private],[data-sensitive]'),rect);
 if(masks.length>100)return reject();
 const images=$images?Array.from(document.images).filter(i=>i.complete&&i.naturalWidth>=120&&i.naturalHeight>=80&&i.currentSrc.startsWith('https:')).slice(0,16).map(i=>({url:i.currentSrc,width:i.naturalWidth,height:i.naturalHeight,alt:i.alt.slice(0,100),heading:text(i.closest('figure,section,article')?.querySelector('figcaption,h2,h3')).slice(0,100),responsive:!!i.srcset,lazy:i.loading==='lazy',possibleThumbnail:i.naturalWidth<640})):[];
 return JSON.stringify({w,h,x,y,scrollX,scrollY,scale:v.scale,doc:String(performance.timeOrigin),targets,masks,images});
})()"""
