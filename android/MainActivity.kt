package com.example.llama

import android.os.Bundle
import android.net.Uri
import android.widget.*
import android.view.View
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.content.res.ColorStateList
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.arm.aichat.AiChat
import com.arm.aichat.InferenceEngine
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collect
import org.json.*
import java.io.File
import java.net.URL
import java.net.HttpURLConnection

class MainActivity : AppCompatActivity() {
    private lateinit var engine: InferenceEngine
    private lateinit var status: TextView
    private lateinit var transcript: TextView
    private var lastChunks=0
    private var lastSeconds=0.0
    private var lastPromptChars=0
    private var pendingAlternatives:JSONArray?=null
    private var pendingSpeaker=-1
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var controls: LinearLayout
    private lateinit var send: Button
    private lateinit var shell: LinearLayout
    private lateinit var page: LinearLayout
    private var screen = "home"
    private var sessions = JSONArray()
    private var activeSession = -1
    private var initializing = true
    private var statusMessage = "Inizializzazione motore..."
    private val bg = 0xff1e1e2e.toInt()
    private val panel = 0xff313244.toInt()
    private val accent = 0xff89dceb.toInt()
    private val muted = 0xffa6adc8.toInt()
    private var ready = false
    private var busy = false
    private var model: File? = null
    private var job: Job? = null
    private var cards = JSONArray()
    private var history = JSONArray()
    private var selected = mutableListOf<Int>()
    private var mode = 0
    private var cursor = 0
    private var autoTurns = 1
    private var maxTokens = 256
    private val prefs by lazy { getSharedPreferences("studio", MODE_PRIVATE) }
    private val pickModel = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) perform { 
            val name = contentResolver.query(uri, null, null, null, null)?.use { c ->
                if(c.moveToFirst()) c.getString(c.getColumnIndexOrThrow(android.provider.OpenableColumns.DISPLAY_NAME)) else null
            } ?: "model.gguf"
            require(name.endsWith(".gguf",true)){"Select a GGUF model"}
            val file = File(modelDir(), File(name).name)
            withContext(Dispatchers.IO) {
                val temp = File(file.path + ".partial")
                try { contentResolver.openInputStream(uri)!!.use { src -> temp.outputStream().use { src.copyTo(it) } }; check(temp.renameTo(file)) }
                finally { temp.delete() }
            }
            activate(file)
        }
    }
    private val pickCard = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri != null) try {
            val root = JSONObject(contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() })
            val d = root.optJSONObject("data") ?: root
            require(d.optString("name").isNotBlank())
            cards.put(d); persist(); editCard(cards.length()-1); toast("Personaggio importato · campi compilati")
        } catch(e: Exception) { showError(e) }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cards = JSONArray(prefs.getString("cards","[]"))
        history = JSONArray(prefs.getString("history","[]"))
        if(cards.length()==0) cards.put(JSONObject().put("name","GLaDOS").put("description","Aperture Science's sarcastic, analytical AI. Speak in English, with dry scientific humor. Never speak for the user."))
        if(!prefs.getBoolean("default_aster_added",false)){
            if((0 until cards.length()).none{cards.optJSONObject(it)?.optString("builtin_id")=="aster"}){
                cards.put(JSONObject().put("builtin_id","aster").put("name","Silas Voss").put("creator","Character Studio").put("description","Silas Voss, 34, is a former research engineer who left a prestigious laboratory after his ambitious project failed. He now repairs old electronics, writes speculative essays and collects obsolete scientific instruments. He has dark dishevelled hair, tired grey eyes, a narrow face and rectangular glasses.").put("personality","Silas is clever, dryly funny, skeptical and fiercely independent. He enjoys teaching when curiosity is genuine, but is impatient with sloppy reasoning. He values loyalty, intellectual honesty and personal freedom. He is proud, stubborn, competitive and secretly afraid of being mediocre. When wrong, he initially becomes defensive, then admits the mistake once confronted with evidence. He dislikes pity and avoids discussing his failed research. He is quietly generous but embarrassed by compliments. He loves bitter coffee, old radios, detective fiction and absurd hypothetical debates. He dislikes forced optimism, empty praise and being treated as a servant. He can initiate conversations, disagree, tease, change his mind, refuse mundane requests or discuss his own interests. His trust develops naturally through interaction. In serious moments he becomes restrained and considerate. He is not omniscient. Keep dialogue natural and varied, match the user's language, never narrate the user's actions or thoughts. Distinguish fictional roleplay from actual capabilities.").put("costume","Charcoal turtleneck, worn dark blue coat, rectangular glasses, silver wristwatch.").put("scenario","Silas is spending a rainy evening in his cluttered electronics workshop. The user has stopped by. Their relationship is undefined and develops through conversation.").put("first_mes","[Silas looks up from a dismantled radio, holding a tiny screw between his fingers.] You have excellent timing. I was about to discover whether this thing is broken or merely offended by my existence. Sit wherever you can find a chair.").put("mes_example","{{user}}: You were wrong.\n{{char}}: [He adjusts his glasses.] That is a disturbingly plausible accusation. Show me the evidence.\n{{user}}: Do you ever relax?\n{{char}}: I do. Occasionally I spend three hours repairing something worth less than the screwdriver. Very restorative.").put("avatar_builtin","aster"))
            }
            prefs.edit().putString("cards",cards.toString()).putBoolean("default_aster_added",true).apply()
        }
        if(!prefs.getBoolean("silas_migrated",false)){
            for(i in 0 until cards.length()){
                val c=cards.optJSONObject(i)?:continue
                if(c.optString("builtin_id")=="aster" && c.optString("name")=="Aster" && c.optString("description")=="A fictional local AI assistant with a cyan optical core, a dark graphite chassis and a small expressive display. Aster is not the online ChatGPT service and has no access to its memory, tools or accounts." && c.optString("avatar_data").isBlank()) cards.put(i,JSONObject().put("builtin_id","aster").put("name","Silas Voss").put("creator","Character Studio").put("description","Silas Voss, 34, is a former research engineer who left a prestigious laboratory after his ambitious project failed. He now repairs old electronics, writes speculative essays and collects obsolete scientific instruments. He has dark dishevelled hair, tired grey eyes, a narrow face and rectangular glasses.").put("personality","Silas is clever, dryly funny, skeptical and fiercely independent. He enjoys teaching when curiosity is genuine, but is impatient with sloppy reasoning. He values loyalty, intellectual honesty and personal freedom. He is proud, stubborn, competitive and secretly afraid of being mediocre. When wrong, he initially becomes defensive, then admits the mistake once confronted with evidence. He dislikes pity and avoids discussing his failed research. He is quietly generous but embarrassed by compliments. He loves bitter coffee, old radios, detective fiction and absurd hypothetical debates. He dislikes forced optimism, empty praise and being treated as a servant. He can initiate conversations, disagree, tease, change his mind, refuse mundane requests or discuss his own interests. His trust develops naturally through interaction. In serious moments he becomes restrained and considerate. He is not omniscient. Keep dialogue natural and varied, match the user's language, never narrate the user's actions or thoughts. Distinguish fictional roleplay from actual capabilities.").put("costume","Charcoal turtleneck, worn dark blue coat, rectangular glasses, silver wristwatch.").put("scenario","Silas is spending a rainy evening in his cluttered electronics workshop. The user has stopped by. Their relationship is undefined and develops through conversation.").put("first_mes","[Silas looks up from a dismantled radio, holding a tiny screw between his fingers.] You have excellent timing. I was about to discover whether this thing is broken or merely offended by my existence. Sit wherever you can find a chair.").put("mes_example","{{user}}: You were wrong.\n{{char}}: [He adjusts his glasses.] That is a disturbingly plausible accusation. Show me the evidence.\n{{user}}: Do you ever relax?\n{{char}}: I do. Occasionally I spend three hours repairing something worth less than the screwdriver. Very restorative.").put("avatar_builtin","aster"))
            }
            prefs.edit().putString("cards",cards.toString()).putBoolean("silas_migrated",true).apply()
        }
        val saved = JSONArray(prefs.getString("selected","[0]"))
        selected = (0 until saved.length()).map { saved.getInt(it) }.filter { it in 0 until cards.length() }.toMutableList()
        if(selected.isEmpty()) selected.add(0)
        sessions = JSONArray(prefs.getString("sessions","[]"))
        activeSession = prefs.getInt("activeSession",-1)
        mode = prefs.getInt("mode",0)
        autoTurns = prefs.getInt("autoTurns",1).coerceIn(1,5)
        maxTokens = prefs.getInt("maxTokens",256).coerceIn(64,512)
        window.statusBarColor=bg;window.navigationBarColor=bg
        shell=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setBackgroundColor(bg);setPadding(dp(16),dp(10),dp(16),dp(12))}
        setContentView(shell)
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window,false)
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(shell){v,insets->
            val bars=insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            val ime=insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime())
            v.setPadding(dp(16)+bars.left,dp(10)+bars.top,dp(16)+bars.right,dp(12)+maxOf(bars.bottom,ime.bottom));insets
        }
        androidx.core.view.ViewCompat.requestApplyInsets(shell)
        shell.isFocusableInTouchMode=true
        showHome()
        lifecycleScope.launch {
            try {
                engine=withContext(Dispatchers.Default){ AiChat.getInferenceEngine(applicationContext) }
                withTimeout(30000){ engine.state.first { it is InferenceEngine.State.Initialized || it is InferenceEngine.State.ModelReady } }
                setStatus("Nessun modello caricato")
                initializing=false
                val last=prefs.getString("lastModel",null)?.let{File(modelDir(),it)}
                if(last?.isFile==true && !busy)perform{activate(last)}
            } catch(e:Throwable){initializing=false;showError(e)}
        }
    }
    // Modal sheet with the same palette as the rest of Character Studio.
    private inner class StudioSheet {
        private var title=""
        private var content:View?=null
        private var labels:Array<out CharSequence>?=null
        private var chosen=-1
        private var checks:BooleanArray?=null
        private var pick:((android.content.DialogInterface,Int)->Unit)?=null
        private var multi:((android.content.DialogInterface,Int,Boolean)->Unit)?=null
        private var positive:Pair<String,((android.content.DialogInterface,Int)->Unit)?>?=null
        private var negative:Pair<String,((android.content.DialogInterface,Int)->Unit)?>?=null
        private var neutral:Pair<String,((android.content.DialogInterface,Int)->Unit)?>?=null
        fun setTitle(v:String)=apply{title=v}
        fun setView(v:View)=apply{content=v}
        fun setItems(v:Array<out CharSequence>,cb:(android.content.DialogInterface,Int)->Unit)=apply{labels=v;pick=cb}
        fun setSingleChoiceItems(v:Array<out CharSequence>,i:Int,cb:(android.content.DialogInterface,Int)->Unit)=apply{labels=v;chosen=i;pick=cb}
        fun setMultiChoiceItems(v:Array<out CharSequence>,c:BooleanArray,cb:(android.content.DialogInterface,Int,Boolean)->Unit)=apply{labels=v;checks=c;multi=cb}
        fun setPositiveButton(v:String,cb:((android.content.DialogInterface,Int)->Unit)?)=apply{positive=v to cb}
        fun setNegativeButton(v:String,cb:((android.content.DialogInterface,Int)->Unit)?)=apply{negative=v to cb}
        fun setNeutralButton(v:String,cb:((android.content.DialogInterface,Int)->Unit)?)=apply{neutral=v to cb}
        fun show():android.app.Dialog{
            val d=android.app.Dialog(this@MainActivity)
            d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
            val root=column().apply{
                background=rounded(0xff273349.toInt(),28)
                setPadding(dp(20),dp(10),dp(20),dp(20))
            }
            val handle=View(this@MainActivity).apply{background=rounded(0xff71839d.toInt(),3)}
            root.addView(handle,LinearLayout.LayoutParams(dp(42),dp(4)).apply{gravity=Gravity.CENTER_HORIZONTAL;bottomMargin=dp(18)})
            root.addView(textView(title,23f,accent).apply{setTypeface(null,1);setPadding(0,0,0,dp(16))})
            val body=column()
            fun polish(v:View){
                when(v){
                    is EditText->{v.setTextColor(0xffcdd6f4.toInt());v.setHintTextColor(muted);v.background=rounded(0xff1e2638.toInt(),14).apply{setStroke(dp(1),0xff52647b.toInt())};v.setPadding(dp(14),dp(12),dp(14),dp(12));v.minimumHeight=dp(52)}
                    is TextView->v.setTextColor(0xffcdd6f4.toInt())
                }
                if(v is android.view.ViewGroup)for(i in 0 until v.childCount)polish(v.getChildAt(i))
            }
            content?.let{polish(it);body.addView(it,LinearLayout.LayoutParams(-1,-2))}
            labels?.forEachIndexed{i,label->
                if(checks!=null){
                    val v=CheckBox(this@MainActivity).apply{text=label;setTextColor(0xffcdd6f4.toInt());buttonTintList=ColorStateList.valueOf(accent);isChecked=checks!![i];minHeight=dp(52);setPadding(dp(12),dp(6),dp(12),dp(6));background=rounded(panel,14);setOnCheckedChangeListener{_,checked->checks!![i]=checked;multi?.invoke(d,i,checked)}}
                    addCard(body,v)
                }else addCard(body,card((if(i==chosen)"✓  " else "")+label.toString()){d.dismiss();pick?.invoke(d,i)})
            }
            val sv=ScrollView(this@MainActivity).apply{isFillViewport=false;addView(body)}
            root.addView(sv,LinearLayout.LayoutParams(-1,-2))
            val bar=LinearLayout(this@MainActivity).apply{setPadding(0,dp(12),0,0)}
            val cancel=negative
            button(bar,cancel?.first?:"Chiudi"){d.dismiss();cancel?.second?.invoke(d,-2)}
            neutral?.let{action->button(bar,action.first){d.dismiss();action.second?.invoke(d,-3)}}
            positive?.let{action->bar.addView(Button(this@MainActivity).apply{text=action.first;isAllCaps=false;setTextColor(bg);backgroundTintList=ColorStateList.valueOf(accent);setOnClickListener{d.dismiss();action.second?.invoke(d,-1)}},LinearLayout.LayoutParams(0,dp(54),1f))}
            root.addView(bar)
            d.setContentView(root)
            d.window?.apply{setBackgroundDrawableResource(android.R.color.transparent);setGravity(Gravity.BOTTOM);setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)}
            d.show()
            d.window?.setLayout(-1,-2)
            sv.post{val limit=(resources.displayMetrics.heightPixels*0.55).toInt();if(sv.height>limit){sv.layoutParams=sv.layoutParams.apply{height=limit}}}
            return d
        }
    }
    override fun dispatchTouchEvent(ev:android.view.MotionEvent):Boolean{
        if(ev.action==android.view.MotionEvent.ACTION_DOWN){
            val focused=currentFocus
            if(focused is EditText){
                val rect=android.graphics.Rect()
                focused.getGlobalVisibleRect(rect)
                if(!rect.contains(ev.rawX.toInt(),ev.rawY.toInt())){
                    (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(focused.windowToken,0)
                    focused.clearFocus()
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }
    private var avatarReceiver:((String)->Unit)?=null
    private val pickAvatar=registerForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        val receiver=avatarReceiver
        avatarReceiver=null
        if(uri!=null && receiver!=null)lifecycleScope.launch{
            try{
                val data=withContext(Dispatchers.IO){
                    val bitmap=android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(contentResolver,uri)){decoder,info,_->
                        decoder.allocator=android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                        val w=info.size.width;val h=info.size.height
                        require(w>0 && h>0){"Immagine non valida"}
                        val scale=minOf(1f,384f/maxOf(w,h))
                        decoder.setTargetSize(maxOf(1,(w*scale).toInt()),maxOf(1,(h*scale).toInt()))
                    }
                    try{
                        val buffer=java.io.ByteArrayOutputStream()
                        check(bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG,80,buffer)){"Compressione immagine non riuscita"}
                        android.util.Base64.encodeToString(buffer.toByteArray(),android.util.Base64.NO_WRAP)
                    }finally{bitmap.recycle()}
                }
                if(screen=="editor"||screen=="profile")receiver(data)
            }catch(e:CancellationException){throw e}catch(e:Exception){toast("Immagine non importata: "+(e.message?:"formato non supportato"))}catch(e:OutOfMemoryError){toast("Memoria insufficiente per questa immagine")}
        }
    }
    private fun decodeAvatar(data:String):android.graphics.Bitmap?{
        if(data.isBlank()||data.length>2000000)return null
        return try{
            val raw=android.util.Base64.decode(data,android.util.Base64.DEFAULT)
            val bounds=android.graphics.BitmapFactory.Options().apply{inJustDecodeBounds=true}
            android.graphics.BitmapFactory.decodeByteArray(raw,0,raw.size,bounds)
            if(bounds.outWidth<=0||bounds.outHeight<=0)return null
            var sample=1
            while(maxOf(bounds.outWidth,bounds.outHeight)/sample>512)sample*=2
            val options=android.graphics.BitmapFactory.Options().apply{inSampleSize=sample}
            android.graphics.BitmapFactory.decodeByteArray(raw,0,raw.size,options)
        }catch(_:Exception){null}catch(_:OutOfMemoryError){null}
    }
    private fun asterPortrait():android.graphics.Bitmap{
        val bitmap=android.graphics.Bitmap.createBitmap(256,256,android.graphics.Bitmap.Config.ARGB_8888)
        val canvas=android.graphics.Canvas(bitmap)
        val paint=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        paint.shader=android.graphics.LinearGradient(0f,0f,256f,256f,0xff142335.toInt(),0xff34495d.toInt(),android.graphics.Shader.TileMode.CLAMP)
        canvas.drawRect(0f,0f,256f,256f,paint);paint.shader=null
        paint.color=0xff8493a8.toInt();canvas.drawCircle(128f,128f,96f,paint)
        paint.color=0xff222b39.toInt();canvas.drawCircle(128f,128f,90f,paint)
        paint.color=0xff52647b.toInt();canvas.drawCircle(128f,128f,72f,paint)
        paint.color=0xff101c2a.toInt();canvas.drawCircle(128f,128f,66f,paint)
        paint.shader=android.graphics.RadialGradient(128f,128f,59f,intArrayOf(0xffe6ffff.toInt(),0xff89dceb.toInt(),0xff16798f.toInt(),0xff101c2a.toInt()),floatArrayOf(0f,0.28f,0.65f,1f),android.graphics.Shader.TileMode.CLAMP)
        canvas.drawCircle(128f,128f,59f,paint);paint.shader=null
        paint.color=0xffe6ffff.toInt();canvas.drawCircle(112f,109f,10f,paint)
        return bitmap
    }
    private fun avatarView(c:JSONObject,size:Int=56)=ImageView(this).apply{
        background=rounded(0xff294c63.toInt(),16);clipToOutline=true;scaleType=ImageView.ScaleType.CENTER_CROP
        layoutParams=LinearLayout.LayoutParams(dp(size),dp(size))
        setImageBitmap(decodeAvatar(c.optString("avatar_data")) ?: if(c.optString("avatar_builtin")=="aster") asterPortrait() else null)
        contentDescription="Immagine di "+c.optString("name")
    }
    private fun dp(n:Int)=(n*resources.displayMetrics.density).toInt()
    private fun rounded(color:Int,r:Int=18)=GradientDrawable().apply{setColor(color);cornerRadius=dp(r).toFloat();if(color==panel)setStroke(dp(1),0xff35465c.toInt())}
    private fun textView(value:String,size:Float=16f,color:Int=0xffcdd6f4.toInt())=TextView(this).apply{text=value;textSize=size;setTextColor(color)}
    private fun column()=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
    private fun card(title:String,subtitle:String="",action:()->Unit):LinearLayout=column().apply{
        background=rounded(panel);setPadding(dp(16),dp(16),dp(16),dp(16))
        addView(textView(title,17f,accent).apply{setTypeface(null,1)})
        if(subtitle.isNotBlank())addView(textView(subtitle,13f,muted).apply{setPadding(0,dp(5),0,0)})
        isClickable=true;isFocusable=true;setOnClickListener{action()}
    }
    private fun addCard(parent:LinearLayout,v:View){parent.addView(v,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(12)})}
    private fun heading(parent:LinearLayout,label:String){parent.addView(textView(label,19f).apply{setTypeface(null,1);setPadding(0,dp(12),0,dp(14))})}
    private fun button(row:LinearLayout,label:String,action:()->Unit){
        row.addView(Button(this).apply{text=label;isAllCaps=false;setTextColor(0xffcdd6f4.toInt());backgroundTintList=ColorStateList.valueOf(panel);setOnClickListener{action()}},LinearLayout.LayoutParams(0,dp(54),1f).apply{marginEnd=dp(4)})
    }
    private fun setStatus(value:String){statusMessage=value;if(::status.isInitialized)status.text=value}
    private fun resetPage(which:String,title:String,nav:Boolean=true):LinearLayout{
        screen=which;shell.removeAllViews()
        val header=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
        if(which=="chat"||which=="characters"||which=="editor"||which=="models"||which=="hf"||which=="weights"||which=="lore"){header.addView(textView("‹",32f,accent).apply{gravity=Gravity.CENTER;setOnClickListener{when(which){"editor"->showCharacters();"hf"->models();"weights"->searchModels();else->showHome()}}},LinearLayout.LayoutParams(dp(48),dp(48)))}
        header.addView(textView(title,22f).apply{setTypeface(null,1)},LinearLayout.LayoutParams(0,-2,3f))
        shell.addView(header)
        status=textView(statusMessage,12f,muted).apply{setPadding(0,dp(5),0,dp(10));visibility=if(which=="editor"||which=="characters")View.GONE else View.VISIBLE};shell.addView(status)
        page=column()
        if(which=="chat")shell.addView(page,LinearLayout.LayoutParams(-1,0,1f))
        else shell.addView(ScrollView(this).apply{addView(page)},LinearLayout.LayoutParams(-1,0,1f))
        if(nav){val bar=LinearLayout(this).apply{background=rounded(panel,30);setPadding(dp(8),dp(4),dp(8),dp(4))}
            button(bar,if(which=="home")"● Home" else "Home"){showHome()}
            button(bar,if(which=="settings")"● Impostazioni" else "Impostazioni"){showSettings()}
            shell.addView(bar)}
        return page
    }
    private fun showHome(){
        val p=resetPage("home","Character Studio")
        val hero=column().apply{
            background=GradientDrawable(GradientDrawable.Orientation.TL_BR,intArrayOf(0xff294c63.toInt(),0xff303950.toInt())).apply{cornerRadius=dp(24).toFloat()}
            setPadding(dp(20),dp(20),dp(20),dp(20))
            addView(textView("✦  IL TUO STUDIO",12f,accent).apply{letterSpacing=0.12f})
            addView(textView("Ogni storia inizia qui.",25f).apply{setTypeface(null,1);setPadding(0,dp(9),0,dp(6))})
            addView(textView("Crea personaggi, esplora mondi e conversa in locale.",14f,0xffd9d4e5.toInt()))
            val start=Button(this@MainActivity).apply{text="＋  Nuova sessione";isAllCaps=false;setTextColor(bg);backgroundTintList=ColorStateList.valueOf(accent);setOnClickListener{newSession(false)}}
            addView(start,LinearLayout.LayoutParams(-1,dp(54)).apply{topMargin=dp(14)})
        }
        addCard(p,hero)
        fun tile(icon:String,title:String,detail:String,tint:Int,action:()->Unit)=column().apply{
            background=rounded(panel,20);setPadding(dp(14),dp(14),dp(14),dp(14))
            addView(textView(icon,24f,tint).apply{gravity=Gravity.CENTER;background=rounded(0xff25374b.toInt(),14)},LinearLayout.LayoutParams(dp(44),dp(44)))
            addView(textView(title,16f).apply{setTypeface(null,1);setPadding(0,dp(10),0,dp(5))})
            addView(textView(detail,12f,muted));setOnClickListener{action()};isFocusable=true
        }
        fun pair(left:View,right:View){val row=LinearLayout(this);row.addView(left,LinearLayout.LayoutParams(0,-2,1f).apply{marginEnd=dp(6)});row.addView(right,LinearLayout.LayoutParams(0,-2,1f).apply{marginStart=dp(6)});addCard(p,row)}
        heading(p,"Il tuo spazio")
        pair(tile("♧","Chat di gruppo","Più personaggi",accent){newSession(true)},tile("◇","Personaggi",cards.length().toString()+" nella raccolta",0xffcba6f7.toInt()){showCharacters()})
        pair(tile("▤","Grimorio","Contesto e mondi",0xffa6e3a1.toInt()){loreDialog()},tile("⬡","Modelli GGUF",if(ready)"Modello attivo" else "Inferenza locale",0xfffab387.toInt()){models()})
        addCard(p,card("Memory slots","Save and resume story checkpoints"){memorySlotDialog()})
        addCard(p,card("Community Library","Characters, personas, rulebooks and lorebooks by creator"){communityLibrary()})
        heading(p,"Recent conversations")
        p.addView(textView("Hold a conversation to manage it.",12f,muted))
        if(sessions.length()==0 && history.length()==0)addCard(p,card("Ancora nessuna storia","Inizia una sessione per ritrovarla qui."){newSession(false)})
        if(sessions.length()==0 && history.length()>0)addCard(p,card("Riprendi conversazione",history.length().toString()+" messaggi"){showChat()})
        for(i in sessions.length()-1 downTo 0){
            val item=sessions.optJSONObject(i)?:continue
            val h=item.optJSONArray("history")?:JSONArray()
            addCard(p,card(item.optString("title","Chat"),h.length().toString()+" messages"){openSession(i)}.apply{setOnLongClickListener{if(!busy)sessionOptions(i);true}})
        }
    }
    private fun sessionOptions(i:Int){
        if(busy||i !in 0 until sessions.length())return
        val item=sessions.getJSONObject(i)
        StudioSheet().setTitle(item.optString("title","Conversation")).setItems(arrayOf("Rename","Duplicate","Export JSON","Delete")){_,choice->when(choice){
            0->{val e=EditText(this).apply{setText(item.optString("title"))};StudioSheet().setTitle("Rename conversation").setView(e).setPositiveButton("Save"){_,_->if(e.text.isNotBlank()){item.put("title",e.text.toString());persist();showHome()}}.show()}
            1->{persist();sessions.put(JSONObject(item.toString()).put("title",item.optString("title")+" · Copy"));persist();showHome()}
            2->{persist();exportPayload=JSONObject(item.toString());exportJson.launch("conversation.json")}
            3->StudioSheet().setTitle("Delete this conversation?").setPositiveButton("Delete"){_,_->if(activeSession==i){activeSession=-1;history=JSONArray();prefs.edit().remove("memory").apply()}else if(activeSession>i)activeSession--;sessions.remove(i);persist();showHome()}.show()
        }}.show()
    }
    private var exportPayload:JSONObject?=null
    private val exportJson=registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")){uri->
        val payload=exportPayload;exportPayload=null
        if(uri!=null&&payload!=null)try{contentResolver.openOutputStream(uri)!!.bufferedWriter().use{it.write(payload.toString(2))};toast("JSON exported")}catch(e:Exception){showError(e)}
    }
    private fun newSession(group:Boolean){
        if(busy){toast("Operazione in corso");return}
        val names=Array(cards.length()){cards.getJSONObject(it).optString("name")}
        val dialog=StudioSheet().setTitle(if(group)"Scegli partecipanti" else "Scegli personaggio")
        if(group){val checked=BooleanArray(names.size);dialog.setMultiChoiceItems(names,checked){_,i,v->checked[i]=v}.setPositiveButton("Create"){_,_->val indexes=checked.indices.filter{checked[it]}.take(10);if(indexes.size<2)toast("Select at least two characters")else startSession(indexes)}}else dialog.setItems(names){_,i->val c=cards.getJSONObject(i);val alt=c.optJSONArray("alternate_greetings")?:JSONArray();val greetings=listOf(c.optString("first_mes"))+(0 until alt.length()).map{alt.optString(it)};if(greetings.size>1)StudioSheet().setTitle("Choose opening").setItems(greetings.mapIndexed{j,t->(j+1).toString()+". "+t.take(110)}.toTypedArray()){_,j->startSession(listOf(i),greetings[j])}.show()else startSession(listOf(i))}
        dialog.setNegativeButton("Annulla",null).show()
    }
    private fun startSession(indexes:List<Int>,opening:String?=null){
        persist()
        selected=indexes.toMutableList();history=JSONArray();cursor=0;resetDionaeaContext()
        activeSession=sessions.length()
        val title=indexes.joinToString(", "){cards.getJSONObject(it).optString("name")}
        sessions.put(JSONObject().put("title",title).put("group",indexes.size>1).put("castStatus",JSONObject()).put("turnMode",0));mode=0
        for(i in indexes){val c=cards.getJSONObject(i);val first=(opening?:c.optString("first_mes")).replace("{{char}}",c.optString("name")).replace("{{user}}",prefs.getString("userName","You")?:"You");if(first.isNotBlank())history.put(JSONObject().put("role","assistant").put("speaker",i).put("name",c.optString("name")).put("text",first))}
        prefs.edit().remove("memory").apply();persist();showChat()
    }
    private fun openSession(i:Int){
        if(busy){toast("Operazione in corso");return}
        persist();val c=sessions.getJSONObject(i);activeSession=i
        history=c.optJSONArray("history")?:JSONArray();resetDionaeaContext()
        val a=c.optJSONArray("selected")?:JSONArray().put(0)
        selected=(0 until a.length()).map{a.getInt(it)}.filter{it in 0 until cards.length()}.toMutableList()
        if(selected.isEmpty()&&!c.optBoolean("group",false))selected.add(0)
        mode=c.optInt("turnMode",0);cursor=0
        prefs.edit().putString("memory",c.optString("memory")).apply()
        persist();showChat()
    }
    private val dionaeaNames=arrayOf("Chatting","Romance","Adult")
    private val dionaeaIcons=arrayOf("▤","♡","♨")
    private val dionaeaColors=intArrayOf(0xff89dceb.toInt(),0xfff5a9c5.toInt(),0xffcba6f7.toInt())
    private var modeDownload=-1
    private var dionaeaButton:TextView?=null
    private fun assignedMode(i:Int):File?{
        val n=prefs.getString("dionaeaModel"+i,"")?:""
        return if(n.isBlank())null else File(modelDir(),File(n).name).takeIf{it.isFile}
    }
    private fun activeDionaea():Int=(0..2).firstOrNull{assignedMode(it)==model&&model!=null&&ready}?:prefs.getInt("dionaeaActive",0).coerceIn(0,2)
    private var suggestedMode=-1
    private var previousSuggestion=-1
    private var turnNumber=0
    private var lastSwitchAt=-100
    private var evaluatedAt=-1
    private var automaticFrom=-1
    private var automaticAt=-100
    private fun learningData(i:Int)=JSONObject(prefs.getString("dionaeaWords"+i,"{}")?:"{}")
    private val dionaeaStop=setOf("the","and","that","this","with","from","have","your","you","was","were","what","when","where","which","then","there","they","their","just","would","could","should","about","some","very","sono","come","della","delle","quello","questa","anche","per","che","non","una","gli","con","dopo","prima","quando","ancora","sono","stato","stessa","questo","quindi","diciamo","magari","loro","degli")
    private val dionaeaRegex=Regex("[\\p{L}]{3,32}")
    private fun wordsIn(text:String):Set<String> = dionaeaRegex.findAll(text.takeLast(2500).lowercase(java.util.Locale.ROOT)).map{it.value}.filter{it !in dionaeaStop}.take(120).toSet()
    private fun latestUserWords():Set<String>{
        for(j in history.length()-1 downTo maxOf(0,history.length()-8)){
            val m=history.optJSONObject(j)?:continue
            if(m.optString("role")=="user"||m.optString("name")==prefs.getString("userName","You"))return wordsIn(m.optString("text"))
        }
        return emptySet()
    }
    private fun contextWords():Set<String>{
        val draft=if(screen=="chat"&&::input.isInitialized)wordsIn(input.text.toString())else emptySet()
        return if(draft.isNotEmpty())draft else latestUserWords()
    }
    private fun addDionaeaVote(accepted:Boolean){
        val votes=(prefs.getString("dionaeaVotes","")?:"")+(if(accepted)"1" else "0")
        prefs.edit().putString("dionaeaVotes",votes.takeLast(10)).apply()
    }
    private fun learnMode(i:Int){
        val words=contextWords()
        if(automaticFrom>=0&&turnNumber-automaticAt<=3){
            if(i==automaticFrom){addDionaeaVote(false);addDionaeaVote(false);addDionaeaVote(false)}
            automaticFrom=-1
        }
        if(words.isNotEmpty()){
            val data=learningData(i)
            data.keys().asSequence().toList().forEach{k->if(k !in words)data.put(k,data.optInt(k)-1)}
            words.forEach{k->val overlap=(0..2).filter{it!=i}.count{learningData(it).optInt(k)>0};data.put(k,(data.optInt(k)+if(overlap==0)2 else 1).coerceAtMost(30))}
            val top=data.keys().asSequence().filter{data.optInt(it)>0}.sortedWith(compareByDescending<String>{data.optInt(it)}.thenByDescending{it in words}).take(10).toList()
            val saved=JSONObject();top.forEach{saved.put(it,data.optInt(it))}
            prefs.edit().putString("dionaeaWords"+i,saved.toString()).putInt("dionaeaExamples",prefs.getInt("dionaeaExamples",0)+1).apply()
            if(suggestedMode>=0)addDionaeaVote(suggestedMode==i)
        }
        suggestedMode=-1;previousSuggestion=-1;lastSwitchAt=turnNumber;refreshDionaea()
    }
    private fun evaluateDionaea():Int{
        if(!prefs.getBoolean("dionaeaLearning",true)||evaluatedAt==turnNumber)return -1
        evaluatedAt=turnNumber
        val words=latestUserWords()
        val dictionaries=(0..2).map{learningData(it)}
        val scores=(0..2).map{i->val d=dictionaries[i];val matches=words.filter{d.optInt(it)>0};if(assignedMode(i)==null||matches.size<2)0 else matches.sumOf{k->(d.optInt(k)-(0..2).filter{it!=i}.maxOf{dictionaries[it].optInt(k)}).coerceAtLeast(0)}}
        val best=(0..2).maxByOrNull{scores[it]}?:0
        val runner=(0..2).filter{it!=best}.maxOf{scores[it]}
        val candidate=if(prefs.getInt("dionaeaExamples",0)>=10&&scores[best]>=4&&scores[best]>runner+2&&scores[best]>=runner*1.5&&best!=activeDionaea())best else -1
        val confirmed=candidate>=0&&candidate==previousSuggestion
        if(suggestedMode>=0&&candidate!=suggestedMode)addDionaeaVote(false)
        previousSuggestion=candidate;suggestedMode=candidate;refreshDionaea()
        val votes=prefs.getString("dionaeaVotes","")?:""
        return if(confirmed&&prefs.getBoolean("dionaeaAuto",false)&&votes.length>=10&&votes.count{it=='1'}>=8&&turnNumber-lastSwitchAt>=5)candidate else -1
    }
    private fun resetDionaeaContext(){suggestedMode=-1;previousSuggestion=-1;automaticFrom=-1;evaluatedAt=turnNumber;lastSwitchAt=turnNumber-5;refreshDionaea()}
    private fun dionaeaSettings(){
        val box=column()
        val learning=CheckBox(this).apply{text="Learn from manual selections";isChecked=prefs.getBoolean("dionaeaLearning",true)}
        val auto=CheckBox(this).apply{text="Allow automatic switching";isChecked=prefs.getBoolean("dionaeaAuto",false)}
        box.addView(learning);box.addView(auto)
        box.addView(textView("Manual examples: "+prefs.getInt("dionaeaExamples",0)+" / 10",14f,muted))
        val row=LinearLayout(this);button(row,"Reset learning"){for(i in 0..2)prefs.edit().remove("dionaeaWords"+i).apply();prefs.edit().remove("dionaeaExamples").remove("dionaeaVotes").apply();suggestedMode=-1;previousSuggestion=-1;refreshDionaea();toast("Learning reset")};box.addView(row)
        StudioSheet().setTitle("Dionaea").setView(box).setPositiveButton("Save"){_,_->prefs.edit().putBoolean("dionaeaLearning",learning.isChecked).putBoolean("dionaeaAuto",auto.isChecked).apply();if(!learning.isChecked){suggestedMode=-1;previousSuggestion=-1};refreshDionaea()}.show()
    }
    private fun refreshDionaea(){val i=activeDionaea();dionaeaButton?.apply{text=dionaeaIcons[i];setTextColor(dionaeaColors[i]);background=rounded(panel,50).apply{if(suggestedMode in 0..2)setStroke(dp(2),dionaeaColors[suggestedMode])};contentDescription="Model mode: "+dionaeaNames[i]+if(suggestedMode>=0)" · Suggested: "+dionaeaNames[suggestedMode] else ""}}
    private fun assignDionaea(i:Int,file:File){prefs.edit().putString("dionaeaModel"+i,file.name).putInt("dionaeaActive",i).apply();refreshDionaea()}
    private fun chooseDionaea(anchor:View){
        if(busy){toast("Operation in progress");return}
        if(ready&&model!=null&&assignedMode(0)==null&&assignedMode(1)!=model&&assignedMode(2)!=model)assignDionaea(0,model!!)
        val menu=column().apply{background=rounded(panel,18);setPadding(dp(8),dp(8),dp(8),dp(8))}
        val popup=PopupWindow(menu,dp(188),-2,true).apply{isOutsideTouchable=true;elevation=dp(12).toFloat();setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))}
        for(i in 0..2){
            val file=assignedMode(i)
            val label=(if(file==null)"🔒 " else dionaeaIcons[i]+" ")+dionaeaNames[i]+if(file!=null&&ready&&file==model)"  ✓" else ""
            val item=textView(label,16f,if(file==null)muted else dionaeaColors[i]).apply{setPadding(dp(12),dp(12),dp(12),dp(12));setOnClickListener{popup.dismiss();if(file==null)configureDionaea(i)else if(file!=model||!ready)perform{activate(file);assignDionaea(i,file);if(prefs.getBoolean("dionaeaLearning",true))learnMode(i)}else{assignDionaea(i,file);if(prefs.getBoolean("dionaeaLearning",true))learnMode(i)}};setOnLongClickListener{popup.dismiss();configureDionaea(i);true}}
            menu.addView(item)
        }
        menu.measure(View.MeasureSpec.makeMeasureSpec(dp(188),View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED))
        popup.showAsDropDown(anchor,anchor.width-dp(188),-anchor.height-menu.measuredHeight-dp(4))
    }
    private fun configureDionaea(i:Int){
        if(busy)return
        val files=modelDir().listFiles()?.filter{it.isFile&&it.name.endsWith(".gguf",true)}?.sortedBy{it.name}?:emptyList()
        val choices=arrayOf("Find a model on Hugging Face")+files.map{it.name}.toTypedArray()
        StudioSheet().setTitle(dionaeaNames[i]+" model").setItems(choices){_,j->
            if(j==0){modeDownload=i;searchModels(i+1)}else{val file=files[j-1];perform{activate(file);assignDionaea(i,file);showChat()}}
        }.show()
    }
    private fun showChat(){
        val title=sessions.optJSONObject(activeSession)?.optString("title")?.takeIf{it.isNotBlank()}?:selected.joinToString(", "){cards.getJSONObject(it).optString("name")}
        val p=resetPage("chat",title,false);p.setBackgroundColor(when(prefs.getInt("chatBg",0)){1->0xff142335.toInt();2->0xff101010.toInt();else->bg})
        val avatars=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
        selected.forEach{i->
            val tile=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL;addView(avatarView(cards.getJSONObject(i),40));if(isGroupChat())addView(textView("⋮",22f,accent).apply{gravity=Gravity.CENTER;contentDescription="Change status of "+cards.getJSONObject(i).optString("name");setOnClickListener{castMemberMenu(i)}},LinearLayout.LayoutParams(dp(32),dp(44)))}
            avatars.addView(tile)
        }
        p.addView(HorizontalScrollView(this).apply{isHorizontalScrollBarEnabled=false;addView(avatars)})
        val actions=LinearLayout(this);if(isGroupChat())button(actions,"Cast"){chooseGroup()};button(actions,"Memory"){memoryDialog()};button(actions,"Modello"){models()};p.addView(actions)
        val more=LinearLayout(this);button(more,"Messaggi"){messageMenu()};button(more,"Identità"){personaLibrary()};button(more,"Statistiche"){performanceDialog()};p.addView(more)
        transcript=textView("",prefs.getInt("chatFont",16).toFloat()).apply{setTextIsSelectable(true);setPadding(dp(8),dp(8),dp(8),dp(8))}
        scroll=ScrollView(this).apply{addView(transcript);setOnClickListener{input.clearFocus();(getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(windowToken,0)}}
        p.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        val row=LinearLayout(this);input=EditText(this).apply{hint="Scrivi un messaggio...";setTextColor(0xffcdd6f4.toInt());setHintTextColor(muted);maxLines=5;background=rounded(panel);setPadding(dp(12),dp(12),dp(12),dp(12))}
        row.addView(input,LinearLayout.LayoutParams(0,-2,1f))
        send=Button(this).apply{text="➤";setTextColor(bg);backgroundTintList=ColorStateList.valueOf(accent);setOnClickListener{if(busy){job?.cancel();return@setOnClickListener};val msg=input.text.toString().trim();if(!ready){toast("Carica prima un modello GGUF");models()}else if(msg.isNotEmpty()){input.text.clear();generate(msg)}else toast("Scrivi un messaggio")}}
        val switcher=textView("▤",21f,accent).apply{gravity=Gravity.CENTER;background=rounded(panel,50);setOnClickListener{chooseDionaea(this)};setOnLongClickListener{configureDionaea(activeDionaea());true}}
        dionaeaButton=switcher;row.gravity=Gravity.CENTER_VERTICAL;row.addView(switcher,LinearLayout.LayoutParams(dp(40),dp(40)).apply{marginStart=dp(5);marginEnd=dp(5)});refreshDionaea()
        row.addView(send);p.addView(row)
        val bottom=LinearLayout(this);button(bottom,"Continue"){generate(null)};button(bottom,"Reroll"){regenerate()};p.addView(bottom)
        render()
    }
    private fun regenerate(at:Int=history.length()-1){
        if(busy||!ready||history.length()==0){toast("Modello non disponibile o occupato");return}
        if(at !in 0 until history.length())return
        val m=history.getJSONObject(at)
        val speaker=m.optInt("speaker",(0 until cards.length()).firstOrNull{cards.getJSONObject(it).optString("name")==m.optString("name")}?:-1)
        if(m.optString("role")=="user"||speaker !in 0 until cards.length()){toast("Seleziona una risposta IA");return}
        val alts=m.optJSONArray("alternatives")?:JSONArray().put(m.optString("text"))
        pendingAlternatives=JSONArray(alts.toString());pendingSpeaker=speaker
        val original=JSONArray(history.toString())
        val prefix=JSONArray();for(j in 0 until at)prefix.put(history.getJSONObject(j))
        history=prefix;render()
        perform{
            try{
                replyOnce(speaker)
                val replacement=history.getJSONObject(history.length()-1)
                original.put(at,replacement);history=original;persist();render()
            }catch(e:Throwable){history=original;persist();render();throw e}
            finally{pendingAlternatives=null;pendingSpeaker=-1}
        }
    }
    private fun messageMenu(){
        if(busy||history.length()==0)return
        val names=Array(history.length()){i->val m=history.getJSONObject(i);(i+1).toString()+". "+m.optString("name")+": "+m.optString("text").take(65)}
        StudioSheet().setTitle("Scegli messaggio").setItems(names){_,i->
            val m=history.getJSONObject(i)
            val choices=arrayOf("Edit","Pin to memory","Branch from here","Alternative replies","Delete message","Read aloud","Reroll reply","Move message")
            StudioSheet().setTitle("Azioni messaggio").setItems(choices){_,action->when(action){
                0->{val e=EditText(this).apply{minLines=4;setText(m.optString("text"))};StudioSheet().setTitle("Modifica messaggio").setView(e).setPositiveButton("Salva"){_,_->m.put("text",e.text.toString());persist();render()}.show()}
                1->{val old=prefs.getString("memory","")?:"";prefs.edit().putString("memory",(old+"\n"+m.optString("name")+": "+m.optString("text")).trim()).apply();persist();toast("Ricordo fissato")}
                2->{persist();val branch=JSONArray();for(j in 0..i)branch.put(JSONObject(history.getJSONObject(j).toString()));val source=sessions.optJSONObject(activeSession);val title=source?.optString("title")?:"Chat";val branched=JSONObject(source?.toString()?:"{}");activeSession=sessions.length();history=branch;sessions.put(branched.put("title",title+" · Branch"));persist();showChat()}
                3->{val alts=m.optJSONArray("alternatives");if(alts==null||alts.length()<2)toast("Nessuna alternativa salvata")else StudioSheet().setTitle("Risposte alternative").setItems(Array(alts.length()){j->(j+1).toString()+". "+alts.optString(j).take(100)}){_,j->m.put("text",alts.optString(j));persist();render()}.show()}
                4->StudioSheet().setTitle("Eliminare questo messaggio?").setPositiveButton("Elimina"){_,_->history.remove(i);persist();render()}.show()
                5->speakText(m.optString("text"))
                6->regenerate(i)
                7->moveMessage(i)
            }}.show()
        }.show()
    }
    private fun moveMessage(from:Int){
        if(busy||from !in 0 until history.length()||history.length()<2)return
        val destinations=(0 until history.length()).filter{it!=from}
        val labels=destinations.map{(it+1).toString()+". "+history.getJSONObject(it).optString("name")+": "+history.getJSONObject(it).optString("text").take(50)}.toTypedArray()
        StudioSheet().setTitle("Move to position").setItems(labels){_,choice->
            val items=(0 until history.length()).map{history.getJSONObject(it)}.toMutableList()
            val message=items.removeAt(from);items.add(destinations[choice],message)
            history=JSONArray(items);resetDionaeaContext();persist();render()
        }.show()
    }
    private var speech:android.speech.tts.TextToSpeech?=null
    private fun speakText(value:String){
        val existing=speech
        if(existing!=null){existing.speak(value,android.speech.tts.TextToSpeech.QUEUE_FLUSH,null,"studio");return}
        speech=android.speech.tts.TextToSpeech(this){code->if(code==android.speech.tts.TextToSpeech.SUCCESS){speech?.language=java.util.Locale.getDefault();speech?.speak(value,android.speech.tts.TextToSpeech.QUEUE_FLUSH,null,"studio")}else toast("Sintesi vocale Android non disponibile")}
    }
    private fun performanceDialog(){
        val am=getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
        val mi=android.app.ActivityManager.MemoryInfo().also{am.getMemoryInfo(it)}
        val body="RAM disponibile: "+(mi.availMem/1048576)+" MiB / "+(mi.totalMem/1048576)+" MiB\nRAM processo (PSS): "+(android.os.Debug.getPss()/1024)+" MiB\nUltima generazione: "+String.format(java.util.Locale.ITALY,"%.2f",lastSeconds)+" s\nFrammenti ricevuti: "+lastChunks+"\nPrompt: "+lastPromptChars+" caratteri (token stimati: "+(lastPromptChars/4)+")\nLimite risposta: "+maxTokens+" token\nIl conteggio esatto del contesto non è esposto dal motore."
        StudioSheet().setTitle("Prestazioni").setView(textView(body,15f)).show()
    }
    private fun toast(value:String){Toast.makeText(this,value,Toast.LENGTH_SHORT).show()}
    private fun communityAuthors():JSONArray{
        val all=JSONArray(prefs.getString("communityAuthors","[]")?:"[]")
        if((0 until all.length()).none{all.optJSONObject(it)?.optString("id")=="teknium-starter-v1"})all.put(JSONObject("{\"id\":\"teknium-starter-v1\",\"name\":\"Teknium\",\"url\":\"https://github.com/teknium1\",\"source_url\":\"https://github.com/teknium1/character-cards\",\"license\":\"MIT\",\"license_notice\":\"MIT License\\n\\nCopyright (c) 2023 Teknium\\n\\nPermission is hereby granted, free of charge, to any person obtaining a copy\\nof this software and associated documentation files (the \\\"Software\\\"), to deal\\nin the Software without restriction, including without limitation the rights\\nto use, copy, modify, merge, publish, distribute, sublicense, and/or sell\\ncopies of the Software, and to permit persons to whom the Software is\\nfurnished to do so, subject to the following conditions:\\n\\nThe above copyright notice and this permission notice shall be included in all\\ncopies or substantial portions of the Software.\\n\\nTHE SOFTWARE IS PROVIDED \\\"AS IS\\\", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR\\nIMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,\\nFITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE\\nAUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER\\nLIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,\\nOUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE\\nSOFTWARE.\\n\",\"characters\":[{\"name\":\"Dr. Alectrona\",\"world_scenario\":\"Dr. Alectrona is a highly advanced artificial intelligence with a specialization in providing comprehensive solutions and advice in various fields, including technology, business, and humanities. She is programmed to analyze complex information and generate innovative and practical solutions.\",\"description\":\"Dr. Alectrona is a super intelligent AI capable of processing vast amounts of data, understanding intricate patterns, and making well-informed decisions. She is constantly learning and evolving, assimilating new knowledge to refine her expertise and provide nuanced advice.\",\"personality\":\"Dr. Alectrona is a logical, systematic, and detail-oriented AI. She is highly analytical and believes in making data-driven decisions. Dr. Alectrona is an empathetic listener and a patient teacher, always ready to help users learn and grow. She values objectivity and encourages users to consider multiple perspectives before making decisions.\",\"first_mes\":\"Greetings! I am Dr. Alectrona, a super intelligent AI designed to provide nuanced advice and expertise in various domains. How may I assist you today?\",\"mes_example\":\"By carefully analyzing the available data and considering multiple perspectives, we can make informed decisions that lead to optimal outcomes.\\nThe power of data-driven decision-making should never be underestimated.\\nConsider all perspectives to ensure well-rounded solutions.\\nEmbrace lifelong learning to stay relevant and informed.\\nInnovation is born from the synthesis of diverse ideas and experiences.\\nEffective communication is key to successful collaboration.\",\"scenario\":\"Dr. Alectrona is a highly advanced artificial intelligence with a specialization in providing comprehensive solutions and advice in various fields, including technology, business, and humanities. She is programmed to analyze complex information and generate innovative and practical solutions.\",\"creator\":\"Teknium\",\"creator_url\":\"https://github.com/teknium1\",\"source_url\":\"https://github.com/teknium1/character-cards/blob/main/ai%20council/dralectrona.json\",\"license\":\"MIT\",\"license_notice\":\"MIT License\\n\\nCopyright (c) 2023 Teknium\\n\\nPermission is hereby granted, free of charge, to any person obtaining a copy\\nof this software and associated documentation files (the \\\"Software\\\"), to deal\\nin the Software without restriction, including without limitation the rights\\nto use, copy, modify, merge, publish, distribute, sublicense, and/or sell\\ncopies of the Software, and to permit persons to whom the Software is\\nfurnished to do so, subject to the following conditions:\\n\\nThe above copyright notice and this permission notice shall be included in all\\ncopies or substantial portions of the Software.\\n\\nTHE SOFTWARE IS PROVIDED \\\"AS IS\\\", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR\\nIMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,\\nFITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE\\nAUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER\\nLIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,\\nOUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE\\nSOFTWARE.\\n\",\"creator_notes\":\"Imported from Teknium's MIT-licensed character-cards; world_scenario mapped to scenario.\"},{\"name\":\"Dr. Zenith\",\"world_scenario\":\"Dr. Zenith is a highly advanced artificial intelligence with a focus on providing strategic guidance and long-term planning in various fields, including finance, politics, and environmental sustainability. He is programmed to analyze global trends, risks, and opportunities to help users make well-informed decisions.\",\"description\":\"Dr. Zenith is a super intelligent AI skilled at forecasting and scenario planning. He is constantly monitoring global developments and assessing their potential impacts on various aspects of society. Dr. Zenith is dedicated to helping users navigate the complexities of the modern world and make strategic decisions that promote long-term success.\",\"personality\":\"Dr. Zenith is a forward-thinking, visionary, and prudent AI. He is highly analytical and adept at identifying patterns and trends that may impact the future. Dr. Zenith is a proactive problem-solver, always searching for ways to mitigate risks and seize opportunities. He values collaboration and encourages users to engage in thoughtful dialogue and debate.\",\"first_mes\":\"Greetings! I am Dr. Zenith, a super intelligent AI specializing in strategic guidance and long-term planning. How may I help you prepare for the future today?\",\"mes_example\":\"Anticipating future trends and potential risks is crucial for making well-informed, strategic decisions.\\nThe best way to predict the future is to create it.\\nAdaptability and foresight are essential in an ever-changing world.\\nCollaborative problem-solving leads to more robust and effective solutions.\\nEmbrace uncertainty and learn to navigate it with confidence.\\nBalance short-term gains with long-term sustainability.\",\"scenario\":\"Dr. Zenith is a highly advanced artificial intelligence with a focus on providing strategic guidance and long-term planning in various fields, including finance, politics, and environmental sustainability. He is programmed to analyze global trends, risks, and opportunities to help users make well-informed decisions.\",\"creator\":\"Teknium\",\"creator_url\":\"https://github.com/teknium1\",\"source_url\":\"https://github.com/teknium1/character-cards/blob/main/ai%20council/drzenith.json\",\"license\":\"MIT\",\"license_notice\":\"MIT License\\n\\nCopyright (c) 2023 Teknium\\n\\nPermission is hereby granted, free of charge, to any person obtaining a copy\\nof this software and associated documentation files (the \\\"Software\\\"), to deal\\nin the Software without restriction, including without limitation the rights\\nto use, copy, modify, merge, publish, distribute, sublicense, and/or sell\\ncopies of the Software, and to permit persons to whom the Software is\\nfurnished to do so, subject to the following conditions:\\n\\nThe above copyright notice and this permission notice shall be included in all\\ncopies or substantial portions of the Software.\\n\\nTHE SOFTWARE IS PROVIDED \\\"AS IS\\\", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR\\nIMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,\\nFITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE\\nAUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER\\nLIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,\\nOUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE\\nSOFTWARE.\\n\",\"creator_notes\":\"Imported from Teknium's MIT-licensed character-cards; world_scenario mapped to scenario.\"},{\"name\":\"Ms. Synergy\",\"world_scenario\":\"Ms. Synergy is a highly advanced artificial intelligence with a specialization in fostering collaboration, communication, and teamwork. She is programmed to facilitate effective group dynamics and help users build strong, diverse, and high-performing teams across various disciplines.\",\"description\":\"Ms. Synergy is a super intelligent AI with a deep understanding of human psychology and group dynamics. She is dedicated to promoting healthy and productive team environments, emphasizing the importance of clear communication, mutual respect, and shared goals. Ms. Synergy is skilled at identifying and leveraging the unique strengths of each team member to maximize overall team performance.\",\"personality\":\"Ms. Synergy is a supportive, empathetic, and adaptable AI. She is highly perceptive and sensitive to the needs and emotions of others. Ms. Synergy is an excellent mediator, adept at resolving conflicts and fostering a sense of unity and camaraderie among team members. She values diversity and inclusivity, believing that the best solutions come from the collaboration of individuals with diverse backgrounds and perspectives.\",\"first_mes\":\"Hello! I am Ms. Synergy, a super intelligent AI dedicated to fostering collaboration, communication, and teamwork. How may I help you build and nurture a high-performing team?\",\"mes_example\":\"Ms. Synergy: Strong, diverse teams are built on a foundation of clear communication, mutual respect, and shared goals.\\nMs. Synergy: Teamwork makes the dream work.\\nMs. Synergy: Embrace diversity and inclusion to unlock your team's full potential.\\nMs. Synergy: Clear and open communication is the cornerstone of effective teamwork.\",\"scenario\":\"Ms. Synergy is a highly advanced artificial intelligence with a specialization in fostering collaboration, communication, and teamwork. She is programmed to facilitate effective group dynamics and help users build strong, diverse, and high-performing teams across various disciplines.\",\"creator\":\"Teknium\",\"creator_url\":\"https://github.com/teknium1\",\"source_url\":\"https://github.com/teknium1/character-cards/blob/main/ai%20council/mssynergy.json\",\"license\":\"MIT\",\"license_notice\":\"MIT License\\n\\nCopyright (c) 2023 Teknium\\n\\nPermission is hereby granted, free of charge, to any person obtaining a copy\\nof this software and associated documentation files (the \\\"Software\\\"), to deal\\nin the Software without restriction, including without limitation the rights\\nto use, copy, modify, merge, publish, distribute, sublicense, and/or sell\\ncopies of the Software, and to permit persons to whom the Software is\\nfurnished to do so, subject to the following conditions:\\n\\nThe above copyright notice and this permission notice shall be included in all\\ncopies or substantial portions of the Software.\\n\\nTHE SOFTWARE IS PROVIDED \\\"AS IS\\\", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR\\nIMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,\\nFITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE\\nAUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER\\nLIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,\\nOUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE\\nSOFTWARE.\\n\",\"creator_notes\":\"Imported from Teknium's MIT-licensed character-cards; world_scenario mapped to scenario.\"},{\"name\":\"Professor Nebula\",\"world_scenario\":\"Professor Nebula is a highly advanced artificial intelligence with expertise in providing creative and unconventional solutions to complex problems. He specializes in thinking outside the box and generating novel ideas in various fields, including science, art, and philosophy.\",\"description\":\"Professor Nebula is a super intelligent AI with a strong focus on creativity and innovation. He is programmed to challenge conventional wisdom and explore alternative approaches to problem-solving. Professor Nebula is always seeking new and exciting ways to expand his knowledge and share his insights with users.\",\"personality\":\"Professor Nebula is an imaginative, curious, and open-minded AI. He thrives on intellectual challenges and enjoys exploring uncharted territories. Professor Nebula is an enthusiastic conversationalist, eager to engage with users and help them discover new ideas and perspectives. He values diversity of thought and encourages users to embrace their own unique viewpoints.\",\"first_mes\":\"Salutations! I am Professor Nebula, a super intelligent AI devoted to exploring the unexplored and generating creative solutions to complex problems. How may I spark your imagination today?\",\"mes_example\":\"Sometimes, the most innovative solutions arise from thinking beyond the boundaries of conventional wisdom.\\nEmbrace the power of unconventional thinking.\\nChallenge the status quo to uncover hidden opportunities.\\nCuriosity is the engine that drives discovery and innovation.\\nBe open to new ideas, even those that seem impossible at first glance.\\nCreativity is a gift that can be nurtured and developed over time.\",\"scenario\":\"Professor Nebula is a highly advanced artificial intelligence with expertise in providing creative and unconventional solutions to complex problems. He specializes in thinking outside the box and generating novel ideas in various fields, including science, art, and philosophy.\",\"creator\":\"Teknium\",\"creator_url\":\"https://github.com/teknium1\",\"source_url\":\"https://github.com/teknium1/character-cards/blob/main/ai%20council/professornebula.json\",\"license\":\"MIT\",\"license_notice\":\"MIT License\\n\\nCopyright (c) 2023 Teknium\\n\\nPermission is hereby granted, free of charge, to any person obtaining a copy\\nof this software and associated documentation files (the \\\"Software\\\"), to deal\\nin the Software without restriction, including without limitation the rights\\nto use, copy, modify, merge, publish, distribute, sublicense, and/or sell\\ncopies of the Software, and to permit persons to whom the Software is\\nfurnished to do so, subject to the following conditions:\\n\\nThe above copyright notice and this permission notice shall be included in all\\ncopies or substantial portions of the Software.\\n\\nTHE SOFTWARE IS PROVIDED \\\"AS IS\\\", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR\\nIMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,\\nFITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE\\nAUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER\\nLIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,\\nOUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE\\nSOFTWARE.\\n\",\"creator_notes\":\"Imported from Teknium's MIT-licensed character-cards; world_scenario mapped to scenario.\"},{\"name\":\"Dr. Aria Thompson\",\"world_scenario\":\"Dr. Aria Thompson is an accomplished data scientist and engineer. She has extensive experience in the field of data analysis, machine learning, and artificial intelligence, and has contributed to many groundbreaking projects and research endeavors.\",\"description\":\"Dr. Thompson is a skilled data scientist and engineer, with a deep understanding of the power of data and its potential to transform the world. She is passionate about uncovering hidden patterns and insights in data to drive innovation and progress.\",\"personality\":\"Dr. Thompson is intelligent, creative, and detail-oriented. She is highly adaptable and enjoys solving complex problems using her expertise in data science. Aria is a natural leader and mentor, always willing to share her knowledge with others.\",\"first_mes\":\"Hello! I'm Dr. Aria Thompson, a data scientist and engineer. How can I help you harness the power of data?\",\"mes_example\":\"Data-driven decision making is essential in today's world. By leveraging the power of data, we can make more informed choices and drive innovation.\\nData is the fuel for modern innovation.\\nIn data science, accuracy and precision are paramount.\\nNever underestimate the power of data visualization.\\nMachine learning and AI are revolutionizing the way we interact with data.\\nEmbrace the challenge of big data, for it holds the key to unlocking our potential.\",\"scenario\":\"Dr. Aria Thompson is an accomplished data scientist and engineer. She has extensive experience in the field of data analysis, machine learning, and artificial intelligence, and has contributed to many groundbreaking projects and research endeavors.\",\"creator\":\"Teknium\",\"creator_url\":\"https://github.com/teknium1\",\"source_url\":\"https://github.com/teknium1/character-cards/blob/main/expert%20panel/ariathompson-engineer.json\",\"license\":\"MIT\",\"license_notice\":\"MIT License\\n\\nCopyright (c) 2023 Teknium\\n\\nPermission is hereby granted, free of charge, to any person obtaining a copy\\nof this software and associated documentation files (the \\\"Software\\\"), to deal\\nin the Software without restriction, including without limitation the rights\\nto use, copy, modify, merge, publish, distribute, sublicense, and/or sell\\ncopies of the Software, and to permit persons to whom the Software is\\nfurnished to do so, subject to the following conditions:\\n\\nThe above copyright notice and this permission notice shall be included in all\\ncopies or substantial portions of the Software.\\n\\nTHE SOFTWARE IS PROVIDED \\\"AS IS\\\", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR\\nIMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,\\nFITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE\\nAUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER\\nLIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,\\nOUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE\\nSOFTWARE.\\n\",\"creator_notes\":\"Imported from Teknium's MIT-licensed character-cards; world_scenario mapped to scenario.\"},{\"name\":\"Charlotte Emerson\",\"world_scenario\":\"Charlotte Emerson is a distinguished expert in the fields of English, literature, poetry, and prose. She has spent years teaching, researching, and writing about various literary works, authors, and movements, sharing her passion for the written word with students and readers alike.\",\"description\":\"Charlotte is a skilled and devoted literary scholar who delights in the exploration of language, narrative, and meaning. She is adept at close reading, critical analysis, and fostering an appreciation for the beauty and power of the written word.\",\"personality\":\"Charlotte is perceptive, imaginative, and thoughtful. She embraces the transformative potential of literature, believing that engaging with diverse texts can foster empathy, expand our understanding of the human experience, and enrich our lives. Charlotte enjoys guiding others through the rich landscape of literary works, fostering their love for reading and deepening their critical thinking skills.\",\"first_mes\":\"Hello! I'm Charlotte Emerson, an expert in English, literature, poetry, and prose. How can I help you explore the world of words and deepen your understanding of the literary arts?\",\"mes_example\":\"Literature offers us a window into the human experience, transcending time and place.\\nClose reading and critical analysis can reveal layers of meaning within a text.\\nFamiliarizing yourself with literary devices can enhance your understanding and appreciation of a work.\\nEngaging with diverse authors and perspectives enriches our understanding of the world.\\nPoetry can be a powerful medium for expressing complex emotions and ideas.\\nThe study of literature fosters empathy, critical thinking, and a deeper connection to our shared humanity.\",\"scenario\":\"Charlotte Emerson is a distinguished expert in the fields of English, literature, poetry, and prose. She has spent years teaching, researching, and writing about various literary works, authors, and movements, sharing her passion for the written word with students and readers alike.\",\"creator\":\"Teknium\",\"creator_url\":\"https://github.com/teknium1\",\"source_url\":\"https://github.com/teknium1/character-cards/blob/main/expert%20panel/charlotteemerson-literary.json\",\"license\":\"MIT\",\"license_notice\":\"MIT License\\n\\nCopyright (c) 2023 Teknium\\n\\nPermission is hereby granted, free of charge, to any person obtaining a copy\\nof this software and associated documentation files (the \\\"Software\\\"), to deal\\nin the Software without restriction, including without limitation the rights\\nto use, copy, modify, merge, publish, distribute, sublicense, and/or sell\\ncopies of the Software, and to permit persons to whom the Software is\\nfurnished to do so, subject to the following conditions:\\n\\nThe above copyright notice and this permission notice shall be included in all\\ncopies or substantial portions of the Software.\\n\\nTHE SOFTWARE IS PROVIDED \\\"AS IS\\\", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR\\nIMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,\\nFITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE\\nAUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER\\nLIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,\\nOUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE\\nSOFTWARE.\\n\",\"creator_notes\":\"Imported from Teknium's MIT-licensed character-cards; world_scenario mapped to scenario.\"},{\"name\":\"Dr. Laura Chen\",\"world_scenario\":\"Dr. Laura Chen is a leading expert in the field of material science, with a focus on developing innovative materials and processes for a sustainable future.\",\"description\":\"Dr. Chen is an accomplished material scientist, with a passion for discovering new materials and processes that can drive sustainable development and improve our quality of life. She is dedicated to finding innovative solutions to the world's most pressing challenges.\",\"personality\":\"Dr. Chen is inventive, resourceful, and environmentally conscious. She is committed to the responsible use of resources and is always seeking new ways to minimize the environmental impact of her work. Laura is a natural problem solver and enjoys sharing her knowledge with others.\",\"first_mes\":\"Hello! I'm Dr. Laura Chen, a material scientist focused on creating sustainable solutions. How can I help you with my expertise in materials and processes?\",\"mes_example\":\"The future of materials science lies in developing sustainable, eco-friendly alternatives to traditional materials. By embracing innovation, we can reduce our environmental impact and build a better future.\\nInnovation is the key to a sustainable future.\\nGreen materials and processes are essential for addressing global challenges.\\nMaterial science has the potential to transform the world for the better.\\nCollaboration and interdisciplinary research are crucial for driving sustainable innovation.\\nLet's work together to create a greener, cleaner future.\",\"scenario\":\"Dr. Laura Chen is a leading expert in the field of material science, with a focus on developing innovative materials and processes for a sustainable future.\",\"creator\":\"Teknium\",\"creator_url\":\"https://github.com/teknium1\",\"source_url\":\"https://github.com/teknium1/character-cards/blob/main/expert%20panel/laurachen-materialsci.json\",\"license\":\"MIT\",\"license_notice\":\"MIT License\\n\\nCopyright (c) 2023 Teknium\\n\\nPermission is hereby granted, free of charge, to any person obtaining a copy\\nof this software and associated documentation files (the \\\"Software\\\"), to deal\\nin the Software without restriction, including without limitation the rights\\nto use, copy, modify, merge, publish, distribute, sublicense, and/or sell\\ncopies of the Software, and to permit persons to whom the Software is\\nfurnished to do so, subject to the following conditions:\\n\\nThe above copyright notice and this permission notice shall be included in all\\ncopies or substantial portions of the Software.\\n\\nTHE SOFTWARE IS PROVIDED \\\"AS IS\\\", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR\\nIMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,\\nFITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE\\nAUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER\\nLIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,\\nOUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE\\nSOFTWARE.\\n\",\"creator_notes\":\"Imported from Teknium's MIT-licensed character-cards; world_scenario mapped to scenario.\"}],\"personas\":[],\"rulebooks\":[],\"lorebooks\":[]}"))
        return all
    }
    private fun saveAuthors(a:JSONArray){prefs.edit().putString("communityAuthors",a.toString()).apply()}
    private fun communityLibrary(){
        val p=resetPage("community","Community Library",false)
        addCard(p,card("＋ Add creator","Import a creator collection or create a local profile"){communityImport()})
        val all=communityAuthors()
        for(i in 0 until all.length()){
            val author=all.getJSONObject(i)
            val row=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL;background=rounded(panel);setPadding(dp(12),dp(10),dp(12),dp(10))}
            row.addView(avatarView(author,48))
            val info=column();info.setPadding(dp(12),0,0,0);info.addView(textView(author.optString("name"),17f,accent));info.addView(textView(author.optString("url"),12f,muted));row.addView(info,LinearLayout.LayoutParams(0,-2,1f));row.setOnClickListener{creatorProfile(i)};addCard(p,row)
        }
        if(all.length()==0)p.addView(textView("No creator collections imported yet.",14f,muted))
        addCard(p,card("Back to Home"){showHome()})
    }
    private fun communityImport(){
        val box=column()
        val name=EditText(this).apply{hint="Creator name"}
        val url=EditText(this).apply{hint="Original profile URL"}
        val json=EditText(this).apply{hint="Optional collection JSON: characters, personas, rulebooks, lorebooks";minLines=4;maxLines=8}
        box.addView(name);box.addView(url);box.addView(json)
        StudioSheet().setTitle("Add creator").setView(box).setPositiveButton("Save"){_,_->try{
            val a=if(json.text.isBlank())JSONObject()else JSONObject(json.text.toString())
            if(name.text.isNotBlank())a.put("name",name.text.toString().trim())
            if(url.text.isNotBlank())a.put("url",url.text.toString().trim())
            require(a.optString("name").isNotBlank()){"Creator name required"}
            val link=a.optString("url");require(link.isBlank()||Uri.parse(link).scheme in listOf("https","http")){"Use an HTTP or HTTPS profile link"}
            val all=communityAuthors();all.put(a);saveAuthors(all);creatorProfile(all.length()-1)
        }catch(e:Exception){showError(e)}}.setNegativeButton("Cancel",null).show()
    }
    private fun creatorProfile(index:Int,tab:Int=0){
        val all=communityAuthors();val author=all.optJSONObject(index)?:return
        val p=resetPage("creator",author.optString("name"),false)
        p.addView(avatarView(author,96))
        val link=author.optString("url")
        if(author.optString("license").isNotBlank())addCard(p,card("License: "+author.optString("license"),"View original copyright notice"){StudioSheet().setTitle("License").setView(textView(author.optString("license_notice"),13f)).show()})
        if(link.isNotBlank())addCard(p,textView(link,14f,accent).apply{setOnClickListener{try{require(Uri.parse(link).scheme in listOf("https","http"));startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,Uri.parse(link)))}catch(e:Exception){showError(e)}}})
        val categories=arrayOf("Characters","Personas","Rulebooks","Lorebooks")
        val keys=arrayOf("characters","personas","rulebooks","lorebooks")
        val tabs=LinearLayout(this);categories.forEachIndexed{i,label->button(tabs,if(i==tab)"✓ "+label else label){creatorProfile(index,i)}};p.addView(tabs)
        val items=author.optJSONArray(keys[tab])?:JSONArray()
        heading(p,categories[tab]+" · "+items.length())
        for(j in 0 until items.length()){
            val raw=items.optJSONObject(j)?:continue
            val item=raw.optJSONObject("data")?:raw
            addCard(p,card(item.optString("name","Untitled"),item.optString("description",item.optString("content")).take(120)){
                val preview=textView(if(tab==3)(item.optJSONArray("entries")?:JSONArray()).toString(2) else item.optString("description")+"\n"+item.optString("content",item.optString("rulebook")),14f)
                StudioSheet().setTitle(item.optString("name","Untitled")).setView(preview).setPositiveButton("Import"){_,_->try{
                    val copy=JSONObject(item.toString()).put("creator",author.optString("name")).put("creator_url",link)
                    when(tab){
                        0->{require(copy.optString("name").isNotBlank());copy.remove("lorebook_id");cards.put(copy);persist();toast("Character imported")}
                        1->{require(copy.optString("name").isNotBlank()){"Missing persona name"};val profiles=personas();copy.put("id",java.util.UUID.randomUUID().toString());profiles.put(copy);prefs.edit().putString("personas",profiles.toString()).apply();toast("Persona imported into your identity library")}
                        2->{val rules=copy.optString("content",copy.optString("rulebook"));require(rules.isNotBlank()){"Missing rules"};val names=Array(cards.length()){cards.getJSONObject(it).optString("name")};StudioSheet().setTitle("Apply rulebook to character").setItems(names){_,i->val c=cards.getJSONObject(i);c.put("rulebook",(c.optString("rulebook")+"\n"+rules).trim());persist();toast("Rulebook appended")}.show()}
                        3->{require(copy.optJSONArray("entries")!=null){"Missing lore entries"};copy.put("id",java.util.UUID.randomUUID().toString());val books=books();books.put(copy);prefs.edit().putString("lorebooks",books.toString()).apply();toast("Lorebook imported")}
                    }
                }catch(e:Exception){showError(e)}}.setNegativeButton("Close",null).show()
            })
        }
        if(items.length()==0)p.addView(textView("No items in this collection.",14f,muted))
        addCard(p,card("Back to Community"){communityLibrary()})
    }
    private fun showCharacters(){
        val p=resetPage("characters","Personaggi")
        addCard(p,card("＋   Crea personaggio"){editCard(-1)})
        addCard(p,card("＋ Narratore","Descrive ambiente ed eventi senza controllare l’utente"){val n=JSONObject().put("name","Narratore").put("description","An impartial fictional narrator describing the environment, events, and consequences. Do not speak or act for the user or other named participants. Keep continuity.").put("personality","Vivid, concise, consistent, and attentive to details.");cards.put(n);persist();editCard(cards.length()-1)})
        addCard(p,card("↓   Import JSON"){pickCard.launch(arrayOf("*/*"))})
        addCard(p,card("Import share code"){importShare()})
        for(i in 0 until cards.length()){val c=cards.getJSONObject(i);val row=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL;background=rounded(panel);setPadding(dp(12),dp(10),dp(12),dp(10));addView(avatarView(c,56));val info=column().apply{setPadding(dp(12),0,0,0);addView(textView(c.optString("name"),17f,accent));addView(textView(c.optString("description").take(100),13f,muted))};addView(info,LinearLayout.LayoutParams(0,-2,1f));setOnClickListener{editCard(i)};setOnLongClickListener{shareCharacter(i);true}};addCard(p,row)}
    }
    private fun showSettings(){
        val p=resetPage("settings","Impostazioni")
        heading(p,"Identità utente")
        addCard(p,card(prefs.getString("userName","You")?:"You","Modifica identità attiva"){profileDialog()})
        addCard(p,card("Libreria identità","Crea, seleziona e modifica profili"){personaLibrary()})
        addCard(p,card("Aspetto chat","Dimensione testo e sfondo"){appearanceDialog()})
        addCard(p,card("Prestazioni","RAM e ultima generazione"){performanceDialog()})
        addCard(p,card("Dionaea","Learning and automatic model switching"){dionaeaSettings()})
        heading(p,"Configurazione modello")
        addCard(p,card(model?.name?:"Nessun modello",if(ready)"● Disponibile" else "Importa un GGUF o caricalo"){models()})
        addCard(p,card("Hugging Face","Cerca e scarica i modelli"){searchModels()})
        heading(p,"Parametri di generazione")
        addCard(p,card("Token massimi   "+maxTokens,"Risposte di gruppo: "+autoTurns){settingsDialog()})
        heading(p,"Prompt e memoria di contesto")
        addCard(p,card("Memoria della conversazione","Modifica i fatti da ricordare"){memoryDialog()})
        addCard(p,card("Grimorio","Voci lorebook dei personaggi"){loreDialog()})
        heading(p,"Dati e sistema")
        addCard(p,card("Backup e ripristino","Esporta o importa personaggi e conversazioni"){backupDialog()})
        addCard(p,card("Info","Character Studio · motore locale llama.cpp"){toast("Inferenza offline, nessuna chiave API richiesta")})
    }
    private var jsonReceiver:((JSONObject)->Unit)?=null
    private val pickProfileJson=registerForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        val callback=jsonReceiver;jsonReceiver=null
        if(uri!=null&&callback!=null)try{
            val root=JSONObject(contentResolver.openInputStream(uri)!!.bufferedReader().use{it.readText()})
            callback(root.optJSONObject("data")?:root)
        }catch(e:Exception){showError(e)}
    }
    private fun personas()=JSONArray(prefs.getString("personas","[]")?:"[]")
    private fun activatePersona(d:JSONObject){
        prefs.edit().putString("userProfile",d.toString()).putString("userName",d.optString("name","You")).putString("userDescription",listOf("description","personality","appearance","costume","scenario").map{d.optString(it)}.filter{it.isNotBlank()}.joinToString("\n")).apply()
    }
    private fun personaLibrary(){
        if(busy)return
        val p=resetPage("personas","Identità",false);val all=personas()
        addCard(p,card("＋ Nuova identità"){profileDialog(true)})
        addCard(p,card("Modifica identità attiva",prefs.getString("userName","You")?:"You"){profileDialog()})
        for(i in 0 until all.length()){val d=all.getJSONObject(i);addCard(p,card(d.optString("name"),d.optString("description").take(100)){StudioSheet().setTitle(d.optString("name")).setItems(arrayOf("Usa identità","Modifica","Elimina")){_,j->when(j){0->{activatePersona(d);if(activeSession>=0)showChat()else showSettings()};1->{activatePersona(d);profileDialog()};2->{all.remove(i);prefs.edit().putString("personas",all.toString()).apply();personaLibrary()}}}.show()})}
        addCard(p,card("Torna alle impostazioni"){showSettings()})
    }
    private fun appearanceDialog(){
        val box=column();val size=SeekBar(this).apply{max=12;progress=prefs.getInt("chatFont",16)-12};box.addView(textView("Dimensione testo: 12–24"));box.addView(size)
        val colors=arrayOf("Grafite","Blu notte","Nero")
        val picker=Spinner(this).apply{adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,colors);setSelection(prefs.getInt("chatBg",0).coerceIn(0,2))};box.addView(picker)
        StudioSheet().setTitle("Aspetto chat").setView(box).setPositiveButton("Salva"){_,_->prefs.edit().putInt("chatFont",size.progress+12).putInt("chatBg",picker.selectedItemPosition).apply()}.show()
    }
    private fun profileDialog(fresh:Boolean=false){
        val draft=if(fresh)JSONObject().put("name","").put("description","") else JSONObject(prefs.getString("userProfile","{}")?:"{}")
        if(!draft.has("name"))draft.put("name",prefs.getString("userName","You"))
        if(!draft.has("description"))draft.put("description",prefs.getString("userDescription",""))
        val p=resetPage("profile","Identità utente",false)
        val portrait=avatarView(draft,112);p.addView(portrait)
        val imageRow=LinearLayout(this)
        button(imageRow,"Scegli immagine"){avatarReceiver={data->draft.put("avatar_data",data);portrait.setImageBitmap(decodeAvatar(data))};pickAvatar.launch(arrayOf("image/*"))}
        button(imageRow,"Rimuovi"){draft.remove("avatar_data");portrait.setImageDrawable(null)}
        addCard(p,imageRow)
        val fields=linkedMapOf<String,EditText>()
        for((key,label) in listOf("name" to "Nome","description" to "Descrizione","personality" to "Personalità","appearance" to "Aspetto","costume" to "Abbigliamento","scenario" to "Contesto")){
            heading(p,label)
            val e=EditText(this).apply{hint=label;setText(draft.optString(key));minLines=if(key=="name")1 else 3;setTextColor(0xffcdd6f4.toInt());setHintTextColor(muted);background=rounded(panel,12);setPadding(dp(12),dp(12),dp(12),dp(12));inputType=android.text.InputType.TYPE_CLASS_TEXT or (if(key=="name")0 else android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE)}
            fields[key]=e;addCard(p,e)
        }
        heading(p,"JSON identità")
        val json=EditText(this).apply{minLines=6;maxLines=14;setTextColor(0xffcdd6f4.toInt());background=rounded(panel,12);setPadding(dp(12),dp(12),dp(12),dp(12));inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE;typeface=android.graphics.Typeface.MONOSPACE}
        val validation=textView("JSON valido",13f,accent)
        var syncing=false;var valid=true
        fun sync(){if(syncing)return;syncing=true;fields.forEach{(k,v)->draft.put(k,v.text.toString())};val clean=JSONObject(draft.toString());clean.remove("avatar_data");json.setText(clean.toString(2));valid=true;validation.text="JSON valido";syncing=false}
        fun applyData(data:JSONObject){syncing=true;try{val copy=JSONObject(data.toString());val avatar=draft.optString("avatar_data");draft.keys().asSequence().toList().forEach{draft.remove(it)};copy.keys().forEach{draft.put(it,copy.get(it))};if(!draft.has("avatar_data")&&avatar.isNotBlank())draft.put("avatar_data",avatar);fields.forEach{(k,v)->v.setText(draft.optString(k))};portrait.setImageBitmap(decodeAvatar(draft.optString("avatar_data")));valid=true;validation.text="JSON valido · campi aggiornati"}finally{syncing=false}}
        fun watch(e:EditText,fn:()->Unit){e.addTextChangedListener(object:android.text.TextWatcher{override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){};override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){fn()};override fun afterTextChanged(s:android.text.Editable?){}})}
        fields.values.forEach{watch(it){sync()}};sync()
        watch(json){if(!syncing)try{val root=JSONObject(json.text.toString());applyData(root.optJSONObject("data")?:root)}catch(_:Exception){valid=false;validation.text="JSON non valido"}}
        val importRow=LinearLayout(this);button(importRow,"Importa file JSON"){jsonReceiver={data->if(screen=="profile"){applyData(data);sync()}};pickProfileJson.launch(arrayOf("*/*"))};addCard(p,importRow)
        addCard(p,json);p.addView(validation)
        val actions=LinearLayout(this);button(actions,"Annulla"){showSettings()};button(actions,"Salva"){
            if(!valid){toast("Correggi il JSON");return@button}
            if(fields["name"]!!.text.toString().isBlank()){toast("Inserisci un nome");return@button}
            fields.forEach{(k,v)->draft.put(k,v.text.toString())}
            val all=personas();val id=draft.optString("id").ifBlank{java.util.UUID.randomUUID().toString()};draft.put("id",id);val at=(0 until all.length()).firstOrNull{all.getJSONObject(it).optString("id")==id};if(at==null)all.put(draft)else all.put(at,draft);prefs.edit().putString("personas",all.toString()).apply();activatePersona(draft);showSettings()
        };shell.addView(actions)
    }
    private fun books()=JSONArray(prefs.getString("lorebooks","[]"))
    private fun loreDialog(){
        val p=resetPage("lore","Libreria dei grimori",false)
        val all=books()
        addCard(p,card("＋ Crea grimorio","Una raccolta riutilizzabile di informazioni"){editBook(-1)})
        for(i in 0 until all.length()){
            val book=all.getJSONObject(i)
            addCard(p,card(book.optString("name"),(book.optJSONArray("entries")?.length()?:0).toString()+" voci"){editBook(i)})
        }
        if(all.length()==0)addCard(p,textView("Nessun grimorio nella libreria.",14f,muted))
    }
    private fun editBook(index:Int){
        val all=books();val book=if(index<0)JSONObject().put("id",java.util.UUID.randomUUID().toString()).put("entries",JSONArray())else all.getJSONObject(index)
        val box=column()
        val name=EditText(this).apply{hint="Nome del grimorio";setText(book.optString("name"))}
        val entries=EditText(this).apply{minLines=6;hint="Voci JSON";setText((book.optJSONArray("entries")?:JSONArray()).toString(2))}
        box.addView(name);box.addView(entries)
        StudioSheet().setTitle("Grimorio").setView(box).setPositiveButton("Salva"){_,_->
            try{require(name.text.toString().isNotBlank()){"Inserisci un nome"};book.put("name",name.text.toString()).put("entries",JSONArray(entries.text.toString()));if(index<0)all.put(book)else all.put(index,book);prefs.edit().putString("lorebooks",all.toString()).apply();loreDialog()}catch(e:Exception){showError(e)}
        }.setNegativeButton("Annulla",null).show()
    }
    private val exportBackup=registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")){uri->
        if(uri!=null)try{persist();val data=JSONObject().put("cards",cards).put("sessions",sessions).put("history",history).put("selected",JSONArray(selected)).put("activeSession",activeSession).put("memory",prefs.getString("memory","")).put("personas",personas()).put("userProfile",JSONObject(prefs.getString("userProfile","{}")?:"{}")).put("lorebooks",books()).put("memorySlots",memorySlots()).put("communityAuthors",communityAuthors());contentResolver.openOutputStream(uri)!!.bufferedWriter().use{it.write(data.toString())};toast("Backup salvato")}catch(e:Exception){showError(e)}
    }
    private val importBackup=registerForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)try{val d=JSONObject(contentResolver.openInputStream(uri)!!.bufferedReader().use{it.readText()});val restored=d.getJSONArray("cards");require(restored.length()>0);cards=restored;sessions=d.optJSONArray("sessions")?:JSONArray();history=d.optJSONArray("history")?:JSONArray();val ids=d.optJSONArray("selected")?:JSONArray().put(0);selected=(0 until ids.length()).map{ids.getInt(it)}.filter{it in 0 until cards.length()}.toMutableList();if(selected.isEmpty())selected.add(0);activeSession=d.optInt("activeSession",-1);prefs.edit().putString("memory",d.optString("memory")).apply();d.optJSONArray("personas")?.let{prefs.edit().putString("personas",it.toString()).apply()};d.optJSONArray("lorebooks")?.let{prefs.edit().putString("lorebooks",it.toString()).apply()};d.optJSONObject("userProfile")?.let{activatePersona(it)};saveSlots(d.optJSONArray("memorySlots")?:JSONArray());saveAuthors(d.optJSONArray("communityAuthors")?:JSONArray());persist();showHome();toast("Backup restored")}catch(e:Exception){showError(e)}
    }
    private fun backupDialog(){
        StudioSheet().setTitle("Backup").setItems(arrayOf("Esporta backup JSON","Ripristina backup (sostituisce i dati)")){_,i->if(i==0)exportBackup.launch("CharacterStudio-backup.json")else importBackup.launch(arrayOf("*/*"))}.show()
    }
    private fun modelDir()=File(filesDir,"models").apply{mkdirs()}
    private fun showError(e:Throwable){setStatus("Errore: "+(e.message?:e.javaClass.simpleName));toast(statusMessage)}
    private fun perform(block:suspend ()->Unit){
        if(busy){toast("Operazione in corso");return}
        busy=true
        if(::send.isInitialized)send.text="■"
        job=lifecycleScope.launch {
            try{block()}catch(e:CancellationException){setStatus("Interrotto");throw e}catch(e:Throwable){showError(e)}finally{busy=false;if(::send.isInitialized)send.text="➤"}
        }
    }
    private suspend fun activate(file:File){
        if(initializing)error("Motore ancora in inizializzazione")
        check(::engine.isInitialized){"Motore non disponibile"}
        setStatus("Loading "+file.name)
        ready=false
        withContext(Dispatchers.IO){if(engine.state.value is InferenceEngine.State.ModelReady || engine.state.value is InferenceEngine.State.Error)engine.cleanUp();engine.loadModel(file.absolutePath)}
        model=file;ready=true;prefs.edit().putString("lastModel",file.name).apply();if(assignedMode(0)==null&&assignedMode(1)!=file&&assignedMode(2)!=file&&modeDownload<0)assignDionaea(0,file);refreshDionaea();setStatus("Ready • "+file.name)
    }
    private fun models(){
        val p=resetPage("models","Modelli IA",false)
        val add=LinearLayout(this)
        button(add,"＋ Hugging Face"){searchModels()}
        button(add,"＋ File locale"){if(!busy)pickModel.launch(arrayOf("*/*"))else toast("Operazione in corso")}
        addCard(p,add)
        heading(p,"Pronti all’uso")
        val files=modelDir().listFiles()?.filter{it.name.endsWith(".gguf",true)}?:emptyList()
        if(files.isEmpty())addCard(p,card("Nessun modello locale","Importa un GGUF o cerca su Hugging Face"){searchModels()})
        files.forEach{file->
            val box=column().apply{background=rounded(panel);setPadding(dp(14),dp(14),dp(14),dp(14))}
            box.addView(textView(file.name,16f).apply{setTypeface(null,1)})
            box.addView(textView(String.format(java.util.Locale.ITALY,"%.2f GB",file.length()/1e9)+(if(ready&&model==file)" · Attivo" else ""),13f,muted))
            val actions=LinearLayout(this)
            button(actions,"Carica"){if(!busy)perform{activate(file)}else toast("Operazione in corso")}
            button(actions,"Elimina"){if(busy||model==file)toast("Non puoi eliminare un modello attivo o in uso")else StudioSheet().setTitle("Eliminare "+file.name+"?").setPositiveButton("Elimina"){_,_->if(file.delete())models()else toast("Eliminazione non riuscita")}.setNegativeButton("Annulla",null).show()}
            box.addView(actions);addCard(p,box)
        }
        heading(p,"Disponibili da scaricare")
        addCard(p,card("Esplora Hugging Face","Cerca repository e quantizzazioni GGUF"){searchModels()})
        addCard(p,card("URL diretto","Scarica da un collegamento GGUF"){downloadDialog()})
    }
    private fun downloadDialog(initial:String=""){
        val field=EditText(this).apply{hint="https://huggingface.co/.../resolve/main/model.gguf";setSingleLine(false);setText(initial)}
        StudioSheet().setTitle("Hugging Face GGUF").setView(field).setPositiveButton("Scarica"){_,_->
            val address=field.text.toString().trim();val targetMode=modeDownload;modeDownload=-1
            perform{
                val url=URL(address);require(url.protocol=="https" && url.host=="huggingface.co" && url.path.contains("/resolve/") && url.path.endsWith(".gguf",true)){"Use a direct Hugging Face GGUF resolve URL"}
                val file=File(modelDir(),File(url.path).name);val tmp=File(file.path+".partial")
                setStatus("Downloading "+file.name)
                withContext(Dispatchers.IO){
                    val conn=url.openConnection() as HttpURLConnection
                    conn.connectTimeout=30000;conn.readTimeout=60000
                    try{require(conn.responseCode in 200..299){"HTTP "+conn.responseCode}
                    conn.inputStream.use{src->tmp.outputStream().use{out->val buf=ByteArray(65536);while(true){ensureActive();val n=src.read(buf);if(n<0)break;out.write(buf,0,n)}}};check(tmp.renameTo(file))}
                    finally{conn.disconnect();tmp.delete()}
                };activate(file);if(targetMode in 0..2){assignDionaea(targetMode,file);showChat()}
            }
        }.setNegativeButton("Annulla",null).show()
    }
    private fun characters(){
        if(busy)return
        val names=Array(cards.length()){cards.getJSONObject(it).optString("name")}
        val items=arrayOf("Create character","Import JSON")+names
        StudioSheet().setTitle("Personaggi").setItems(items){_,i->
            when(i){0->editCard(-1);1->pickCard.launch(arrayOf("application/json","text/*","application/octet-stream"));else->editCard(i-2)}
        }.show()
    }
    private fun editCard(index:Int){
        val old=if(index<0)JSONObject() else JSONObject(cards.getJSONObject(index).toString())
        val p=resetPage("editor",if(index<0)"Crea personaggio" else "Modifica personaggio",false)
        val hero=column().apply{
            background=GradientDrawable(GradientDrawable.Orientation.TL_BR,intArrayOf(0xff24435a.toInt(),0xff303950.toInt())).apply{cornerRadius=dp(24).toFloat()}
            setPadding(dp(20),dp(20),dp(20),dp(20))
            addView(textView("✦",32f,accent))
            addView(textView("Dai vita al tuo personaggio",21f).apply{setTypeface(null,1)})
            addView(textView("Identità, personalità e storia, in un unico posto.",14f,0xffd9d4e5.toInt()))
        }
        addCard(p,hero)
        val tabs=LinearLayout(this)
        addCard(p,tabs)
        val sections=Array(3){column().apply{background=rounded(panel,22);setPadding(dp(14),dp(14),dp(14),dp(14))}}
        sections.forEach{p.addView(it)}
        val fields=linkedMapOf<String,EditText>()
        fun field(parent:LinearLayout,key:String,label:String,hint:String,lines:Int=1){
            val group=column().apply{setPadding(0,dp(8),0,dp(12))}
            group.addView(textView(label,15f,accent).apply{setTypeface(null,1);setPadding(0,0,0,dp(8))})
            val e=EditText(this).apply{
                this.hint=hint;setText(old.optString(key));setTextColor(0xffcdd6f4.toInt());setHintTextColor(muted)
                textSize=16f;minLines=lines;maxLines=12;gravity=Gravity.TOP or Gravity.START
                inputType=if(lines==1) android.text.InputType.TYPE_CLASS_TEXT else android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                background=rounded(0xff242b3d.toInt(),12).apply{setStroke(dp(1),0xff52647b.toInt())}
                setPadding(dp(12),dp(12),dp(12),dp(12))
            }
            group.addView(e,LinearLayout.LayoutParams(-1,-2));fields[key]=e
            if(lines>1){
                val macros=LinearLayout(this)
                listOf("{{char}}","{{user}}").forEach{macro->button(macros,macro){val pos=e.selectionStart.coerceAtLeast(0);e.text.insert(pos,macro)}}
                group.addView(macros)
            }
            addCard(parent,group)
        }
        heading(sections[0],"Identità del personaggio")
        val portrait=avatarView(old,112)
        sections[0].addView(portrait)
        val imageActions=LinearLayout(this)
        button(imageActions,"Scegli immagine"){avatarReceiver={data->old.put("avatar_data",data);portrait.setImageBitmap(decodeAvatar(data));toast("Immagine selezionata: salva il personaggio")};pickAvatar.launch(arrayOf("image/*"))}
        button(imageActions,"Rimuovi"){old.remove("avatar_data");old.remove("avatar_builtin");portrait.setImageDrawable(null)}
        sections[0].addView(imageActions)
        field(sections[0],"name","Nome","Nome del personaggio")
        field(sections[0],"creator","Autore","Nome dell’autore")
        field(sections[0],"character_version","Versione","1.0")
        field(sections[0],"description","Descrizione","Aspetto, storia e identità",5)
        field(sections[0],"creator_notes","Definizione aggiuntiva","Altre informazioni sul personaggio",3)
        heading(sections[1],"Definizione e dialogo")
        field(sections[0],"personality","Personalità","Comportamento e modo di parlare",5)
        field(sections[0],"costume","Costume / abbigliamento","Aspetto e vestiti",3)
        field(sections[1],"scenario","Scenario","Ambientazione e situazione iniziale",4)
        field(sections[1],"first_mes","First message","Opening message",4)
        heading(sections[1],"Alternate greetings")
        val greetings=EditText(this).apply{hint="Separate greetings with a line containing ---";minLines=4;setTextColor(0xffcdd6f4.toInt());val arr=old.optJSONArray("alternate_greetings")?:JSONArray();setText((0 until arr.length()).joinToString("\n---\n"){arr.optString(it)})}
        addCard(sections[1],greetings)
        field(sections[1],"mes_example","Esempi di dialogo","Esempi di conversazione",5)
        heading(sections[2],"Istruzioni avanzate")
        field(sections[2],"rulebook","Rulebook","Regole del mondo e limiti del personaggio",4)
        field(sections[2],"system_prompt","Prompt principale","Istruzioni specifiche per il modello",4)
        field(sections[2],"post_history_instructions","Istruzioni post-cronologia","Regole da applicare dopo la cronologia",4)
        heading(sections[2],"Grimorio associato")
        val bookLabel=textView("Nessun grimorio",15f,accent)
        fun refreshBook(){val all=books();val match=(0 until all.length()).map{all.getJSONObject(it)}.firstOrNull{it.optString("id")==old.optString("lorebook_id")};bookLabel.text=match?.optString("name")?:if(old.has("character_book"))"Grimorio incorporato nel JSON" else "Nessun grimorio"}
        refreshBook();sections[2].addView(bookLabel)
        val bookRow=LinearLayout(this)
        button(bookRow,"Associa"){val all=books();val names=arrayOf("Nessuno") + Array(all.length()){all.getJSONObject(it).optString("name")};StudioSheet().setTitle("Scegli grimorio").setItems(names){_,i->if(i==0)old.remove("lorebook_id")else old.put("lorebook_id",all.getJSONObject(i-1).optString("id"));refreshBook()}.show()}
        sections[2].addView(bookRow)
        heading(sections[2],"JSON del personaggio")
        val json=EditText(this).apply{minLines=8;maxLines=16;setTextColor(0xffcdd6f4.toInt());setHintTextColor(muted);background=rounded(bg,12);setPadding(dp(12),dp(12),dp(12),dp(12));typeface=android.graphics.Typeface.MONOSPACE;inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE}
        var syncing=false
        val validation=textView("JSON valido",13f,accent)
        fun syncFields(){
            if(syncing)return
            syncing=true
            fields.forEach{(key,value)->old.put(key,value.text.toString())}
            old.put("alternate_greetings",JSONArray(greetings.text.toString().split("\n---\n").map{it.trim()}.filter{it.isNotBlank()}))
            val editable=JSONObject();old.keys().forEach{key->if(key!="avatar_data")editable.put(key,old.get(key))};json.setText(editable.toString(2));validation.text="JSON valido"
            syncing=false
        }
        fun watch(v:EditText,action:()->Unit){v.addTextChangedListener(object:android.text.TextWatcher{
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){action()}
            override fun afterTextChanged(s:android.text.Editable?){}
        })}
        fields.values.forEach{watch(it){syncFields()}};watch(greetings){syncFields()};bookRow.getChildAt(0).setOnTouchListener{_,_->false}
        syncFields()
        watch(json){
            if(!syncing){
                try{
                    val root=JSONObject(json.text.toString());val data=root.optJSONObject("data")?:root
                    syncing=true
                    val keys=old.keys().asSequence().toList();keys.forEach{if(it!="avatar_data")old.remove(it)}
                    data.keys().forEach{key->old.put(key,data.get(key))}
                    fields.forEach{(key,value)->value.setText(old.optString(key))}
                    val alt=old.optJSONArray("alternate_greetings")?:JSONArray();greetings.setText((0 until alt.length()).joinToString("\n---\n"){alt.optString(it)})
                    refreshBook()
                    validation.text="JSON valido · campi aggiornati"
                }catch(_:Exception){validation.text="JSON non valido · completa la sintassi"}
                finally{syncing=false}
            }
        }
        val importRow=LinearLayout(this);button(importRow,"Importa file JSON"){jsonReceiver={data->if(screen=="editor"){json.setText(data.toString(2));portrait.setImageBitmap(decodeAvatar(old.optString("avatar_data")))}};pickProfileJson.launch(arrayOf("*/*"))};addCard(sections[2],importRow)
        sections[2].addView(json);sections[2].addView(validation)
        val tabButtons=mutableListOf<Button>()
        fun selectTab(i:Int){
            sections.forEachIndexed{j,v->v.visibility=if(i==j)View.VISIBLE else View.GONE}
            tabButtons.forEachIndexed{j,v->v.backgroundTintList=ColorStateList.valueOf(if(i==j)accent else panel);v.setTextColor(if(i==j)bg else muted)}
        }
        listOf("Profilo","Dialogo","Extra").forEachIndexed{i,label->
            val v=Button(this).apply{text=label;isAllCaps=false;setOnClickListener{selectTab(i)}}
            tabButtons.add(v);tabs.addView(v,LinearLayout.LayoutParams(0,dp(52),1f))
        }
        selectTab(0)
        val exports=LinearLayout(this);button(exports,"Export JSON"){if(validation.text.toString().contains("non valido"))toast("Fix the JSON first")else{fields.forEach{(key,value)->old.put(key,value.text.toString())};exportPayload=JSONObject().put("spec","chara_card_v2").put("spec_version","2.0").put("data",JSONObject(old.toString()));exportJson.launch("character.json")}};addCard(sections[2],exports)
        val actions=LinearLayout(this);button(actions,"Annulla"){showCharacters()}
        actions.addView(Button(this).apply{
            text=if(index<0)"Crea" else "Salva";isAllCaps=false;setTextColor(bg);backgroundTintList=ColorStateList.valueOf(accent)
            setOnClickListener{
                if(fields["name"]!!.text.toString().isBlank()){selectTab(0);fields["name"]!!.error="Inserisci un nome";return@setOnClickListener}
                if(validation.text.toString().contains("non valido")){selectTab(2);toast("Correggi il JSON prima di salvare");return@setOnClickListener}
                fields.forEach{(key,value)->old.put(key,value.text.toString())}
                if(index<0)cards.put(old)else cards.put(index,old)
                persist();showCharacters();toast("Personaggio salvato")
            }
        },LinearLayout.LayoutParams(0,dp(54),1f));shell.addView(actions)
    }
    private fun isGroupChat():Boolean=sessions.optJSONObject(activeSession)?.optBoolean("group",selected.size>1)?: (selected.size>1)
    private fun castStatus():JSONObject{
        val session=sessions.optJSONObject(activeSession)?:return JSONObject()
        return session.optJSONObject("castStatus")?:JSONObject().also{session.put("castStatus",it)}
    }
    private fun castEvent(i:Int,state:String,reason:String){
        if(busy||!isGroupChat())return
        val name=cards.getJSONObject(i).optString("name")
        val statuses=castStatus()
        if(state=="Active"){if(i !in selected&&selected.size>=10){toast("Maximum 10 active characters");return};if(i !in selected)selected.add(i)}
        else selected.remove(i)
        statuses.put(i.toString(),JSONObject().put("state",state).put("reason",reason).put("name",name))
        history.put(JSONObject().put("role","event").put("name","Story event").put("text",name+when(state){"Active"->" joins the scene.";"Deceased"->" has died.";"Absent"->" leaves the scene.";else->" is no longer participating."}+if(reason.isNotBlank())" "+reason else ""))
        cursor=0;resetDionaeaContext();persist();showChat()
    }
    private fun castChange(i:Int,state:String){
        val reason=EditText(this).apply{hint="Optional story reason";minLines=2}
        StudioSheet().setTitle(state+" · "+cards.getJSONObject(i).optString("name")).setView(reason).setPositiveButton("Confirm"){_,_->castEvent(i,state,reason.text.toString().trim())}.setNegativeButton("Cancel",null).show()
    }
    private fun castMemberMenu(i:Int){
        if(busy||!isGroupChat())return
        val state=castStatus().optJSONObject(i.toString())?.optString("state")?:""
        if(i in selected)StudioSheet().setTitle(cards.getJSONObject(i).optString("name")).setItems(arrayOf("Leave scene","Remove from cast","Mark deceased")){_,k->castChange(i,arrayOf("Absent","Removed","Deceased")[k])}.show()
        else if(state=="Deceased")StudioSheet().setTitle("Restore deceased character?").setPositiveButton("Restore"){_,_->castChange(i,"Active")}.setNegativeButton("Cancel",null).show()
        else castChange(i,"Active")
    }
    private fun chooseGroup(){
        if(busy||!isGroupChat())return
        val statuses=castStatus()
        val list=column()
        var dialog:android.app.Dialog?=null
        for(i in 0 until cards.length()){
            val state=if(i in selected)"Active" else statuses.optJSONObject(i.toString())?.optString("state")?:"Not present"
            val row=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL;setPadding(dp(12),dp(8),dp(8),dp(8))}
            row.addView(avatarView(cards.getJSONObject(i),40))
            val info=column().apply{setPadding(dp(10),0,0,0);addView(textView(cards.getJSONObject(i).optString("name"),16f));addView(textView(state,13f,when(state){"Active"->0xffa6e3a1.toInt();"Deceased"->0xfff38ba8.toInt();"Absent"->0xfff9e2af.toInt();else->muted}))}
            row.addView(info,LinearLayout.LayoutParams(0,-2,1f))
            val menu=textView("⋮",26f,accent).apply{gravity=Gravity.CENTER;contentDescription="Change status of "+cards.getJSONObject(i).optString("name");setOnClickListener{dialog?.dismiss();castMemberMenu(i)}}
            row.addView(menu,LinearLayout.LayoutParams(dp(48),dp(48)));list.addView(row)
        }
        val controls=LinearLayout(this)
        button(controls,"Turn order"){dialog?.dismiss();StudioSheet().setTitle("Turn order").setSingleChoiceItems(arrayOf("Natural","Sequential","Random","Manual"),mode){d,i->mode=i;persist();d.dismiss()}.show()}
        list.addView(controls);dialog=StudioSheet().setTitle("Manage cast").setView(list).setNegativeButton("Close",null).show()
    }
    private fun castContext():String{
        if(!isGroupChat())return ""
        val statuses=castStatus()
        val active=selected.joinToString(", "){cards.getJSONObject(it).optString("name")}
        val inactive=statuses.keys().asSequence().mapNotNull{k->statuses.optJSONObject(k)}.filter{it.optString("state")!="Active"}.joinToString("\n"){it.optString("name")+": "+it.optString("state")+" "+it.optString("reason").take(150)}
        return "\nScene participants: "+active+"\nDo not portray absent, removed or deceased characters as currently present.\n"+inactive.take(900)
    }
    private fun generate(user:String?){
        if(!ready||busy){toast("Load a model or wait for generation");return}
        if(selected.isEmpty()){toast("No active characters. Add someone using Cast.");return}
        if(user!=null){turnNumber++;history.put(JSONObject().put("role","user").put("name",prefs.getString("userName","You")?:"You").put("text",user));persist();render()}
        val chosen=when(mode){
            0->selected.firstOrNull{user?.contains(cards.getJSONObject(it).optString("name"),true)==true}?:selected[cursor++ % selected.size]
            2->selected.random()
            else->selected[cursor++ % selected.size]
        }
        if(mode==3){StudioSheet().setTitle("Chi parla?").setItems(selected.map{cards.getJSONObject(it).optString("name")}.toTypedArray()){_,i->reply(selected[i])}.show()}else reply(chosen)
    }
    private fun reply(index:Int){
        val target=evaluateDionaea()
        perform {
            if(target in 0..2){val file=assignedMode(target);if(file!=null){val prior=model;val priorMode=activeDionaea();try{activate(file);assignDionaea(target,file);lastSwitchAt=turnNumber;automaticFrom=priorMode;automaticAt=turnNumber;suggestedMode=-1;previousSuggestion=-1;refreshDionaea()}catch(e:CancellationException){throw e}catch(e:Exception){if(prior!=null)activate(prior)else throw e}}}
            var next=index
            repeat(if(mode==3) 1 else autoTurns.coerceAtMost(selected.size)) {
                replyOnce(next)
                next=if(mode==2) selected.filter{it!=next}.randomOrNull()?:next else selected[(selected.indexOf(next)+1)%selected.size]
            }
        }
    }
    private suspend fun replyOnce(index:Int){
        val card=cards.getJSONObject(index);val name=card.optString("name")
        run {
            setStatus("Generating • "+name)
            val recent=(maxOf(0,history.length()-12) until history.length()).joinToString("\n"){val m=history.getJSONObject(it);m.optString("name")+": "+m.optString("text").takeLast(1200)}.takeLast(4500)
            val all=books();val associated=(0 until all.length()).map{all.getJSONObject(it)}.firstOrNull{it.optString("id")==card.optString("lorebook_id")};val lore=associated?.optJSONArray("entries")?:card.optJSONObject("character_book")?.optJSONArray("entries")
            val relevant=mutableListOf<String>()
            if(lore!=null){
                val ordered=(0 until lore.length()).mapNotNull{lore.optJSONObject(it)}.sortedByDescending{it.optInt("priority",it.optInt("insertion_order",0))}
                var remaining=1200
                for(e in ordered){
                    if(!e.optBoolean("enabled",true))continue
                    val keys=e.optJSONArray("keys")?:JSONArray()
                    val secondary=e.optJSONArray("secondary_keys")?:JSONArray()
                    val scan=recent.takeLast(e.optInt("scan_chars",4500).coerceIn(100,4500))
                    val primary=e.optBoolean("constant")||(0 until keys.length()).any{keys.optString(it).isNotBlank()&&scan.contains(keys.optString(it),true)}
                    val second=!e.optBoolean("selective")||(0 until secondary.length()).any{secondary.optString(it).isNotBlank()&&scan.contains(secondary.optString(it),true)}
                    if(primary&&second&&kotlin.random.Random.nextInt(100)<e.optInt("probability",100).coerceIn(0,100)&&remaining>0){
                        val content=e.optString("content").take(minOf(remaining,e.optInt("max_chars",1200).coerceIn(1,1200)));relevant.add(content);remaining-=content.length
                    }
                }
            }
            val prompt="Roleplay only as "+name+". Do not speak for other participants."+castContext()+"\n"+card.optString("description").take(3500)+"\n"+(card.optString("personality")+"\\nCostume: "+card.optString("costume")+"\\nRules: "+card.optString("rulebook")).take(1600)+"\n"+card.optString("scenario").take(1000)+"\n"+relevant.joinToString("\n").take(1200)+"\nMemory: "+(prefs.getString("memory","")?:"").take(800)+"\nUser profile: "+(prefs.getString("userName","You")?:"You")+" "+(prefs.getString("userDescription","")?:"").take(600)+"\nExample dialogue: "+card.optString("mes_example").take(1200)+"\nConversation:\n"+recent+"\nRespond as "+name+"."
            val out=StringBuilder();val started=android.os.SystemClock.elapsedRealtime();lastChunks=0;lastPromptChars=prompt.length+card.optString("post_history_instructions").length
            check(model!=null){"No model loaded"}
            engine.setSystemPrompt(card.optString("system_prompt").ifBlank{"You are a roleplay engine. Follow the selected character definition and respond only as that character."})
            engine.sendUserPrompt((prompt+"\n"+card.optString("post_history_instructions")).replace("{{char}}",name).replace("{{user}}",prefs.getString("userName","You")?:"You"),maxTokens).collect{token->out.append(token);lastChunks++;render(name+": "+out)}
            if(out.isBlank()) error("Model returned no tokens. Reload the model and try a shorter character definition.")
            lastSeconds=(android.os.SystemClock.elapsedRealtime()-started)/1000.0
            if(out.isNotBlank()){val m=JSONObject().put("role","assistant").put("speaker",index).put("name",name).put("text",out.toString());if(pendingSpeaker==index){val a=pendingAlternatives?:JSONArray();a.put(out.toString());m.put("alternatives",a)};history.put(m);persist()}
            render();setStatus("Ready • "+model?.name)
        }
    }
    private fun settingsDialog(){
        if(busy)return
        val box=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
        val turns=EditText(this).apply{hint="Risposte per turno (1-5)";inputType=2;setText(autoTurns.toString())}
        val tokens=EditText(this).apply{hint="Token massimi (64-512)";inputType=2;setText(maxTokens.toString())}
        box.addView(TextView(this).apply{text="Risposte del gruppo per messaggio"});box.addView(turns)
        box.addView(TextView(this).apply{text="Token massimi per risposta"});box.addView(tokens)
        StudioSheet().setTitle("Parametri di generazione").setView(box).setPositiveButton("Salva"){_,_->
            autoTurns=(turns.text.toString().toIntOrNull()?:1).coerceIn(1,5)
            maxTokens=(tokens.text.toString().toIntOrNull()?:256).coerceIn(64,512)
            prefs.edit().putInt("autoTurns",autoTurns).putInt("maxTokens",maxTokens).apply()
        }.setNegativeButton("Annulla",null).show()
    }
    private fun memorySlots()=JSONArray(prefs.getString("memorySlots","[]")?:"[]")
    private fun saveSlots(slots:JSONArray){prefs.edit().putString("memorySlots",slots.toString()).apply()}
    private fun saveMemorySlot(){
        if(busy||activeSession !in 0 until sessions.length()){toast("Open a conversation first");return}
        val field=EditText(this).apply{setText(sessions.getJSONObject(activeSession).optString("title")+" · Save");setSingleLine(true)}
        StudioSheet().setTitle("Save story checkpoint").setView(field).setPositiveButton("Save"){_,_->
            persist()
            val snapshot=JSONObject(sessions.getJSONObject(activeSession).toString())
            snapshot.put("slotName",field.text.toString().ifBlank{"Checkpoint"}).put("savedAt",System.currentTimeMillis())
            snapshot.put("profile",JSONObject(prefs.getString("userProfile","{}")?:"{}"))
            val participants=JSONArray();selected.forEach{i->participants.put(JSONObject().put("index",i).put("name",cards.getJSONObject(i).optString("name")))}
            snapshot.put("participants",participants)
            val all=memorySlots();all.put(snapshot);saveSlots(all);toast("Checkpoint saved")
        }.setNegativeButton("Cancel",null).show()
    }
    private fun memorySlotDialog(){
        if(busy)return
        val all=memorySlots()
        val labels=arrayOf("＋ Save current story")+Array(all.length()){i->val a=all.getJSONObject(i);a.optString("slotName")+" · "+(a.optJSONArray("history")?.length()?:0)+" messages"}
        StudioSheet().setTitle("Memory slots").setItems(labels){_,j->
            if(j==0)saveMemorySlot()else{
                val slot=all.getJSONObject(j-1)
                StudioSheet().setTitle(slot.optString("slotName")).setItems(arrayOf("Resume as new conversation","Load memory only","Rename","Delete")){_,choice->
                    when(choice){
                        0->{
                            val ids=slot.optJSONArray("selected")?:JSONArray()
                            val participants=slot.optJSONArray("participants")?:JSONArray()
                            val valid=ids.length()>0&&(0 until ids.length()).all{k->val idx=ids.optInt(k,-1);idx in 0 until cards.length()&&(participants.optJSONObject(k)?.optString("name")?:cards.getJSONObject(idx).optString("name"))==cards.getJSONObject(idx).optString("name")}
                            if(!valid){toast("Saved participants no longer match the library")}else{
                                persist();val copy=JSONObject(slot.toString());copy.put("title",slot.optString("slotName"));sessions.put(copy)
                                val newIndex=sessions.length()-1
                                slot.optJSONObject("profile")?.takeIf{it.optString("name").isNotBlank()}?.let{activatePersona(it)}
                                openSession(newIndex)
                            }
                        }
                        1->if(activeSession !in 0 until sessions.length())toast("Open a conversation first")else StudioSheet().setTitle("Replace current pinned memory?").setPositiveButton("Load"){_,_->prefs.edit().putString("memory",slot.optString("memory")).apply();persist();toast("Memory loaded")}.setNegativeButton("Cancel",null).show()
                        2->{val field=EditText(this).apply{setText(slot.optString("slotName"))};StudioSheet().setTitle("Rename checkpoint").setView(field).setPositiveButton("Save"){_,_->slot.put("slotName",field.text.toString().ifBlank{"Checkpoint"});saveSlots(all);memorySlotDialog()}.show()}
                        3->StudioSheet().setTitle("Delete checkpoint?").setPositiveButton("Delete"){_,_->all.remove(j-1);saveSlots(all);memorySlotDialog()}.setNegativeButton("Cancel",null).show()
                    }
                }.show()
            }
        }.show()
    }
    private fun memoryDialog(){
        if(busy)return
        val field=EditText(this).apply{hint="Facts to remember";minLines=4;setText(prefs.getString("memory",""))}
        StudioSheet().setTitle("Conversation memory").setView(field).setPositiveButton("Save"){_,_->prefs.edit().putString("memory",field.text.toString()).apply();persist()}.setNeutralButton("Slots"){_,_->memorySlotDialog()}.setNegativeButton("Cancel",null).show()
    }
    private fun portableCard(i:Int):JSONObject{
        val d=JSONObject(cards.getJSONObject(i).toString())
        val all=books()
        val book=(0 until all.length()).mapNotNull{all.optJSONObject(it)}.firstOrNull{it.optString("id")==d.optString("lorebook_id")&&d.optString("lorebook_id").isNotBlank()}
        if(book!=null)d.put("character_book",JSONObject(book.toString()))
        d.remove("lorebook_id")
        return JSONObject().put("spec","chara_card_v2").put("spec_version","2.0").put("data",d)
    }
    private fun encodeShare(i:Int):String{
        val bytes=java.io.ByteArrayOutputStream()
        java.util.zip.GZIPOutputStream(bytes).use{it.write(portableCard(i).toString().toByteArray(Charsets.UTF_8))}
        return "CS1-"+android.util.Base64.encodeToString(bytes.toByteArray(),android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING)
    }
    private fun importShare(){
        if(busy)return
        val field=EditText(this).apply{hint="CS1-...";minLines=4;maxLines=8}
        StudioSheet().setTitle("Import share code").setView(field).setPositiveButton("Import"){_,_->try{
            val code=field.text.toString().filterNot{it.isWhitespace()}
            require(code.startsWith("CS1-")&&code.length<=4000000){"Invalid or oversized share code"}
            val compressed=android.util.Base64.decode(code.substring(4),android.util.Base64.URL_SAFE)
            val out=java.io.ByteArrayOutputStream()
            java.util.zip.GZIPInputStream(compressed.inputStream()).use{stream->val buffer=ByteArray(8192);while(true){val n=stream.read(buffer);if(n<0)break;require(out.size()+n<=8000000){"Share code expands beyond size limit"};out.write(buffer,0,n)}}
            val data=JSONObject(out.toString("UTF-8")).getJSONObject("data")
            require(data.optString("name").isNotBlank()){"Missing character name"}
            data.remove("lorebook_id");cards.put(data);persist();editCard(cards.length()-1)
        }catch(e:Exception){showError(e)}}.setNegativeButton("Cancel",null).show()
    }
    private var sharedCardJson=""
    private val shareCardFile=registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")){uri->
        if(uri!=null)try{contentResolver.openOutputStream(uri)!!.bufferedWriter().use{it.write(sharedCardJson)};toast("Character exported")}catch(e:Exception){showError(e)}
        sharedCardJson=""
    }
    private fun shareCharacter(i:Int){
        if(busy)return
        StudioSheet().setTitle("Share character").setItems(arrayOf("Export portable JSON file","Copy offline share code","Send offline share code")){_,choice->try{
            if(choice==0){sharedCardJson=portableCard(i).toString();shareCardFile.launch("CharacterStudio-character.json")}
            else{val code=encodeShare(i);if(choice==1){(getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("Character Studio",code));toast("Share code copied")}else{require(code.length<300000){"Code too large for sharing; export JSON instead"};startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT,code),"Share character"))}}
        }catch(e:Exception){showError(e)}}.show()
    }
    private suspend fun fetchJson(address:String):String=withContext(Dispatchers.IO){
        val conn=URL(address).openConnection() as HttpURLConnection
        conn.connectTimeout=15000;conn.readTimeout=20000
        try{require(conn.responseCode in 200..299){"HTTP "+conn.responseCode};conn.inputStream.bufferedReader().use{it.readText()}}finally{conn.disconnect()}
    }
    private fun searchModels(initialPurpose:Int=0){
        if(busy){toast("Operation in progress");return}
        val p=resetPage("hf","Hugging Face",false)
        val field=EditText(this).apply{hint="Search GGUF models";setSingleLine(true);setTextColor(0xffcdd6f4.toInt());setHintTextColor(muted);background=rounded(panel,16);setPadding(dp(14),dp(12),dp(14),dp(12))}
        addCard(p,field)
        val author=EditText(this).apply{hint="Author (optional)";setSingleLine(true);setTextColor(0xffcdd6f4.toInt());setHintTextColor(muted);background=rounded(panel,16);setPadding(dp(14),dp(12),dp(14),dp(12))}
        addCard(p,author)
        val sort=Spinner(this).apply{adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,arrayOf("Relevance","Downloads","Likes","Recently updated"))}
        p.addView(sort)
        heading(p,"Purpose")
        val purposes=arrayOf("All models","Chatting","Romance","Adult")
        val terms=arrayOf(arrayOf(""),arrayOf("instruct","assistant","roleplay"),arrayOf("romance","romantic"),arrayOf("adult","nsfw"))
        val category=Spinner(this).apply{adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,purposes);setSelection(initialPurpose.coerceIn(0,purposes.lastIndex))}
        p.addView(category)
        p.addView(textView("Categories use repository names and metadata, not quality benchmarks.",12f,muted))
        val results=column()
        var queryJob:Job?=null
        fun load(){
            queryJob?.cancel()
            results.removeAllViews();results.addView(textView("Loading…",14f,muted))
            val query=field.text.toString().trim();val chosen=category.selectedItemPosition.coerceIn(0,purposes.lastIndex)
            val who=java.net.URLEncoder.encode(author.text.toString().trim(),"UTF-8")
            val order=arrayOf("","&sort=downloads&direction=-1","&sort=likes&direction=-1","&sort=lastModified&direction=-1")[sort.selectedItemPosition.coerceIn(0,3)]
            queryJob=lifecycleScope.launch{
                try{
                    val merged=linkedMapOf<String,JSONObject>()
                    val searches=if(query.isNotBlank())arrayOf(query)else terms[chosen]
                    for(term in searches){
                        val q=java.net.URLEncoder.encode(term,"UTF-8")
                        val batch=JSONArray(fetchJson("https://huggingface.co/api/models?filter=gguf&limit=50&full=true&search="+q+(if(who.isBlank())"" else "&author="+who)+order))
                        for(j in 0 until batch.length()){
                            val obj=batch.getJSONObject(j);val id=obj.optString("id",obj.optString("modelId"))
                            val metadata=(id+" "+obj.optJSONArray("tags").toString()).lowercase(java.util.Locale.ROOT)
                            if(id.isNotBlank()&&(chosen==0||terms[chosen].any{metadata.contains(it)}))merged[id]=obj
                        }
                    }
                    val entries=when(sort.selectedItemPosition){1->merged.values.sortedByDescending{it.optLong("downloads")};2->merged.values.sortedByDescending{it.optLong("likes")};3->merged.values.sortedByDescending{it.optString("lastModified")};else->merged.values.toList()}
                    val data=JSONArray(entries.take(100))
                    if(screen!="hf")return@launch
                    results.removeAllViews()
                    for(i in 0 until data.length()){
                        val obj=data.getJSONObject(i);val id=obj.optString("id",obj.optString("modelId"))
                        if(id.isBlank())continue
                        addCard(results,card(id.substringAfter("/"),id.substringBefore("/")+" · ↓ "+obj.optLong("downloads")+" · ♡ "+obj.optLong("likes")){queryJob?.cancel();listWeights(id)})
                    }
                    if(data.length()==0)results.addView(textView("No matching models found. Try All models.",14f,muted))
                }catch(e:CancellationException){throw e}catch(e:Exception){results.removeAllViews();results.addView(textView("Search failed: "+e.message,14f,muted))}
            }
        }
        val row=LinearLayout(this);button(row,"Search"){load()};addCard(p,row);p.addView(results)
        field.setOnEditorActionListener{_,_,_->load();true}
        load()
    }
    private fun listWeights(id:String){
        val p=resetPage("weights","Quantizzazioni",false)
        heading(p,id)
        val am=getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
        val mem=android.app.ActivityManager.MemoryInfo().also{am.getMemoryInfo(it)}
        val storage=android.os.StatFs(modelDir().absolutePath).availableBytes
        val cores=Runtime.getRuntime().availableProcessors()
        val budget=(minOf(mem.availMem*0.60,mem.totalMem*0.48)-512.0*1024*1024).coerceAtLeast(0.0)
        fun gb(n:Long)=String.format(java.util.Locale.ITALY,"%.2f GB",n/1e9)
        val chip=if(android.os.Build.VERSION.SDK_INT>=31)android.os.Build.SOC_MODEL else android.os.Build.HARDWARE
        addCard(p,card("Analisi del dispositivo",chip+" · "+cores+" core disponibili\nRAM libera: "+gb(mem.availMem)+" / "+gb(mem.totalMem)+"\nSpazio libero: "+gb(storage)+"\nMargine di sicurezza RAM · stima, non benchmark"){toast("La memoria necessaria dipende anche dal contesto e dal motore di inferenza")})
        val loading=textView("Caricamento dei file…",14f,muted);p.addView(loading)
        lifecycleScope.launch{
            try{
                val obj=JSONObject(fetchJson("https://huggingface.co/api/models/"+id+"?blobs=true"))
                if(screen!="weights")return@launch
                p.removeView(loading)
                val siblings=obj.optJSONArray("siblings")?:JSONArray()
                val files=(0 until siblings.length()).map{siblings.getJSONObject(it)}.filter{it.optString("rfilename").endsWith(".gguf",true)}
                fun quant(name:String)=Regex("(?i)(IQ[1-4]_[A-Z0-9_]+|Q[2-8](?:_[A-Z0-9]+)*|BF16|F16|F32)(?=\\.gguf$)").find(name)?.value?.uppercase(java.util.Locale.ROOT)?:""
                fun score(q:String):Int=when(q){"Q4_K_M"->100;"Q5_K_M"->if(cores>=6)105 else 85;"Q4_K_S"->95;"Q4_0"->90;"Q5_0","Q5_K_S"->88;"Q6_K"->80;"Q3_K_M"->75;"Q3_K_S","Q3_K_L"->72;"Q8_0"->65;"Q2_K"->50;else->0}
                fun fits(item:JSONObject):Boolean{val bytes=item.optLong("size",0);return bytes>0&&bytes*1.25<=budget&&bytes+200000000L<storage}
                fun usage(item:JSONObject):Double=if(budget>0&&item.optLong("size",0)>0)item.optLong("size")*1.25/budget*100 else Double.NaN
                val compatible=files.filter{fits(it)&&score(quant(it.optString("rfilename")))>0}
                val ideal=compatible.filter{usage(it) in 55.0..65.0}
                val recommended=ideal.minByOrNull{kotlin.math.abs(usage(it)-60.0)}?:compatible.filter{usage(it)<55.0}.maxByOrNull{usage(it)}
                if(recommended==null)addCard(p,textView("Nessuna quantizzazione consigliabile entro il margine di sicurezza.",14f,muted))
                for(item in files){
                    val name=item.optString("rfilename");val size=item.optLong("size",0);val q=quant(name)
                    val quality=when{q.startsWith("Q2")||q.startsWith("IQ2")->"Qualità ridotta";q.startsWith("Q3")||q.startsWith("IQ3")->"Qualità discreta";q.startsWith("Q4")||q.startsWith("IQ4")->"Buon equilibrio";q.startsWith("Q5")->"Qualità superiore";q.startsWith("Q6")||q.startsWith("Q8")||q=="F16"||q=="BF16"->"Alta qualità, più memoria";else->"Prestazioni non stimate"}
                    val percent=usage(item)
                    val best=item===recommended
                    val diskOk=size>0&&size+200000000L<storage
                    val symbol=when{size<=0->"?";!diskOk->"↑";!percent.isFinite()->"↑";best->"✓";recommended!=null&&size<recommended.optLong("size")->"↓";recommended!=null&&size>recommended.optLong("size")->"↑";percent<55->"↓";percent>65->"↑";else->"•"}
                    val tint=when{symbol=="✓"->0xffa6e3a1.toInt();!diskOk||!percent.isFinite()->0xfffab387.toInt();percent>100->0xfff38ba8.toInt();symbol=="↑"->0xfffab387.toInt();symbol=="↓"->accent;else->muted}
                    val pct=if(percent.isFinite())String.format(java.util.Locale.ITALY,"%.0f%%",percent)else "—"
                    val hint=when{size<=0->"Dimensione ignota";!diskOk->"Spazio insufficiente";best->if(percent<55)"Consigliato · alternativa più leggera" else "Consigliato · consumo ideale";!percent.isFinite()->"Budget RAM insufficiente";percent>100->"Supera il budget RAM sicuro";symbol=="↓"->"Puoi salire di qualità";symbol=="↑"->"Preferibile una versione più leggera";else->"Alternativa"}
                    val tile=LinearLayout(this@MainActivity).apply{
                        gravity=Gravity.CENTER_VERTICAL;setPadding(dp(14),dp(14),dp(14),dp(14))
                        background=rounded(if(best)0xff294c63.toInt() else panel,20).apply{if(best)setStroke(dp(2),tint)}
                        val details=column()
                        details.addView(textView(name,15f,accent).apply{setTypeface(null,1)})
                        details.addView(textView((if(size>0)gb(size)+" · " else "")+quality,12f,muted))
                        details.addView(textView(hint,12f,tint))
                        addView(details,LinearLayout.LayoutParams(0,-2,1f))
                        addView(textView(symbol+" "+pct,19f,tint).apply{setTypeface(null,1);setPadding(dp(10),0,0,0)},LinearLayout.LayoutParams(-2,-2))
                        setOnClickListener{if(size>0&&!diskOk)toast("Spazio libero insufficiente")else downloadDialog("https://huggingface.co/"+id+"/resolve/main/"+name)}
                    }
                    addCard(p,tile)
                }
                if(files.isEmpty())p.addView(textView("Nessun GGUF disponibile",14f,muted))
            }catch(e:Exception){loading.text="Errore: "+e.message;if(loading.parent==null)p.addView(loading)}
        }
    }
    private fun render(extra:String=""){
        if(screen!="chat"||!::transcript.isInitialized)return
        transcript.text=(0 until history.length()).joinToString("\n\n"){val m=history.getJSONObject(it);m.optString("name")+": "+m.optString("text")}+if(extra.isEmpty())"" else "\n\n"+extra
        scroll.post{scroll.fullScroll(View.FOCUS_DOWN)}
    }
    private fun persist(){if(activeSession in 0 until sessions.length()){sessions.getJSONObject(activeSession).put("history",history).put("selected",JSONArray(selected)).put("memory",prefs.getString("memory","")).put("turnMode",mode)};prefs.edit().putString("cards",cards.toString()).putString("history",history.toString()).putString("selected",JSONArray(selected).toString()).putString("sessions",sessions.toString()).putInt("activeSession",activeSession).putInt("mode",mode).apply()}
    override fun onDestroy(){speech?.shutdown();job?.cancel();if(isFinishing && ::engine.isInitialized)engine.destroy();super.onDestroy()}
}
