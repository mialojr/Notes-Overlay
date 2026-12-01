
package com.pixel.notes

import android.app.*
import android.media.projection.MediaProjectionManager
import android.media.projection.MediaProjection
import android.media.ImageReader
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.content.*
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.view.*
import android.widget.*
import org.json.*
import java.io.File
import java.util.UUID
import kotlin.math.*

private val GUIDE_TEXT = """Ajoute du texte, des dessins et des images par-dessus tes applications.

COMMANDES RAPIDES
⌃  Réduire le panneau.
•  Appui simple : rouvrir le panneau.
•  Appui long : afficher ou masquer les notes.

DEUX MODES
Focus notes : créer, modifier et déplacer les éléments.
Focus écran : utiliser normalement ton téléphone.

MODIFIER UN ÉLÉMENT
⚙  Paramètres
⟳  Rotation
×  Suppression
Poignées : redimensionnement

Tu peux aussi dessiner directement sur l’écran ou capturer une partie de celui-ci pour la conserver en superposition."""

class MainActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if(intent.getBooleanExtra("capture",false)){
            startActivityForResult((getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager).createScreenCaptureIntent(),3)
        } else if(intent.getBooleanExtra("pick",false)){
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                type="image/*"
                addCategory(Intent.CATEGORY_OPENABLE)
            },2)
        } else if(!getSharedPreferences("notes",0).getBoolean("welcome_seen",false)){
            showWelcome()
        } else requestOverlayOrLaunch()
    }

    private fun requestOverlayOrLaunch(){
        if(!Settings.canDrawOverlays(this)){
            startActivityForResult(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:$packageName")),1)
        } else launch()
    }

    private fun showWelcome(){
        val needsPermission=!Settings.canDrawOverlays(this)
        val context=ContextThemeWrapper(this,android.R.style.Theme_Material)
        val padding=(22*resources.displayMetrics.density).toInt()
        val content=TextView(context).apply{
            textSize=15f
            setPadding(padding,padding/2,padding,padding)
            text=GUIDE_TEXT + if(needsPermission) "\n\nAUTORISATION NÉCESSAIRE\nPour afficher tes notes par-dessus les autres applications, Notes Overlay a besoin de l’autorisation de superposition à l’écran. Active cette autorisation dans les paramètres Android qui vont s’ouvrir." else ""
        }
        AlertDialog.Builder(context)
            .setTitle("Bienvenue dans Notes Overlay")
            .setView(ScrollView(context).apply{addView(content)})
            .setCancelable(false)
            .setPositiveButton(if(needsPermission) "Autoriser et commencer" else "C’est parti !"){_,_->
                requestOverlayOrLaunch()
            }.show()
    }

    private fun launch(){
        getSharedPreferences("notes",0).edit().putBoolean("welcome_seen",true).apply()
        startService(Intent(this,NotesService::class.java))
        finish()
    }

    override fun onActivityResult(r:Int,c:Int,d:Intent?){
        super.onActivityResult(r,c,d)
        if(r==3){
            if(c==RESULT_OK && d!=null)
                startForegroundService(Intent(this,CaptureService::class.java).putExtra("grant",d).putExtra("result",c))
            else
                startService(Intent(this,NotesService::class.java).putExtra("captureDone",true))
            finish()
        } else if(r==1 && Settings.canDrawOverlays(this)) launch()
        else if(r==2 && c==RESULT_OK && d?.data!=null){
            try {
                val f=File(filesDir,UUID.randomUUID().toString()+".img")
                contentResolver.openInputStream(d.data!!)?.use { input ->
                    f.outputStream().use { input.copyTo(it) }
                }
                startService(Intent(this,NotesService::class.java).putExtra("image",f.name))
            } catch(e:Exception){
                Toast.makeText(this,"Import impossible",Toast.LENGTH_SHORT).show()
            }
            finish()
        } else finish()
    }
}

class NotesService: Service(){
    private lateinit var wm:WindowManager
    private lateinit var board:Board
    private lateinit var panel:LinearLayout
    private lateinit var pp:WindowManager.LayoutParams
    private lateinit var bp:WindowManager.LayoutParams

    private val items=mutableListOf<JSONObject>()
    private val undo=mutableListOf<String>()
    private val redo=mutableListOf<String>()
    private var selected=-1
    private var tool="pen"
    private var ink=Color.RED
    private var thickness=5f
    private var opacity=255
    private var through=false
    private val shade=25
    private var hiddenBoard=false
    private var capturing=false
    private lateinit var eye:EyeView
    private var eyeAnimation:android.animation.ValueAnimator?=null
    private inner class EyeView:View(this@NotesService){
        var openness=1f
        private val logo=android.util.Base64.decode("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",android.util.Base64.DEFAULT).let{BitmapFactory.decodeByteArray(it,0,it.size)}
        private val bitmapPaint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val slash=Paint(Paint.ANTI_ALIAS_FLAG).apply{color=Color.WHITE;style=Paint.Style.STROKE;strokeCap=Paint.Cap.ROUND}
        private val cut=Paint(Paint.ANTI_ALIAS_FLAG).apply{style=Paint.Style.STROKE;strokeCap=Paint.Cap.ROUND;xfermode=PorterDuffXfermode(PorterDuff.Mode.CLEAR)}
        override fun onDraw(c:Canvas){
            val x=width/2f;val y=height/2f;val half=dp(8).toFloat()
            val scale=2*half/max(logo.width,logo.height)
            val w=logo.width*scale/2;val h=logo.height*scale/2
            val layer=c.saveLayer(0f,0f,width.toFloat(),height.toFloat(),null)
            c.drawBitmap(logo,null,RectF(x-w,y-h,x+w,y+h),bitmapPaint)
            val progress=(1f-openness).coerceIn(0f,1f)
            if(progress>0f){
                val d=half*1.03f;val sx=x-d;val sy=y-d
                val ex=sx+2*d*progress;val ey=sy+2*d*progress
                slash.strokeWidth=dp(1).toFloat();cut.strokeWidth=slash.strokeWidth*2.7f
                c.drawLine(sx,sy,ex,ey,cut)
                c.drawLine(sx,sy,ex,ey,slash)
            }
            c.restoreToCount(layer)
        }
    }
    private fun resetEye(){eyeAnimation?.cancel();if(::eye.isInitialized){eye.openness=if(hiddenBoard)0f else 1f;eye.invalidate()}}
    private fun previewEye(){resetEye();eyeAnimation=android.animation.ValueAnimator.ofFloat(eye.openness,if(hiddenBoard)1f else 0f).apply{duration=500;interpolator=android.view.animation.LinearInterpolator();addUpdateListener{eye.openness=it.animatedValue as Float;eye.invalidate()};start()}}
    private var touchDot:View?=null
    private var session=""
    private var dialog:AlertDialog?=null

    private val images=mutableMapOf<String,Bitmap>()
    private val prefs by lazy {getSharedPreferences("notes",0)}

    private fun dp(n:Int)=(n*resources.displayMetrics.density).roundToInt()
    private fun bg(c:Int)=GradientDrawable().apply{
        setColor(c)
        cornerRadius=dp(6).toFloat()
    }

    private fun snapshot()=JSONArray(items).toString()

    private fun checkpoint(){
        undo.add(snapshot())
        if(undo.size>50)undo.removeAt(0)
        redo.clear()
    }

    private fun restore(s:String){
        items.clear()
        val a=JSONArray(s)
        for(i in 0 until a.length())items.add(a.getJSONObject(i))
        selected=-1
        board.invalidate()
    }

    private fun refresh(){board.invalidate()}

    private fun obj(k:String,x:Float,y:Float,w:Float,h:Float)=JSONObject()
        .put("kind",k)
        .put("originalW",w.toDouble())
        .put("originalH",h.toDouble())
        .put("x",x.toDouble())
        .put("y",y.toDouble())
        .put("w",w.toDouble())
        .put("h",h.toDouble())
        .put("alpha",255)
        .put("angle",0)
        .put("locked",false)
        .put("hidden",false)
        .put("marks",JSONArray())

    private fun JSONObject.f(k:String,d:Float=0f)=optDouble(k,d.toDouble()).toFloat()
    private fun current()=items.getOrNull(selected)

    override fun onBind(i:Intent?):IBinder?=null

    override fun onStartCommand(i:Intent?,f:Int,id:Int):Int{
        if(i?.getBooleanExtra("captureDone",false)==true){
            capturing=false
            panel.visibility=View.VISIBLE
            applyFocus()
        }

        i?.getStringExtra("image")?.let{ name ->
            checkpoint()
            val b=bitmap(name)
            val capture=i?.getBooleanExtra("captureDone",false)==true
            val w=if(capture) i!!.getIntExtra("cropW",b?.width?:1).toFloat() else dp(180).toFloat()
            val h=if(capture) i!!.getIntExtra("cropH",b?.height?:1).toFloat() else if(b!=null)w*b.height/b.width else w
            items.add(
                obj("image",if(capture)i!!.getIntExtra("cropX",0).toFloat() else dp(30).toFloat(),if(capture)i!!.getIntExtra("cropY",0).toFloat() else dp(100).toFloat(),w,h)
                    .put("file",name)
                    .put("frame",if(i?.getBooleanExtra("captureDone",false)==true)"none" else "polaroid")
                    .put("text","")
            )
            selected=items.lastIndex
            tool="move"
            refresh()
        }
        return START_NOT_STICKY
    }

    override fun onCreate(){
        super.onCreate()
        wm=getSystemService(WINDOW_SERVICE) as WindowManager
        board=Board()
        bp=WindowManager.LayoutParams(
            -1,-1,2038,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply{
            gravity=Gravity.TOP or Gravity.LEFT
        }
        wm.addView(board,bp)
        createPanel()
        board.post { addWelcomeGift() }
    }

    private fun addWelcomeGift(){
        if(prefs.getBoolean("personal_gift_shown",false))return
        if(board.width<=0 || board.height<=0)return
        val size=dp(64).coerceAtLeast(1)
        val gap=dp(12)
        val width=2*size+gap
        val left=(board.width-width)/2f
        val top=(board.height-size)/2f
        try{
            val b=Bitmap.createBitmap(width,size,Bitmap.Config.ARGB_8888)
            val c=Canvas(b)
            val p=Paint(Paint.ANTI_ALIAS_FLAG).apply{
                textSize=size*0.78f
                textAlign=Paint.Align.CENTER
                color=Color.BLACK
            }
            val baseline=size/2f-(p.ascent()+p.descent())/2f
            c.drawText("🍀",size/2f,baseline,p)
            c.drawText("🖤",size+gap+size/2f,baseline,p)
            val name="welcome_gift.png"
            File(filesDir,name).outputStream().use{b.compress(Bitmap.CompressFormat.PNG,100,it)}
            images[name]=b
            items.add(obj("image",left,top,width.toFloat(),size.toFloat())
                .put("file",name).put("frame","none").put("text","").put("giftTransparent",true))
            prefs.edit().putBoolean("personal_gift_shown",true).apply()
            selected=-1
            refresh()
        }catch(e:Exception){android.util.Log.e("NotesOverlay","Welcome gift",e)}
    }

    private fun showGuide(firstLaunch:Boolean=false){
        dialog?.dismiss()
        val context=ContextThemeWrapper(this,android.R.style.Theme_Material)
        val content=TextView(context).apply{
            textSize=15f
            setPadding(dp(22),dp(12),dp(22),dp(16))
            text=GUIDE_TEXT
        }
        val scroll=ScrollView(context).apply{addView(content)}
        dialog=AlertDialog.Builder(context)
            .setTitle(if(firstLaunch)"Bienvenue dans Notes Overlay" else "Mode d’emploi")
            .setView(scroll)
            .setCancelable(!firstLaunch)
            .setPositiveButton(if(firstLaunch)"C’est parti !" else "Fermer"){_,_->
                if(firstLaunch)prefs.edit().putBoolean("welcome_seen",true).apply()
            }.create()
        dialog?.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dialog?.show()
    }

    private fun bitmap(name:String):Bitmap?{
        images[name]?.let{return it}
        return try{
            val f=File(filesDir,name)
            val o=BitmapFactory.Options().apply{inJustDecodeBounds=true}
            BitmapFactory.decodeFile(f.path,o)
            var sample=1
            // Preserve source pixels for exact-size captures.
            val b=BitmapFactory.decodeFile(f.path,BitmapFactory.Options().apply{inSampleSize=sample})
            if(b!=null)images[name]=b
            b
        }catch(e:Exception){null}
    }

    private fun show(
        title:String,
        view:View?=null,
        choices:Array<String>?=null,
        choose:((Int)->Unit)?=null,
        ok:(()->Unit)?=null
    ){
        dialog?.dismiss()
        val b=AlertDialog.Builder(ContextThemeWrapper(this,android.R.style.Theme_Material)).setTitle(title)
        if(view!=null)b.setView(view)
        if(choices!=null)b.setItems(choices){_,i->choose?.invoke(i)}
        else b.setPositiveButton("OK"){_,_->ok?.invoke()}
        b.setNegativeButton("Annuler",null)
        dialog=b.create()
        dialog?.window?.setType(2038)
        dialog?.show()
    }

    private fun text(title:String,initial:String,done:(String)->Unit){
        val e=EditText(ContextThemeWrapper(this,android.R.style.Theme_Material)).apply{setText(initial)}
        show(title,e,ok={done(e.text.toString())})
    }

    private fun rich(o:JSONObject):android.text.SpannableStringBuilder {
        val t=android.text.SpannableStringBuilder(o.optString("text"))
        val a=o.optJSONArray("styles")?:JSONArray()
        for(i in 0 until a.length()){
            val r=a.optJSONObject(i)?:continue
            val start=r.optInt("s").coerceIn(0,t.length)
            val end=r.optInt("e").coerceIn(start,t.length)
            if(start==end)continue
            val span:Any=when(r.optString("k")){
                "bold"->android.text.style.StyleSpan(Typeface.BOLD)
                "italic"->android.text.style.StyleSpan(Typeface.ITALIC)
                "underline"->android.text.style.UnderlineSpan()
                "strike"->android.text.style.StrikethroughSpan()
                "color"->android.text.style.ForegroundColorSpan(r.optInt("v",Color.BLACK))
                "size"->android.text.style.AbsoluteSizeSpan(r.optInt("v",13).coerceIn(1,200),true)
                else->continue
            }
            t.setSpan(span,start,end,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return t
    }

    private fun editRich(o:JSONObject,done:()->Unit={}){
        val root=LinearLayout(this).apply{orientation=1;setPadding(dp(12),dp(8),dp(12),dp(8))}
        val e=EditText(this).apply{setTextColor(o.optInt("textColor",Color.BLACK));setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP,13f);setText(rich(o));setBackgroundColor(0xFFDDDDDD.toInt());minLines=3}
        val bar=LinearLayout(this)
        root.addView(bar)
        fun applyStyle(k:String,v:Int=0){
            val t=e.text
            val a=min(e.selectionStart,e.selectionEnd).coerceIn(0,t.length)
            val b=max(e.selectionStart,e.selectionEnd).coerceIn(a,t.length)
            fun matches(x:Any)=when(k){
                "bold"->x is android.text.style.StyleSpan && x.style==Typeface.BOLD
                "italic"->x is android.text.style.StyleSpan && x.style==Typeface.ITALIC
                "underline"->x is android.text.style.UnderlineSpan
                "strike"->x is android.text.style.StrikethroughSpan
                "size"->x is android.text.style.AbsoluteSizeSpan
                else->x is android.text.style.ForegroundColorSpan
            }
            fun make():Any=when(k){
                "bold"->android.text.style.StyleSpan(Typeface.BOLD)
                "italic"->android.text.style.StyleSpan(Typeface.ITALIC)
                "underline"->android.text.style.UnderlineSpan()
                "strike"->android.text.style.StrikethroughSpan()
                "size"->android.text.style.AbsoluteSizeSpan(v,true)
                else->android.text.style.ForegroundColorSpan(v)
            }
            val old=t.getSpans(a,b,Any::class.java).filter{matches(it)}
            val covered=old.any{t.getSpanStart(it)<=a && t.getSpanEnd(it)>=b}
            for(x in old){
                val l=t.getSpanStart(x);val r=t.getSpanEnd(x)
                val flags=t.getSpanFlags(x)
                fun copy():Any=if(x is android.text.style.ForegroundColorSpan)android.text.style.ForegroundColorSpan(x.foregroundColor) else if(x is android.text.style.AbsoluteSizeSpan)android.text.style.AbsoluteSizeSpan(x.size,x.dip) else make()
                t.removeSpan(x)
                if(l<a)t.setSpan(copy(),l,a,flags)
                if(r>b)t.setSpan(copy(),b,r,flags)
            }
            if(k=="color"||k=="size"||!covered)t.setSpan(make(),a,b,if(a==b)android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE else android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        for((label,k) in listOf("B" to "bold","I" to "italic","U" to "underline","S" to "strike")){
            bar.addView(Button(this).apply{text=label;setOnClickListener{applyStyle(k)}},LinearLayout.LayoutParams(0,dp(44),1f))
        }
        val palette=LinearLayout(this);root.addView(palette)
        val custom=Button(this).apply{text="Couleur du texte"}
        palette.addView(custom,LinearLayout.LayoutParams(-1,-2))
        val controls=LinearLayout(this).apply{orientation=1;visibility=View.GONE}
        var selectionA=0;var selectionB=0
        addColorControls(controls,o.optInt("textColor",Color.BLACK)){c->
            e.setSelection(selectionA.coerceIn(0,e.length()),selectionB.coerceIn(0,e.length()))
            applyStyle("color",c)
        }
        custom.setOnClickListener{
            selectionA=min(e.selectionStart,e.selectionEnd).coerceAtLeast(0)
            selectionB=max(e.selectionStart,e.selectionEnd).coerceAtLeast(selectionA)
            controls.visibility=if(controls.visibility==View.VISIBLE)View.GONE else View.VISIBLE
        }
        root.addView(controls)
        val sizeRow=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
        val sizeValue=EditText(this).apply{inputType=android.text.InputType.TYPE_CLASS_NUMBER;setText("13");setSingleLine(true)}
        val sizeSlider=SeekBar(this).apply{max=199;progress=12}
        var sizeA=0;var sizeB=0
        fun rememberSizeSelection(){sizeA=e.selectionStart.coerceAtLeast(0);sizeB=e.selectionEnd.coerceAtLeast(0)}
        fun changeSize(n:Int){e.setSelection(sizeA.coerceIn(0,e.length()),sizeB.coerceIn(0,e.length()));applyStyle("size",n.coerceIn(1,200))}
        sizeValue.setOnFocusChangeListener{_,focused->if(focused)rememberSizeSelection()}
        sizeSlider.setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
            override fun onStartTrackingTouch(b:SeekBar){rememberSizeSelection()}
            override fun onStopTrackingTouch(b:SeekBar){}
            override fun onProgressChanged(b:SeekBar,p:Int,fromUser:Boolean){if(fromUser){sizeValue.setText((p+1).toString());changeSize(p+1)}}
        })
        sizeRow.addView(TextView(this).apply{text="Taille du texte"})
        sizeRow.addView(sizeSlider,LinearLayout.LayoutParams(0,-2,1f))
        sizeRow.addView(sizeValue,LinearLayout.LayoutParams(dp(58),-2))
        sizeRow.addView(Button(this).apply{text="OK";setOnClickListener{if(!sizeValue.hasFocus())rememberSizeSelection();val n=(sizeValue.text.toString().toIntOrNull()?:13).coerceIn(1,200);sizeSlider.progress=n-1;changeSize(n)}})
        root.addView(sizeRow)
        root.addView(e)
        show("Texte et mise en forme",ScrollView(this).apply{addView(root)},ok={
            checkpoint()
            val t=e.text;val a=JSONArray()
            for(x in t.getSpans(0,t.length,Any::class.java)){
                val k=when(x){
                    is android.text.style.StyleSpan->if(x.style==Typeface.BOLD)"bold" else if(x.style==Typeface.ITALIC)"italic" else continue
                    is android.text.style.UnderlineSpan->"underline"
                    is android.text.style.StrikethroughSpan->"strike"
                    is android.text.style.ForegroundColorSpan->"color"
                    is android.text.style.AbsoluteSizeSpan->"size"
                    else->continue
                }
                a.put(JSONObject().put("s",t.getSpanStart(x)).put("e",t.getSpanEnd(x)).put("k",k).put("v",if(x is android.text.style.ForegroundColorSpan)x.foregroundColor else if(x is android.text.style.AbsoluteSizeSpan)x.size else 0))
            }
            o.put("text",t.toString()).put("styles",a);done();refresh()
        })
    }

    private fun noteColors(o:JSONObject){
        checkpoint()
        val root=LinearLayout(this).apply{orientation=1;setPadding(dp(12),dp(8),dp(12),dp(8))}
        val row=LinearLayout(this);root.addView(row)
        val controls=LinearLayout(this).apply{orientation=1}
        fun select(k:String){
            controls.removeAllViews()
            if(k=="color")controls.addView(object:View(this){override fun onDraw(c:Canvas){val p=Paint();for(i in 0..7)for(j in 0..1){p.color=if((i+j)%2==0)Color.WHITE else Color.LTGRAY;c.drawRect(i*width/8f,j*height/2f,(i+1)*width/8f,(j+1)*height/2f,p)}}}.apply{contentDescription="Fond transparent";setOnClickListener{o.put("color",Color.TRANSPARENT);refresh()}},LinearLayout.LayoutParams(-1,dp(28)))
            addColorControls(controls,o.optInt(k,if(k=="color")0xFFFFDF78.toInt() else Color.BLACK)){v->o.put(k,v);refresh()}
        }
        for((label,k) in listOf("Fond" to "color","Texte" to "textColor"))row.addView(Button(this).apply{text=label;setOnClickListener{select(k)}},LinearLayout.LayoutParams(0,-2,1f))
        root.addView(controls)
        select("color")
        root.addView(TextView(this).apply{text="Opacité du fond"})
        root.addView(SeekBar(this).apply{max=255;progress=o.optInt("bgAlpha",255);setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{override fun onProgressChanged(b:SeekBar?,p:Int,u:Boolean){o.put("bgAlpha",p);refresh()};override fun onStartTrackingTouch(b:SeekBar?){};override fun onStopTrackingTouch(b:SeekBar?){}})})
        show("Couleurs",ScrollView(this).apply{addView(root)})
    }

    private fun menu(title:String,vararg entries:Pair<String,()->Unit>){
        show(title,choices=entries.map{it.first}.toTypedArray(),choose={entries[it].second()})
    }

    private fun applyFocus(){
        board.visibility=if(hiddenBoard||capturing)View.GONE else View.VISIBLE
        val pass=through||hiddenBoard||capturing
        bp.flags=if(pass)bp.flags or 16 else bp.flags and 16.inv()
        bp.alpha=if(pass).79f else 1f
        wm.updateViewLayout(board,bp)
        if(::eye.isInitialized){
            resetEye()
        }
        refresh()
    }

    private fun createPanel(){
        val panelColor=0xEE111827.toInt()
        val buttonColor=0xFF334155.toInt()

        panel=LinearLayout(this).apply{
            orientation=1
            background=bg(panelColor)
            setPadding(dp(4),dp(4),dp(4),dp(4))
        }

        val head=TextView(this).apply{
            text="⠿ Pixel Notes"
            setTextColor(-1)
            gravity=Gravity.CENTER
            textSize=12f
        }

        panel.addView(head,LinearLayout.LayoutParams(dp(104),dp(28)))

        fun compactButton(label:String)=Button(this).apply{
            text=label
            isAllCaps=false
            textSize=18f
            gravity=Gravity.CENTER
            minWidth=0
            minimumWidth=0
            minHeight=0
            minimumHeight=0
            setPadding(0,0,0,0)
            setTextColor(-1)
            background=bg(buttonColor)
        }

        val mini=object:Button(this){
            var drawChevron=false
            private val chevronPaint=Paint(Paint.ANTI_ALIAS_FLAG).apply{
                color=Color.WHITE;style=Paint.Style.STROKE;strokeWidth=dp(2).toFloat();strokeCap=Paint.Cap.ROUND;strokeJoin=Paint.Join.ROUND
            }
            override fun onDraw(canvas:Canvas){
                if(!drawChevron){super.onDraw(canvas);return}
                val x=width/2f;val y=height/2f
                val path=Path().apply{moveTo(x-dp(3),y-dp(2));lineTo(x,y+dp(2));lineTo(x+dp(3),y-dp(2))}
                canvas.drawPath(path,chevronPaint)
            }
        }.apply{
            text="⌃";isAllCaps=false;textSize=18f;gravity=Gravity.CENTER
            minWidth=0;minimumWidth=0;minHeight=0;minimumHeight=0
            setPadding(0,0,0,0);setTextColor(-1);background=bg(buttonColor)
        }
        mini.contentDescription="Réduire le panneau"

        val miniRow=LinearLayout(this).apply{
            orientation=0
            gravity=Gravity.CENTER_VERTICAL
        }

        panel.addView(miniRow)

        eye=EyeView().apply{
            alpha=.65f
            visibility=View.GONE
            contentDescription="Afficher ou masquer les notes"
            setOnClickListener{
                hiddenBoard=!hiddenBoard
                applyFocus()
            }
        }

        miniRow.addView(mini,LinearLayout.LayoutParams(dp(104),dp(28)))
        miniRow.addView(eye,LinearLayout.LayoutParams(dp(24),dp(24)))

        val body=LinearLayout(this).apply{orientation=1}
        panel.addView(body)

        var collapsed=false
        val dotParams=WindowManager.LayoutParams(dp(18),dp(18),WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,PixelFormat.TRANSLUCENT).apply{
            gravity=Gravity.TOP or Gravity.LEFT
            if(Build.VERSION.SDK_INT>=30)setFitInsetsTypes(0)
        }
        val dot=object:View(this){
            private val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply{color=0xAAFFFFFF.toInt()}
            override fun onDraw(canvas:Canvas){canvas.drawCircle(width/2f,dp(3).toFloat(),1.5f*resources.displayMetrics.density,paint)}
        }.apply{
            contentDescription="Déplier ou masquer les notes"
            isClickable=true
            isHapticFeedbackEnabled=false
        }
        touchDot=dot
        var expandedX=prefs.getInt("x",resources.displayMetrics.widthPixels-dp(112))
        var expandedY=prefs.getInt("y",dp(50))

        fun screenSize():Point{
            val size=Point()
            wm.defaultDisplay.getRealSize(size)
            return size
        }

        fun clamp(){
            if(!panel.isAttachedToWindow)return
            val size=screenSize()
            pp.x=pp.x.coerceIn(0,(size.x-panel.width).coerceAtLeast(0))
            pp.y=pp.y.coerceIn(0,(size.y-panel.height).coerceAtLeast(0))
            wm.updateViewLayout(panel,pp)
        }

        fun savePos(){
            if(collapsed){
                prefs.edit().putInt("mini_x",pp.x).putInt("mini_y",pp.y).apply()
            }else{
                expandedX=pp.x
                expandedY=pp.y
                prefs.edit().putInt("x",pp.x).putInt("y",pp.y).apply()
            }
        }

        fun cameraPosition():Point{
            val size=screenSize()
            var x=size.x/2+dp(16)
            val statusHeight=if(Build.VERSION.SDK_INT>=30)wm.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top else resources.getIdentifier("status_bar_height","dimen","android").let{if(it>0)resources.getDimensionPixelSize(it) else dp(32)}
            val y=((statusHeight-dp(24))/2).coerceAtLeast(0)

            if(Build.VERSION.SDK_INT>=28){
                val cutout=panel.rootWindowInsets?.displayCutout
                val camera=cutout?.boundingRects
                    ?.filter{it.top<=dp(8)}
                    ?.minByOrNull{abs(it.centerX()-size.x/2)}

                if(camera!=null){
                    x=camera.right+dp(5)
                }
            }

            return Point(x,y)
        }

        fun updateWindowMode(){
            pp.flags=WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE

            if(collapsed){
                pp.flags=pp.flags or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                pp.alpha=.79f

                if(Build.VERSION.SDK_INT>=28){
                    pp.layoutInDisplayCutoutMode=
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }

                if(Build.VERSION.SDK_INT>=30){
                    pp.setFitInsetsTypes(0)
                }
            }else{
                pp.alpha=1f
                if(Build.VERSION.SDK_INT>=28){
                    pp.layoutInDisplayCutoutMode=
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
                }

                if(Build.VERSION.SDK_INT>=30){
                    pp.setFitInsetsTypes(WindowInsets.Type.systemBars())
                }
            }
        }

        mini.setOnClickListener{
            if(!collapsed){
                expandedX=pp.x
                expandedY=pp.y
                val camera=cameraPosition()
                collapsed=true
                pp.x=camera.x+dp(24)+dp(2)
                pp.y=camera.y
            }else{
                collapsed=false
                pp.x=expandedX
                pp.y=expandedY

                if(hiddenBoard){
                    hiddenBoard=false
                    applyFocus()
                }
            }

            eye.visibility=if(collapsed)View.VISIBLE else View.GONE
            mini.visibility=if(collapsed)View.GONE else View.VISIBLE
            head.visibility=if(collapsed)View.GONE else View.VISIBLE
            body.visibility=head.visibility

            val padding=if(collapsed)0 else dp(4)
            panel.setPadding(padding,padding,padding,padding)
            panel.background=bg(if(collapsed)Color.TRANSPARENT else panelColor)

            mini.background=if(collapsed)null else bg(buttonColor)
            eye.background=null
            mini.alpha=if(collapsed).85f else 1f
            mini.drawChevron=collapsed
            mini.text=if(collapsed)"" else "⌃"
            mini.invalidate()
            mini.includeFontPadding=!collapsed
            
            mini.translationY=0f
            eye.translationY=0f
            mini.contentDescription=if(collapsed)"Déplier le panneau" else "Réduire le panneau"

            mini.layoutParams=LinearLayout.LayoutParams(
                dp(if(collapsed)24 else 104),
                dp(if(collapsed)24 else 28)
            )

            eye.layoutParams=LinearLayout.LayoutParams(dp(24),dp(24)).apply{
                leftMargin=0
            }

            updateWindowMode()
            wm.updateViewLayout(panel,pp)
            if(collapsed){
                val top=if(Build.VERSION.SDK_INT>=30)wm.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top else resources.getIdentifier("status_bar_height","dimen","android").let{if(it>0)resources.getDimensionPixelSize(it) else dp(32)}
                dotParams.x=(pp.x+dp(24)/2-dotParams.width/2).coerceIn(0,(screenSize().x-dotParams.width).coerceAtLeast(0))
                dotParams.y=top.coerceIn(top,(screenSize().y-dotParams.height).coerceAtLeast(top))
                if(!dot.isAttachedToWindow)wm.addView(dot,dotParams)
                panel.post{
                    if(collapsed && dot.isAttachedToWindow){
                        val loc=IntArray(2)
                        eye.getLocationOnScreen(loc)
                        dotParams.x=(loc[0]+eye.width/2-dotParams.width/2).coerceIn(0,(screenSize().x-dotParams.width).coerceAtLeast(0))
                        wm.updateViewLayout(dot,dotParams)
                    }
                }
            }else if(dot.isAttachedToWindow)wm.removeViewImmediate(dot)

            panel.post{
                clamp()
                savePos()
            }
        }

        fun drag(v:View,small:Boolean){
            var x=0f
            var y=0f
            var ox=0
            var oy=0
            var moved=false

            v.setOnTouchListener{a,e->
                if(small&&!collapsed)false
                else when(e.actionMasked){
                    MotionEvent.ACTION_DOWN->{
                        x=e.rawX
                        y=e.rawY
                        ox=pp.x
                        oy=pp.y
                        moved=false
                        true
                    }

                    MotionEvent.ACTION_MOVE->{
                        if(hypot(e.rawX-x,e.rawY-y)>ViewConfiguration.get(this).scaledTouchSlop)
                            moved=true

                        if(moved){
                            pp.x=ox+(e.rawX-x).toInt()
                            pp.y=oy+(e.rawY-y).toInt()
                            clamp()
                        }
                        true
                    }

                    MotionEvent.ACTION_UP->{
                        if(moved)savePos()
                        else if(small)a.performClick()
                        true
                    }

                    else->true
                }
            }
        }

        drag(head,false)
        val handler=Handler(Looper.getMainLooper())
        var startX=0f
        var startY=0f
        var cancelled=false
        var held=false
        val hold=Runnable{
            held=true
            hiddenBoard=!hiddenBoard
            applyFocus()
        }
        dot.setOnClickListener{mini.performClick()}
        dot.setOnTouchListener{v,e->
            when(e.actionMasked){
                MotionEvent.ACTION_DOWN->{
                    startX=e.rawX;startY=e.rawY
                    cancelled=false;held=false
                    previewEye()
                    handler.postDelayed(hold,500L)
                }
                MotionEvent.ACTION_MOVE->{
                    if(!held && hypot(e.rawX-startX,e.rawY-startY)>dp(8)){
                        cancelled=true;handler.removeCallbacks(hold);resetEye()
                    }

                }
                MotionEvent.ACTION_UP->{
                    handler.removeCallbacks(hold)
                    resetEye()
                    if(!cancelled && !held)v.performClick()
                }
                MotionEvent.ACTION_CANCEL->{handler.removeCallbacks(hold);resetEye()}
            }
            true
        }
        dot.addOnAttachStateChangeListener(object:View.OnAttachStateChangeListener{
            override fun onViewAttachedToWindow(v:View){}
            override fun onViewDetachedFromWindow(v:View){handler.removeCallbacks(hold);resetEye()}
        })

        fun button(s:String,a:(Button)->Unit){
            val b=Button(this).apply{
                text=s
                isAllCaps=false
                textSize=11f
                setTextColor(-1)
                background=bg(buttonColor)
                minHeight=0
                minimumHeight=0
                setPadding(0,0,0,0)
                setOnClickListener{a(this)}
            }

            body.addView(b,LinearLayout.LayoutParams(dp(104),dp(34)).apply{
                topMargin=dp(3)
            })
        }

        button("Focus : Notes"){b->
            through=!through
            applyFocus()
            b.text=if(through)"Focus : Écran" else "Focus : Notes"
            refresh()
        }

        button("↖ Sélection"){
            tool="move"
            refresh()
        }

        button("+ Post-it"){
            text("Nouvelle note",""){s->
                checkpoint()
                items.add(
                    obj("note",dp(35).toFloat(),dp(100).toFloat(),dp(180).toFloat(),dp(130).toFloat())
                        .put("text",s)
                        .put("color",0xFFFFDF78.toInt())
                )
                selected=items.lastIndex
                tool="move"
                refresh()
            }
        }

        button("+ Image"){
            startActivity(Intent(this,MainActivity::class.java)
                .putExtra("pick",true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }

        button("Capture partielle"){
            capturing=true
            applyFocus()
            panel.visibility=View.GONE

            try{
                startActivity(Intent(this,MainActivity::class.java)
                    .putExtra("capture",true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }catch(e:Exception){
                capturing=false
                panel.visibility=View.VISIBLE
                applyFocus()
            }
        }

        val tools=linkedMapOf(
            "Crayon" to "pen",
            "Surligneur" to "highlight",
            "Ligne" to "line",
            "Rectangle" to "rect",
            "Cercle" to "oval",
            "Flèche" to "arrow",
            "Gomme" to "erase"
        )

        button("Outils de dessin"){
            menu("Outil",*tools.map{(name,key)->
                name to {
                    tool=key
                    if(key=="highlight"){
                        thickness=20f
                        opacity=90
                    }else{
                        thickness=5f
                        opacity=255
                    }
                    refresh()
                    toolSettings()
                }
            }.toTypedArray())
        }

        val history=LinearLayout(this).apply{orientation=0}
        body.addView(history,LinearLayout.LayoutParams(dp(104),dp(34)).apply{
            topMargin=dp(3)
        })

        for(back in listOf(true,false)){
            history.addView(Button(this).apply{
                text="↶"
                scaleX=if(back)1f else -1f
                textSize=22f
                minWidth=0
                minimumWidth=0
                minHeight=0
                minimumHeight=0
                setPadding(0,0,0,0)
                setTextColor(-1)
                background=bg(buttonColor)

                setOnClickListener{
                    val from=if(back)undo else redo
                    val to=if(back)redo else undo
                    if(from.isNotEmpty()){
                        to.add(snapshot())
                        restore(from.removeAt(from.lastIndex))
                    }
                }
            },LinearLayout.LayoutParams(0,-1,1f).apply{
                if(back)rightMargin=dp(3)
            })
        }

        button("Calques"){
            if(items.isNotEmpty())
                show("Calques (du fond au premier plan)",
                    choices=items.mapIndexed{i,o->
                        "${i+1} · ${o.optString("kind")} ${o.optString("text").take(20)}"
                    }.toTypedArray(),
                    choose={
                        selected=it
                        tool="move"
                        refresh()
                        elementMenu()
                    })
        }

        button("Réglages du trait"){toolSettings()}
        button("Sessions"){sessions()}
        button("Mode d’emploi"){showGuide()}
        button("Off"){stopSelf()}

        pp=WindowManager.LayoutParams(
            -2,-2,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply{
            gravity=Gravity.TOP or Gravity.LEFT
            x=expandedX
            y=expandedY
        }

        updateWindowMode()
        wm.addView(panel,pp)
        panel.post{clamp()}
    }

    private fun toolSettings(){
        val root=LinearLayout(this).apply{
            orientation=1
            setPadding(dp(12),dp(8),dp(12),dp(8))
        }

        val preview=object:View(this){
            val p=Paint(3)

            override fun onDraw(c:Canvas){
                c.drawColor(0xFF30343B.toInt())
                p.color=ink
                p.alpha=opacity
                p.strokeWidth=thickness
                p.strokeCap=Paint.Cap.ROUND
                p.style=Paint.Style.STROKE
                val r=RectF(width*.2f,height*.2f,width*.8f,height*.8f)

                when(tool){
                    "rect"->c.drawRect(r,p)
                    "oval"->c.drawOval(r,p)
                    "arrow"->{
                        c.drawLine(r.left,r.bottom,r.right,r.top,p)
                        c.drawLine(r.right,r.top,r.right-dp(18),r.top,p)
                        c.drawLine(r.right,r.top,r.right,r.top+dp(18),p)
                    }
                    else->c.drawLine(r.left,height/2f,r.right,height/2f,p)
                }
            }
        }

        root.addView(preview,LinearLayout.LayoutParams(-1,dp(80)))

        fun bar(name:String,value:Int,min:Int,max:Int,suffix:String,change:(Int)->Unit){
            val label=TextView(this).apply{
                text="$name : $value$suffix"
                setTextColor(-1)
            }

            root.addView(label)

            root.addView(SeekBar(this).apply{
                this.max=max-min
                progress=value-min

                setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
                    override fun onProgressChanged(b:SeekBar?,p:Int,u:Boolean){
                        label.text="$name : ${p+min}$suffix"
                        change(p+min)
                        preview.invalidate()
                    }
                    override fun onStartTrackingTouch(b:SeekBar?){}
                    override fun onStopTrackingTouch(b:SeekBar?){}
                })
            })
        }

        bar("Épaisseur",thickness.toInt(),1,60," px"){thickness=it.toFloat()}
        bar("Opacité",(opacity*100/255f).roundToInt(),0,100," %"){
            opacity=(it*255/100f).roundToInt()
        }

        addColorControls(root,ink){
            ink=it
            preview.invalidate()
        }

        show("Réglages du trait",ScrollView(this).apply{addView(root)})
    }

    private fun slider(title:String,value:Int,min:Int,max:Int,change:(Int)->Unit){
        val s=SeekBar(this).apply{
            this.max=max-min
            progress=(value-min).coerceIn(0,this.max)

            setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
                override fun onProgressChanged(b:SeekBar?,p:Int,u:Boolean){
                    change(p+min)
                    refresh()
                }
                override fun onStartTrackingTouch(b:SeekBar?){}
                override fun onStopTrackingTouch(b:SeekBar?){}
            })
        }
        show(title,s)
    }

    private fun addColorControls(root:LinearLayout,initial:Int,done:(Int)->Unit){
        val picker=NotesColorPicker(this,initial)
        root.addView(picker,LinearLayout.LayoutParams(-1,dp(180)))

        fun hex(c:Int)=String.format(java.util.Locale.US,"#%06X",c and 0xffffff)

        val field=EditText(this).apply{
            setSingleLine(true)
            setText(hex(initial))
            hint="#RRGGBB"
        }

        root.addView(field)
        var syncing=false

        picker.changed={c->
            syncing=true
            field.setText(hex(c))
            syncing=false
            done(c)
        }

        field.addTextChangedListener(object:android.text.TextWatcher{
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
            override fun afterTextChanged(s:android.text.Editable?){}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){
                if(!syncing){
                    val v=s.toString().trim().removePrefix("#")
                    if(v.matches(Regex("[0-9a-fA-F]{6}"))){
                        val c=Color.parseColor("#$v")
                        picker.setColor(c)
                        done(c)
                    }
                }
            }
        })

        val row=LinearLayout(this)
        root.addView(row)

        for(c in listOf(Color.RED,Color.YELLOW,Color.GREEN,Color.CYAN,Color.BLUE,Color.WHITE,Color.BLACK)){
            row.addView(View(this).apply{
                background=bg(c)
                setOnClickListener{
                    picker.setColor(c)
                    picker.changed?.invoke(c)
                }
            },LinearLayout.LayoutParams(0,dp(28),1f))
        }
    }

    private fun colorPicker(initial:Int,done:(Int)->Unit){
        val root=LinearLayout(this).apply{
            orientation=1
            setPadding(dp(12),dp(8),dp(12),dp(8))
        }
        addColorControls(root,initial,done)
        show("Couleur HEX",root)
    }

    private fun elementMenu(){
        val o=current()?:run{
            Toast.makeText(this,"Sélectionne un objet avec Sélection",Toast.LENGTH_SHORT).show()
            return
        }

        fun change(k:String,v:Any){
            checkpoint()
            o.put(k,v)
            refresh()
        }

        menu("Élément sélectionné",
            "Texte / légende" to {
                editRich(o)
            },
            "Couleur" to {
                if(o.optString("kind")=="note")noteColors(o) else {
                checkpoint()
                colorPicker(o.optInt("color",Color.YELLOW)){
                    o.put("color",it)
                    refresh()
                }}
            },
            "Opacité" to {
                checkpoint()
                slider("Opacité",o.optInt("alpha",255),0,255){o.put("alpha",it)}
            },
            "Rotation" to {
                checkpoint()
                slider("Rotation",o.optInt("angle",0),-180,180){o.put("angle",it)}
            },
            "Taille" to {
                checkpoint()
                val w=o.f("w")
                val h=o.f("h")
                slider("Taille %",100,1,300){
                    o.put("w",(w*it/100).coerceAtLeast(1f).toDouble())
                    o.put("h",(h*it/100).coerceAtLeast(1f).toDouble())
                }
            },
            "Taille originale" to {
                checkpoint()
                val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
                if(o.optString("kind")=="image") BitmapFactory.decodeFile(File(filesDir,o.optString("file")).path,bounds)
                o.put("w",(if(bounds.outWidth>0)bounds.outWidth.toFloat() else o.f("originalW",o.f("w"))).toDouble())
                o.put("h",(if(bounds.outHeight>0)bounds.outHeight.toFloat() else o.f("originalH",o.f("h"))).toDouble())
                refresh()
            },
            "Cadre" to {
                menu("Cadre",
                    "Polaroid" to {change("frame","polaroid")},
                    "Sans cadre" to {change("frame","none")},
                    "Fin" to {change("frame","thin")})
            },
            "Verrouiller / déverrouiller" to {
                change("locked",!o.optBoolean("locked"))
            },
            "Masquer / afficher" to {
                change("hidden",!o.optBoolean("hidden"))
            },
            "Premier plan" to {
                checkpoint()
                items.remove(o)
                items.add(o)
                selected=items.lastIndex
                refresh()
            },
            "Arrière-plan" to {
                checkpoint()
                items.remove(o)
                items.add(0,o)
                selected=0
                refresh()
            },
            "Supprimer" to {
                checkpoint()
                items.remove(o)
                selected=-1
                refresh()
            }
        )
    }

    private fun sessions(){
        val dir=File(filesDir,"sessions").apply{mkdirs()}

        fun saveAs(){
            text("Nom de session",session){s->
                if(s.isNotBlank()){
                    session=s.replace(Regex("[^\\p{L}\\p{N} _-]"),"_")
                    File(dir,"$session.json").writeText(snapshot())
                }
            }
        }

        fun choose(title:String,action:(File)->Unit){
            val fs=dir.listFiles()?.filter{it.extension=="json"}?:emptyList()
            if(fs.isNotEmpty())
                show(title,choices=fs.map{it.nameWithoutExtension}.toTypedArray(),choose={action(fs[it])})
        }

        menu("Sessions",
            "Nouvelle" to {
                menu("Effacer la session courante ?","Confirmer" to {
                    checkpoint()
                    restore("[]")
                    session=""
                })
            },
            "Enregistrer" to {
                if(session.isEmpty())saveAs()
                else File(dir,"$session.json").writeText(snapshot())
            },
            "Enregistrer sous" to {saveAs()},
            "Charger" to {
                choose("Charger"){
                    checkpoint()
                    restore(it.readText())
                    session=it.nameWithoutExtension
                }
            },
            "Renommer" to {
                choose("Renommer"){f->
                    text("Nouveau nom",f.nameWithoutExtension){s->
                        val n=s.replace(Regex("[^\\p{L}\\p{N} _-]"),"_")
                        if(n.isNotBlank()&&!File(dir,"$n.json").exists()){
                            f.renameTo(File(dir,"$n.json"))
                            if(session==f.nameWithoutExtension)session=n
                        }
                    }
                }
            },
            "Supprimer" to {
                choose("Supprimer"){f->
                    menu("Supprimer ${f.nameWithoutExtension} ?","Confirmer" to {
                        f.delete()
                        if(session==f.nameWithoutExtension)session=""
                        Unit
                    })
                }
            }
        )
    }

    inner class Board:View(this@NotesService){
        private val p=Paint(3)
        private var active:JSONObject?=null
        private var owner:JSONObject?=null
        private var sx=0f
        private var sy=0f
        private var ox=0f
        private var oy=0f
        private var resizeX=0
        private var resizeY=0
        private var originalW=0f
        private var originalH=0f
        private var resizing=false
        private var moving=false
        private var rotating=false
        private var startAngle=0f
        private var initialAngle=0f

        private fun selectionRect(w:Float,h:Float):RectF {
            val ex=max(0f,(dp(80)-w)/2f)
            val ey=max(0f,(dp(64)-h)/2f)
            return RectF(-ex,-ey,w+ex,h+ey)
        }

        private fun matrix(o:JSONObject)=Matrix().apply{
            postRotate(o.f("angle"),o.f("w")/2,o.f("h")/2)
            postTranslate(o.f("x"),o.f("y"))
        }

        private fun local(o:JSONObject,x:Float,y:Float):FloatArray{
            val a=floatArrayOf(x,y)
            val m=Matrix()
            matrix(o).invert(m)
            m.mapPoints(a)
            return a
        }

        private fun hit(x:Float,y:Float)=items.indexOfLast{o->
            if(o.optBoolean("hidden"))false
            else if(o.optString("kind")=="stroke"){
                val a=o.optJSONArray("points")?:JSONArray()
                (0 until a.length()).any{i->
                    val q=a.getJSONArray(i)
                    hypot(
                        x-o.f("x")-q.getDouble(0).toFloat(),
                        y-o.f("y")-q.getDouble(1).toFloat()
                    )<dp(18)
                }
            }else{
                val a=local(o,x,y)
                a[0]>=0&&a[0]<=o.f("w")&&a[1]>=0&&a[1]<=o.f("h")
            }
        }

        private fun stroke(c:Canvas,o:JSONObject,w:Float=1f,h:Float=1f){
            val a=o.optJSONArray("points")?:return
            if(a.length()==0)return

            fun pt(i:Int):FloatArray{
                val q=a.getJSONArray(i)
                return floatArrayOf(q.getDouble(0).toFloat()*w,q.getDouble(1).toFloat()*h)
            }

            val first=pt(0)
            val last=pt(a.length()-1)

            p.color=o.optInt("color",Color.RED)
            p.alpha=o.optInt("alpha",255)
            p.strokeWidth=o.f("size",5f)
            p.style=Paint.Style.STROKE
            p.strokeCap=Paint.Cap.ROUND
            p.strokeJoin=Paint.Join.ROUND

            val r=RectF(
                min(first[0],last[0]),
                min(first[1],last[1]),
                max(first[0],last[0]),
                max(first[1],last[1])
            )

            when(o.optString("tool")){
                "rect"->c.drawRect(r,p)
                "oval"->c.drawOval(r,p)
                "line","arrow"->{
                    c.drawLine(first[0],first[1],last[0],last[1],p)
                    if(o.optString("tool")=="arrow"){
                        val angle=atan2(last[1]-first[1],last[0]-first[0])
                        for(d in listOf(-.5f,.5f))
                            c.drawLine(last[0],last[1],last[0]-dp(18)*cos(angle+d),last[1]-dp(18)*sin(angle+d),p)
                    }
                }
                else->{
                    val path=Path()
                    path.moveTo(first[0],first[1])
                    for(i in 1 until a.length()){
                        val q=pt(i)
                        path.lineTo(q[0],q[1])
                    }
                    if(a.length()==1)c.drawPoint(first[0],first[1],p)
                    else c.drawPath(path,p)
                }
            }

            p.style=Paint.Style.FILL
            p.alpha=255
        }

        override fun onDraw(c:Canvas){
            super.onDraw(c)

            if(!through)c.drawColor(Color.argb(shade*255/100,0,0,0))

            items.forEachIndexed{i,o->
                if(o.optBoolean("hidden"))return@forEachIndexed
                c.save()

                val kind=o.optString("kind")

                if(kind=="stroke"){
                    c.translate(o.f("x"),o.f("y"))
                    stroke(c,o)
                }else{
                    c.concat(matrix(o))
                    val w=o.f("w")
                    val h=o.f("h")
                    val layer=c.saveLayerAlpha(0f,0f,w,h,o.optInt("alpha",255))

                    p.style=Paint.Style.FILL
                    p.color=if(kind=="note")o.optInt("color",0xFFFFDF78.toInt()) else Color.WHITE
                    if(kind=="note")p.alpha=p.alpha*o.optInt("bgAlpha",255)/255
                    if(!o.optBoolean("giftTransparent"))c.drawRect(0f,0f,w,h,p)
                    p.alpha=255

                    if(kind=="image"){
                        val frame=o.optString("frame")
                        val pad=if(frame=="none")0f else min(dp(5).toFloat(),min(w,h)*0.2f)
                        val bottom=if(frame=="polaroid")min(dp(30).toFloat(),h*0.4f) else pad

                        bitmap(o.optString("file"))?.let{
                            c.drawBitmap(it,null,RectF(pad,pad,w-pad,h-bottom),p)
                        }
                    }

                    val tp=android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply{color=o.optInt("textColor",Color.BLACK);textSize=dp(13).toFloat()}
                    val label=rich(o)
                    val layout=android.text.StaticLayout.Builder.obtain(label,0,label.length,tp,(w-dp(12)).toInt().coerceAtLeast(1)).setIncludePad(false).build()
                    c.save()
                    c.translate(dp(6).toFloat(),if(kind=="image")h-dp(20) else dp(6).toFloat())
                    layout.draw(c)
                    c.restore()

                    val a=o.optJSONArray("marks")?:JSONArray()
                    for(j in 0 until a.length())stroke(c,a.getJSONObject(j),w,h)

                    c.restoreToCount(layer)

                    if(i==selected&&!through&&tool=="move"){
                        val r=selectionRect(w,h)
                        p.color=Color.CYAN
                        p.style=Paint.Style.STROKE
                        p.strokeWidth=2f
                        c.drawRect(r,p)

                        p.style=Paint.Style.FILL
                        p.color=0xFF334155.toInt()
                        c.drawCircle(r.left+dp(12),r.top-dp(18),dp(9).toFloat(),p)

                        p.color=Color.WHITE
                        p.textSize=dp(15).toFloat()
                        c.drawText("⚙",r.left+dp(5),r.top-dp(13),p)

                        if(!o.optBoolean("locked")){
                            p.color=0xFF334155.toInt()
                            c.drawCircle(r.centerX(),r.top-dp(18),dp(9).toFloat(),p)

                            p.color=Color.WHITE
                            c.drawText("⟳",r.centerX()-dp(7),r.top-dp(13),p)

                            for(hx in listOf(r.left,r.centerX(),r.right))
                                for(hy in listOf(r.top,r.centerY(),r.bottom))
                                    if(!(hx==r.centerX()&&hy==r.centerY()))
                                        c.drawCircle(hx,hy,dp(4).toFloat(),p)

                            p.color=Color.RED
                            c.drawCircle(r.right-dp(12),r.top-dp(18),dp(9).toFloat(),p)

                            p.color=Color.WHITE
                            p.textSize=dp(15).toFloat()
                            c.drawText("×",r.right-dp(17),r.top-dp(13),p)
                        }
                    }
                }
                c.restore()
            }
        }

        override fun onTouchEvent(e:MotionEvent):Boolean{
            val x=e.x
            val y=e.y

            when(e.actionMasked){
                MotionEvent.ACTION_DOWN->{
                    sx=x
                    sy=y
                    active=null
                    owner=null
                    resizing=false
                    moving=false
                    rotating=false

                    val sel=current()

                    if(tool=="move"&&sel!=null&&sel.optString("kind")!="stroke"){
                        val q=local(sel,x,y)
                        val w=sel.f("w")
                        val h=sel.f("h")
                        val r=selectionRect(w,h)

                        if(hypot(q[0]-r.left-dp(12),q[1]-r.top+dp(18))<dp(15)){
                            elementMenu()
                            return true
                        }

                        if(!sel.optBoolean("locked")&&hypot(q[0]-r.right+dp(12),q[1]-r.top+dp(18))<dp(15)){
                            checkpoint()
                            items.removeAt(selected)
                            selected=-1
                            invalidate()
                            return true
                        }

                        if(!sel.optBoolean("locked")&&hypot(q[0]-r.centerX(),q[1]-r.top+dp(18))<dp(11)){
                            checkpoint()
                            active=sel
                            rotating=true
                            initialAngle=sel.f("angle")
                            startAngle=atan2(y-sel.f("y")-sel.f("h")/2,x-sel.f("x")-sel.f("w")/2)
                            return true
                        }

                        if(!sel.optBoolean("locked")){
                            val near=dp(12)
                            resizeX=if(abs(q[0]-r.left)<near)-1 else if(abs(q[0]-r.right)<near)1 else 0
                            resizeY=if(abs(q[1]-r.top)<near)-1 else if(abs(q[1]-r.bottom)<near)1 else 0

                            if((resizeX!=0||resizeY!=0)&&q[0]>=r.left-near&&q[0]<=r.right+near&&q[1]>=r.top-near&&q[1]<=r.bottom+near){
                                checkpoint()
                                active=sel
                                resizing=true
                                originalW=w
                                originalH=h
                                ox=sel.f("x")
                                oy=sel.f("y")
                                return true
                            }
                        }
                    }

                    val i=if(tool=="move"&&sel!=null&&sel.optString("kind")!="stroke"&&!sel.optBoolean("hidden")&&local(sel,x,y).let{selectionRect(sel.f("w"),sel.f("h")).contains(it[0],it[1])}) selected else hit(x,y)

                    if(tool=="move"||tool=="erase"){
                        selected=i
                        val o=current()

                        if(o!=null&&!o.optBoolean("locked")){
                            checkpoint()
                            if(tool=="erase"){
                                items.removeAt(i)
                                selected=-1
                            }else{
                                active=o
                                moving=true
                                ox=o.f("x")
                                oy=o.f("y")
                            }
                        }
                    }else{
                        val o=items.getOrNull(i)?.takeIf{
                            it.optString("kind")!="stroke"&&!it.optBoolean("locked")
                        }

                        checkpoint()

                        val s=obj("stroke",0f,0f,1f,1f)
                            .put("tool",tool)
                            .put("color",ink)
                            .put("size",thickness.toDouble())
                            .put("alpha",opacity)
                            .put("points",JSONArray())

                        active=s
                        owner=o

                        if(o!=null)o.getJSONArray("marks").put(s)
                        else items.add(s)

                        append(x,y)
                    }

                    invalidate()
                    return true
                }

                MotionEvent.ACTION_MOVE->{
                    val a=active

                    if(a!=null){
                        if(rotating){
                            val angle=atan2(y-a.f("y")-a.f("h")/2,x-a.f("x")-a.f("w")/2)
                            a.put("angle",initialAngle+Math.toDegrees((angle-startAngle).toDouble()))
                        }else if(resizing){
                            val angle=Math.toRadians(a.f("angle").toDouble())
                            val co=cos(angle).toFloat()
                            val si=sin(angle).toFloat()
                            val dx=(x-sx)*co+(y-sy)*si
                            val dy=-(x-sx)*si+(y-sy)*co

                            val nw=(originalW+resizeX*dx).coerceAtLeast(1f)
                            val nh=(originalH+resizeY*dy).coerceAtLeast(1f)
                            val dw=nw-originalW
                            val dh=nh-originalH
                            val cx=resizeX*dw/2
                            val cy=resizeY*dh/2

                            a.put("w",nw.toDouble())
                                .put("h",nh.toDouble())
                                .put("x",(ox+co*cx-si*cy-dw/2).toDouble())
                                .put("y",(oy+si*cx+co*cy-dh/2).toDouble())
                        }else if(moving){
                            a.put("x",(ox+x-sx).toDouble())
                            a.put("y",(oy+y-sy).toDouble())
                        }else append(x,y)
                    }

                    invalidate()
                    return true
                }

                MotionEvent.ACTION_UP,MotionEvent.ACTION_CANCEL->{
                    val a=active

                    if(e.actionMasked==MotionEvent.ACTION_UP&&moving&&a!=null&&
                        hypot(x-sx,y-sy)<ViewConfiguration.get(this@NotesService).scaledTouchSlop){

                        val q=local(a,x,y)

                        if(a.optString("kind")=="note"||
                            (a.optString("kind")=="image"&&a.optString("frame")=="polaroid"&&q[1]>a.f("h")-dp(30))){

                            editRich(a)
                        }
                    }

                    active=null
                    owner=null
                    invalidate()
                    return true
                }
            }

            return true
        }

        private fun append(x:Float,y:Float){
            val a=active?:return
            val o=owner

            val q=if(o==null)floatArrayOf(x,y)
            else local(o,x,y).also{
                it[0]/=o.f("w").coerceAtLeast(1f)
                it[1]/=o.f("h").coerceAtLeast(1f)
            }

            a.getJSONArray("points").put(
                JSONArray().put(q[0].toDouble()).put(q[1].toDouble())
            )
        }
    }

    override fun onDestroy(){
        dialog?.dismiss()
        touchDot?.let{if(it.isAttachedToWindow)runCatching{wm.removeViewImmediate(it)}}
        if(::panel.isInitialized)runCatching{wm.removeViewImmediate(panel)}
        if(::board.isInitialized)runCatching{wm.removeViewImmediate(board)}
        super.onDestroy()
    }
}

class NotesColorPicker(ctx:Context,initial:Int):View(ctx){
    private val hsv=FloatArray(3)
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    private val density=resources.displayMetrics.density
    private var hueMode=false
    var changed:((Int)->Unit)?=null

    init{Color.colorToHSV(initial,hsv)}

    fun setColor(c:Int){
        Color.colorToHSV(c,hsv)
        invalidate()
    }

    private fun square()=(width-36f*density).coerceAtLeast(1f)

    override fun onDraw(c:Canvas){
        super.onDraw(c)

        val w=square()
        val h=height.toFloat().coerceAtLeast(1f)

        paint.style=Paint.Style.FILL

        paint.shader=LinearGradient(
            0f,0f,w,0f,
            Color.WHITE,
            Color.HSVToColor(floatArrayOf(hsv[0],1f,1f)),
            Shader.TileMode.CLAMP
        )
        c.drawRect(0f,0f,w,h,paint)

        paint.shader=LinearGradient(
            0f,0f,0f,h,
            Color.TRANSPARENT,Color.BLACK,
            Shader.TileMode.CLAMP
        )
        c.drawRect(0f,0f,w,h,paint)

        paint.shader=LinearGradient(
            0f,0f,0f,h,
            intArrayOf(Color.RED,Color.YELLOW,Color.GREEN,Color.CYAN,Color.BLUE,Color.MAGENTA,Color.RED),
            null,Shader.TileMode.CLAMP
        )
        c.drawRect(w+12f*density,0f,width.toFloat(),h,paint)

        paint.shader=null
        paint.style=Paint.Style.STROKE
        paint.strokeWidth=4f*density
        paint.color=Color.BLACK

        c.drawCircle(hsv[1]*w,(1f-hsv[2])*h,6f*density,paint)

        paint.strokeWidth=2f*density
        paint.color=Color.WHITE

        c.drawCircle(hsv[1]*w,(1f-hsv[2])*h,6f*density,paint)

        val y=hsv[0]/360f*h
        c.drawRect(w+12f*density,y-3f*density,width.toFloat(),y+3f*density,paint)
    }

    override fun onTouchEvent(e:MotionEvent):Boolean{
        if(e.actionMasked==MotionEvent.ACTION_DOWN){
            hueMode=e.x>square()
            parent?.requestDisallowInterceptTouchEvent(true)
        }

        if(e.actionMasked==MotionEvent.ACTION_CANCEL){
            parent?.requestDisallowInterceptTouchEvent(false)
            return true
        }

        val h=height.toFloat().coerceAtLeast(1f)

        if(hueMode){
            hsv[0]=(e.y/h*360f).coerceIn(0f,359.99f)
        }else{
            hsv[1]=(e.x/square()).coerceIn(0f,1f)
            hsv[2]=(1f-e.y/h).coerceIn(0f,1f)
        }

        changed?.invoke(Color.HSVToColor(hsv))
        invalidate()

        if(e.actionMasked==MotionEvent.ACTION_UP){
            parent?.requestDisallowInterceptTouchEvent(false)
            performClick()
        }

        return true
    }

    override fun performClick():Boolean{
        super.performClick()
        return true
    }
}

class CaptureService:Service(){
    private val handler=Handler(Looper.getMainLooper())
    private var projection:MediaProjection?=null
    private var display:VirtualDisplay?=null
    private var reader:ImageReader?=null
    private var crop:View?=null
    private var shot:Bitmap?=null
    private var finished=false
    private lateinit var wm:WindowManager

    override fun onBind(i:Intent?):IBinder?=null

    override fun onStartCommand(i:Intent?,flags:Int,id:Int):Int{
        wm=getSystemService(WINDOW_SERVICE) as WindowManager

        val nm=getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel("capture","Capture ponctuelle",NotificationManager.IMPORTANCE_LOW)
        )

        startForeground(
            21,
            Notification.Builder(this,"capture")
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle("Pixel Notes : capture")
                .build()
        )

        try{
            val grant=i?.getParcelableExtra<Intent>("grant")?:error("Autorisation absente")

            val p=(getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager)
                .getMediaProjection(i.getIntExtra("result",Activity.RESULT_OK),grant)
                ?:error("Capture refusée")

            projection=p

            p.registerCallback(object:MediaProjection.Callback(){
                override fun onStop(){
                    if(shot==null)finishCapture(null)
                }
            },handler)

            val m=android.util.DisplayMetrics()
            wm.defaultDisplay.getRealMetrics(m)

            val r=ImageReader.newInstance(m.widthPixels,m.heightPixels,PixelFormat.RGBA_8888,2)
            reader=r

            val started=SystemClock.uptimeMillis()

            r.setOnImageAvailableListener({source->
                try{
                    source.acquireLatestImage()?.use{im->
                        if(shot==null&&SystemClock.uptimeMillis()-started>650){
                            val plane=im.planes[0]

                            val padded=Bitmap.createBitmap(
                                plane.rowStride/plane.pixelStride,
                                im.height,
                                Bitmap.Config.ARGB_8888
                            )

                            padded.copyPixelsFromBuffer(plane.buffer)
                            shot=Bitmap.createBitmap(padded,0,0,im.width,im.height)

                            if(padded!==shot)padded.recycle()

                            handler.post{
                                releaseProjection()
                                showCrop()
                            }
                        }
                    }
                }catch(e:Exception){
                    finishCapture(null)
                }
            },handler)

            display=p.createVirtualDisplay(
                "PixelNotes",
                m.widthPixels,
                m.heightPixels,
                m.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                r.surface,
                null,
                handler
            )

            handler.postDelayed({
                if(shot==null)finishCapture(null)
            },6000)

        }catch(e:Exception){
            finishCapture(null)
        }

        return START_NOT_STICKY
    }

    private fun releaseProjection(){
        reader?.setOnImageAvailableListener(null,null)
        display?.release()
        display=null
        reader?.close()
        reader=null
        projection?.stop()
        projection=null
    }

    private fun showCrop(){
        if(finished)return
        val b=shot?:return

        val v=object:View(this){
            val paint=Paint(3)
            var x0=0f
            var y0=0f
            var x1=0f
            var y1=0f
            var dragging=false

            val density=resources.displayMetrics.density

            override fun onDraw(c:Canvas){
                c.drawBitmap(b,null,RectF(0f,0f,width.toFloat(),height.toFloat()),paint)

                val r=RectF(min(x0,x1),min(y0,y1),max(x0,x1),max(y0,y1))

                paint.color=0x99000000.toInt()
                c.save()
                c.clipOutRect(r)
                c.drawColor(paint.color)
                c.restore()

                paint.color=Color.WHITE
                paint.style=Paint.Style.STROKE
                paint.strokeWidth=2*density
                c.drawRect(r,paint)

                paint.style=Paint.Style.FILL
                paint.color=0xEE202124.toInt()

                c.drawRect(0f,height-64*density,width.toFloat(),height.toFloat(),paint)

                paint.color=Color.WHITE
                paint.textSize=16*density
                paint.textAlign=Paint.Align.CENTER

                c.drawText("Annuler",width*.25f,height-24*density,paint)
                c.drawText("Ajouter ✓",width*.75f,height-24*density,paint)
            }

            override fun onTouchEvent(e:MotionEvent):Boolean{
                when(e.actionMasked){
                    MotionEvent.ACTION_DOWN->{
                        if(e.y>=height-64*density){
                            if(e.x<width/2){
                                finishCapture(null)
                            }else if(abs(x1-x0)>=1&&abs(y1-y0)>=1){
                                try{
                                    val l=(min(x0,x1)*b.width/width).toInt().coerceIn(0,b.width-1)
                                    val t=(min(y0,y1)*b.height/height).toInt().coerceIn(0,b.height-1)
                                    val r=(max(x0,x1)*b.width/width).toInt().coerceIn(l+1,b.width)
                                    val bot=(max(y0,y1)*b.height/height).toInt().coerceIn(t+1,b.height)

                                    val part=Bitmap.createBitmap(b,l,t,r-l,bot-t)
                                    val f=File(filesDir,UUID.randomUUID().toString()+".png")

                                    f.outputStream().use{
                                        part.compress(Bitmap.CompressFormat.PNG,100,it)
                                    }

                                    finishCapture(f.name,l,t,r-l,bot-t)
                                }catch(ex:Exception){
                                    finishCapture(null)
                                }
                            }
                            return true
                        }

                        x0=e.x
                        y0=e.y
                        x1=x0
                        y1=y0
                        dragging=true
                    }

                    MotionEvent.ACTION_MOVE->{
                        if(dragging){
                            x1=e.x.coerceIn(0f,width.toFloat())
                            y1=e.y.coerceIn(0f,height.toFloat())
                        }
                    }

                    MotionEvent.ACTION_UP,MotionEvent.ACTION_CANCEL->{
                        dragging=false
                    }
                }

                invalidate()
                return true
            }
        }

        crop=v

        try{
            wm.addView(
                v,
                WindowManager.LayoutParams(
                    -1,-1,2038,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
                )
            )
        }catch(e:Exception){
            finishCapture(null)
        }
    }

    private fun finishCapture(name:String?,x:Int=0,y:Int=0,w:Int=0,h:Int=0){
        if(finished)return
        finished=true

        releaseProjection()

        crop?.let{
            runCatching{wm.removeViewImmediate(it)}
        }

        crop=null

        startService(
            Intent(this,NotesService::class.java)
                .putExtra("captureDone",true)
                .apply{
                    if(name!=null){putExtra("image",name);putExtra("cropX",x);putExtra("cropY",y);putExtra("cropW",w);putExtra("cropH",h)}
                }
        )

        stopForeground(true)
        stopSelf()
    }

    override fun onDestroy(){
        handler.removeCallbacksAndMessages(null)
        releaseProjection()

        crop?.let{
            runCatching{wm.removeViewImmediate(it)}
        }

        super.onDestroy()
    }
}
