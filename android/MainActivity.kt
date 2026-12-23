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
    private var responseWork=false
    private var downloadWork=false
    private fun syncBackgroundWork(){
        StudioWorkService.update(this,responseWork,downloadWork)
    }
    private fun requestWorkNotifications(){
        if(android.os.Build.VERSION.SDK_INT>=33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED && !prefs.getBoolean("askedWorkNotifications",false)){
            prefs.edit().putBoolean("askedWorkNotifications",true).apply()
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),731)
        }
    }
    override fun onNewIntent(intent:android.content.Intent){
        super.onNewIntent(intent);setIntent(intent);openWorkDestination(intent)
    }
    private fun openWorkDestination(intent:android.content.Intent?){
        val destination=intent?.getStringExtra("workDestination")?:return
        intent.removeExtra("workDestination")
        if(destination=="downloads"){openDownloads();return}
        val session=intent.getIntExtra("workSession",-1)
        if(session==activeSession&&session>=0){showChat()}
        else if(session in 0 until sessions.length()&&!busy){openSession(session)}
    }
    private lateinit var engine: InferenceEngine
    private lateinit var status: TextView
    private lateinit var messageList: LinearLayout
    private var streamingText:TextView?=null
    private var renderedHistory=""
    private var lastFirstToken=0.0
    private var lastLoadSeconds=0.0
    private var lastOutputChars=0
    private var lastStreamUpdate=0L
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
    private val navigationStack=mutableListOf<()->Unit>()
    private var currentRoute:(()->Unit)?=null
    private var navigatingBack=false
    private var enginePrefix=""
    private var engineHistory=""
    private var engineSession=-2
    private fun invalidateEngineContext(){enginePrefix="";engineHistory="";engineSession=-2}
    private fun navigateBack(){
        if(navigationStack.isEmpty()){if(screen!="home")showHome();return}
        val route=navigationStack.removeAt(navigationStack.lastIndex)
        navigatingBack=true
        try{route()}finally{navigatingBack=false}
    }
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
        if (uri != null && requireSharedAccess()) perform { 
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
        onBackPressedDispatcher.addCallback(this,object:androidx.activity.OnBackPressedCallback(true){
            override fun handleOnBackPressed(){navigateBack()}
        })
        restoreTransfers()
        showHome();openWorkDestination(intent)
        lifecycleScope.launch {
            try {
                engine=withContext(Dispatchers.Default){ AiChat.getInferenceEngine(applicationContext) }
                withTimeout(30000){ engine.state.first { it is InferenceEngine.State.Initialized || it is InferenceEngine.State.ModelReady } }
                setStatus("Nessun modello caricato")
                initializing=false
                val last=prefs.getString("lastModel",null)?.let{findModel(it)}
                if(last?.isFile==true)setStatus("Modello disponibile • "+last.name)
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
        val previous=screen
        if(!navigatingBack&&which!=previous){
            if(which=="home")navigationStack.clear()
            else currentRoute?.let{navigationStack.add(it);if(navigationStack.size>30)navigationStack.removeAt(0)}
        }
        screen=which;shell.removeAllViews()
        currentRoute=when(which){
            "home"->{ {showHome()} }; "chat"->{ {showChat()} }; "models"->{ {models()} }; "hf"->{ {searchModels()} }
            "weights"->{ val id=lastWeightsId; {listWeights(id)} }; "downloads"->{ {showDownloads()} }
            "characters"->{ {showCharacters()} }; "settings"->{ {showSettings()} }; "lore"->{ {loreDialog()} }; "personas"->{ {personaLibrary()} }
            else->{ {showHome()} }
        }
        val header=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
        if(which!="home"){header.addView(textView("‹",32f,accent).apply{gravity=Gravity.CENTER;setOnClickListener{navigateBack()}},LinearLayout.LayoutParams(dp(48),dp(48)))}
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
        if(which=="weights"||which=="hf"||which=="models"||which=="home"){
            val downloadBar=LinearLayout(this).apply{gravity=Gravity.START}
            val downloadButton=Button(this).apply{text="↓ Download";isAllCaps=false;setTextColor(accent);backgroundTintList=ColorStateList.valueOf(panel);setOnClickListener{openDownloads()}}
            downloadBar.addView(downloadButton,LinearLayout.LayoutParams(dp(140),dp(48)))
            shell.addView(downloadBar)
        }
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
            val startRow=LinearLayout(this@MainActivity).apply{orientation=LinearLayout.HORIZONTAL}
            val single=Button(this@MainActivity).apply{text="Chat singola";isAllCaps=false;setTextColor(bg);backgroundTintList=ColorStateList.valueOf(accent);setOnClickListener{newSession(false)}}
            val group=Button(this@MainActivity).apply{text="Chat di gruppo";isAllCaps=false;setTextColor(accent);backgroundTintList=ColorStateList.valueOf(panel);setOnClickListener{newSession(true)}}
            startRow.addView(single,LinearLayout.LayoutParams(0,dp(54),1f).apply{marginEnd=dp(4)})
            startRow.addView(group,LinearLayout.LayoutParams(0,dp(54),1f).apply{marginStart=dp(4)})
            addView(startRow,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(14)})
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
        pair(tile("◇","Personaggi",cards.length().toString()+" nella raccolta",0xffcba6f7.toInt()){showCharacters()},tile("▤","Grimorio","Contesto e mondi",0xffa6e3a1.toInt()){loreDialog()})
        addCard(p,tile("⬡","Modelli GGUF",if(ready)"Modello attivo" else "Inferenza locale",0xfffab387.toInt()){models()})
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
        if(group){val checked=BooleanArray(names.size);dialog.setMultiChoiceItems(names,checked){_,i,v->checked[i]=v}.setPositiveButton("Create"){_,_->val indexes=checked.indices.filter{checked[it]}.take(10);if(indexes.size<2)toast("Select at least two characters")else startSession(indexes)}}else dialog.setItems(names){_,i->val c=cards.getJSONObject(i);val alt=c.optJSONArray("alternate_greetings")?:JSONArray();val greetings=(listOf(c.optString("first_mes"))+(0 until alt.length()).map{alt.optString(it)}).filter{it.isNotBlank()}.distinct();startSession(listOf(i),greetings.randomOrNull())}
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
        return if(n.isBlank())null else findModel(n)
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
    private fun resetDionaeaContext(){invalidateEngineContext();suggestedMode=-1;previousSuggestion=-1;automaticFrom=-1;evaluatedAt=turnNumber;lastSwitchAt=turnNumber-5;refreshDionaea()}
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
        val files=modelFiles()
        val choices=arrayOf("Find a model on Hugging Face")+files.map{it.name}.toTypedArray()
        StudioSheet().setTitle(dionaeaNames[i]+" model").setItems(choices){_,j->
            if(j==0){modeDownload=i;searchModels(i+1)}else{val file=files[j-1];perform{activate(file);assignDionaea(i,file);showChat()}}
        }.show()
    }
    private fun showChat(){
        val title=sessions.optJSONObject(activeSession)?.optString("title")?.takeIf{it.isNotBlank()}?:selected.joinToString(", "){cards.getJSONObject(it).optString("name")}
        val p=resetPage("chat",title,false);p.setBackgroundColor(when(prefs.getInt("chatBg",0)){1->0xff142335.toInt();2->0xff101010.toInt();else->bg})
        val toolbar=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL;orientation=LinearLayout.HORIZONTAL}
        val avatars=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
        selected.forEach{i->
            val tile=LinearLayout(this).apply{
                gravity=Gravity.CENTER_VERTICAL
                addView(avatarView(cards.getJSONObject(i),50).apply{setOnClickListener{if(isGroupChat())castMemberMenu(i)else if(!busy)editCard(i)}})
                if(isGroupChat())addView(textView("⋮",22f,accent).apply{gravity=Gravity.CENTER;contentDescription="Change status of "+cards.getJSONObject(i).optString("name");setOnClickListener{castMemberMenu(i)}},LinearLayout.LayoutParams(dp(28),dp(48)))
            }
            avatars.addView(tile)
        }
        toolbar.addView(avatars,LinearLayout.LayoutParams(-2,-2).apply{marginEnd=dp(8)})
        fun tool(symbol:String,label:String,action:()->Unit){
            val icon=textView(symbol,25f,accent).apply{
                gravity=Gravity.CENTER
                background=rounded(panel,14)
                contentDescription=label
                if(android.os.Build.VERSION.SDK_INT>=26)tooltipText=label
                isFocusable=true
                setOnClickListener{action()}
            }
            toolbar.addView(icon,LinearLayout.LayoutParams(dp(48),dp(48)).apply{marginEnd=dp(5)})
        }
        tool("🗨️","Chat options"){StudioSheet().setTitle("Chat options").setItems(arrayOf("Continue","Reroll","Generation settings","Appearance","Messages")){_,i->when(i){0->generate(null);1->regenerate();2->settingsDialog();3->appearanceDialog();4->messageMenu()}}.show()}
        tool("🧠","Memory"){memoryDialog()}
        tool("🤖","Model"){models()}
        tool("📊","Statistics"){performanceDialog()}
        tool("👤","Identity"){personaLibrary()}
        tool("📋","Messages"){messageMenu()}
        if(isGroupChat())tool("👥","Cast"){chooseGroup()}
        tool("⚙️","Settings"){StudioSheet().setTitle("Session settings").setItems(arrayOf("Generation","Appearance","Dionaea","General settings")){_,i->when(i){0->settingsDialog();1->appearanceDialog();2->dionaeaSettings();3->showSettings()}}.show()}
        p.addView(HorizontalScrollView(this).apply{isHorizontalScrollBarEnabled=false;addView(toolbar);setPadding(0,dp(3),0,dp(8))})
        messageList=column();renderedHistory="";streamingText=null
        scroll=ScrollView(this).apply{addView(messageList);isFillViewport=true}
        p.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        val row=LinearLayout(this);input=EditText(this).apply{hint="Scrivi un messaggio...";setTextColor(0xffcdd6f4.toInt());setHintTextColor(muted);maxLines=5;background=rounded(panel);setPadding(dp(12),dp(12),dp(12),dp(12))}
        row.addView(input,LinearLayout.LayoutParams(0,-2,1f))
        send=Button(this).apply{text="➤";setTextColor(bg);backgroundTintList=ColorStateList.valueOf(accent);setOnClickListener{if(busy){job?.cancel();return@setOnClickListener};val msg=input.text.toString().trim();if(msg.isNotEmpty()){if(ready||savedChatModel()!=null){input.text.clear();generate(msg)}else{toast("Carica prima un modello GGUF");models()}}else toast("Scrivi un messaggio")}}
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
        perform(response=true){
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
            messageActions(i)
        }.show()
    }
    private fun messageActions(i:Int){
            if(busy||i !in 0 until history.length())return
            val m=history.getJSONObject(i)
            val choices=arrayOf("Edit","Pin to memory","Branch from here","Alternative replies","Delete message","Read aloud","Reroll reply","Move message","Copy")
            StudioSheet().setTitle("Azioni messaggio").setItems(choices){_,action->when(action){
                0->{val e=EditText(this).apply{minLines=4;setText(m.optString("text"))};StudioSheet().setTitle("Modifica messaggio").setView(e).setPositiveButton("Salva"){_,_->m.put("text",e.text.toString());persist();render()}.show()}
                1->{val old=prefs.getString("memory","")?:"";prefs.edit().putString("memory",(old+"\n"+m.optString("name")+": "+m.optString("text")).trim()).apply();persist();toast("Ricordo fissato")}
                2->{persist();val branch=JSONArray();for(j in 0..i)branch.put(JSONObject(history.getJSONObject(j).toString()));val source=sessions.optJSONObject(activeSession);val title=source?.optString("title")?:"Chat";val branched=JSONObject(source?.toString()?:"{}");activeSession=sessions.length();history=branch;sessions.put(branched.put("title",title+" · Branch"));persist();showChat()}
                3->{val alts=m.optJSONArray("alternatives");if(alts==null||alts.length()<2)toast("Nessuna alternativa salvata")else StudioSheet().setTitle("Risposte alternative").setItems(Array(alts.length()){j->(j+1).toString()+". "+alts.optString(j).take(100)}){_,j->m.put("text",alts.optString(j));persist();render()}.show()}
                4->StudioSheet().setTitle("Eliminare questo messaggio?").setPositiveButton("Elimina"){_,_->history.remove(i);persist();render()}.show()
                5->speakText(m.optString("text"))
                6->regenerate(i)
                7->moveMessage(i)
                8->copyMessage(m.optString("text"))
            }}.show()
    }
    private fun copyMessage(value:String){(getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("Message",value));toast("Copiato")}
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
        val body="RAM disponibile: "+(mi.availMem/1048576)+" MiB / "+(mi.totalMem/1048576)+" MiB\nRAM processo (PSS): "+(android.os.Debug.getPss()/1024)+" MiB\nUltima generazione: "+String.format(java.util.Locale.ITALY,"%.2f",lastSeconds)+" s\nCaricamento modello: "+String.format(java.util.Locale.ITALY,"%.2f",lastLoadSeconds)+" s\nTempo al primo frammento: "+String.format(java.util.Locale.ITALY,"%.2f",lastFirstToken)+" s\nFrammenti ricevuti: "+lastChunks+"\nVelocità stimata: "+String.format(java.util.Locale.ITALY,"%.2f",(lastOutputChars/4.0)/(lastSeconds-lastFirstToken).coerceAtLeast(0.1))+" token/s (stima da caratteri, non tokenizer)\nPrompt: "+lastPromptChars+" caratteri (token stimati: "+(lastPromptChars/4)+")\nLimite risposta: "+maxTokens+" token\nIl conteggio esatto del contesto non è esposto dal motore."
        StudioSheet().setTitle("Prestazioni").setView(textView(body,15f)).show()
    }
    private fun toast(value:String){Toast.makeText(this,value,Toast.LENGTH_SHORT).show()}
    private val catalog by lazy {
        val all=JSONArray()
        for(file in listOf("character_catalog.json","reference_characters.json","expanded_characters.json")){
            try{val src=JSONArray(assets.open(file).bufferedReader().use{it.readText()});for(i in 0 until src.length())all.put(src.getJSONObject(i))}
            catch(e:java.io.FileNotFoundException){android.util.Log.w("CharacterStudio","Missing catalog asset: "+file)}
        }
        all
    }
    private fun communityAuthors():JSONArray{
        val all=JSONArray()
        val saved=JSONArray(prefs.getString("communityAuthors","[]")?:"[]")
        val ids=(0 until catalog.length()).map{catalog.getJSONObject(it).optString("id")}.toSet()
        val replacements=mutableSetOf<String>()
        for(i in 0 until catalog.length()){
            val a=catalog.getJSONObject(i)
            if(a.optString("quality")=="expanded"||a.optString("quality")=="reference"){
                val items=a.optJSONArray("characters")?:JSONArray()
                for(j in 0 until items.length()){
                    val c=items.getJSONObject(j);val old=c.optJSONArray("replaces")?:JSONArray()
                    for(k in 0 until old.length())replacements.add(old.getString(k))
                }
            }
        }
        for(i in 0 until catalog.length()){
            val a=JSONObject(catalog.getJSONObject(i).toString())
            if(a.optString("id").startsWith("fan-pack-")||a.optString("id")=="fan-alien-hunter-v1"){
                val items=a.optJSONArray("characters")?:JSONArray();val kept=JSONArray()
                for(j in 0 until items.length()){val c=items.getJSONObject(j);if(!replacements.contains(a.optString("id")+"/"+c.optString("name")))kept.put(c)}
                if(kept.length()==0)continue
                a.put("characters",kept).put("name",a.optString("name")+" (Drafts)").put("quality","draft")
            }
            all.put(a)
        }
        for(i in 0 until saved.length()){val a=saved.optJSONObject(i)?:continue;if(a.optString("id") !in ids)all.put(a)}
        return all
    }
    private fun importReferenceText(){
        if(busy)return
        val field=EditText(this).apply{hint="Paste Name: ... and Introduction: ...";minLines=6;maxLines=16}
        StudioSheet().setTitle("Import plain-text character").setView(field).setPositiveButton("Import"){_,_->try{
            val raw=field.text.toString()
            require(raw.isNotBlank()&&raw.length<=250000){"Paste one character, up to 250,000 characters"}
            val name=Regex("(?m)^Names?:[ \\t]*(.+)$").find(raw)?.groupValues?.get(1)?.trim()?.trimEnd('.')?:error("Missing Name: or Names: line")
            val split=Regex("(?m)^[ \\t]*Introduction:[ \\t]*$").find(raw)?.range?.first?:raw.length
            val definition=raw.substring(0,split).trim()
            val examples=raw.substring(split).trim()
            val card=JSONObject().put("name",name).put("description",definition).put("mes_example",examples).put("source_text",raw).put("creator","Personal collection")
            val intro=Regex("(?m)^\\{\\{char}}:[ \\t]*(.+)$").find(examples)?.groupValues?.get(1)
            if(intro!=null)card.put("first_mes",intro)
            cards.put(card);persist();editCard(cards.length()-1)
        }catch(e:Exception){showError(e)}}.setNegativeButton("Cancel",null).show()
    }
    private fun saveAuthors(a:JSONArray){val local=JSONArray();val ids=(0 until catalog.length()).map{catalog.getJSONObject(it).optString("id")}.toSet();for(i in 0 until a.length()){val item=a.getJSONObject(i);if(item.optString("id") !in ids)local.put(item)};prefs.edit().putString("communityAuthors",local.toString()).apply()}
    private var showDraftCatalog=false
    private fun communityLibrary(){
        val p=resetPage("community","Community Library",false)
        addCard(p,card("＋ Add creator","Import a creator collection or create a local profile"){communityImport()})
        val all=communityAuthors()
        val draftCount=(0 until all.length()).map{all.getJSONObject(it)}.filter{it.optString("quality")=="draft"}.sumOf{it.optJSONArray("characters")?.length()?:0}
        addCard(p,card(if(showDraftCatalog)"Hide draft archive" else "Show draft archive ("+draftCount+")","Short profiles, not part of the expanded collection"){showDraftCatalog=!showDraftCatalog;communityLibrary()})
        val order=(0 until all.length()).sortedBy{when(all.getJSONObject(it).optString("quality")){"reference"->0;"expanded"->1;"draft"->3;else->2}}
        for(i in order){
            val author=all.getJSONObject(i)
            if(author.optString("quality")=="draft"&&!showDraftCatalog)continue
            val row=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL;background=rounded(panel);setPadding(dp(12),dp(10),dp(12),dp(10))}
            row.addView(avatarView(author,48))
            val info=column();info.setPadding(dp(12),0,0,0);info.addView(textView(author.optString("name"),17f,accent));info.addView(textView((author.optJSONArray("characters")?.length()?:0).toString()+" characters · "+author.optString("quality","community"),12f,muted));row.addView(info,LinearLayout.LayoutParams(0,-2,1f));row.setOnClickListener{creatorProfile(i)};addCard(p,row)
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
        if(tab==0&&items.length()>0)addCard(p,card("Import all ("+items.length()+")","Existing characters are kept unchanged"){
            var added=0
            for(j in 0 until items.length()){
                val raw=items.optJSONObject(j)?:continue;val item=raw.optJSONObject("data")?:raw;val name=item.optString("name")
                if(name.isBlank()||(0 until cards.length()).any{cards.getJSONObject(it).optString("name").equals(name,true)})continue
                val copy=JSONObject(item.toString()).put("creator",item.optString("creator").ifBlank{author.optString("name")}).put("creator_url",link);copy.remove("lorebook_id");cards.put(copy);added++
            }
            persist();toast("Imported "+added+"; skipped existing "+(items.length()-added))
        })
        for(j in 0 until items.length()){
            val raw=items.optJSONObject(j)?:continue
            val item=raw.optJSONObject("data")?:raw
            addCard(p,card(item.optString("name","Untitled"),item.optString("description",item.optString("content")).take(120)){
                val preview=textView(if(tab==3)(item.optJSONArray("entries")?:JSONArray()).toString(2) else listOf("description","personality","costume","scenario","rulebook","mes_example","content").map{item.optString(it)}.filter{it.isNotBlank()}.joinToString("\n\n"),14f)
                StudioSheet().setTitle(item.optString("name","Untitled")).setView(preview).setPositiveButton("Import"){_,_->try{
                    val copy=JSONObject(item.toString()).put("creator",item.optString("creator").ifBlank{author.optString("name")}).put("creator_url",link)
                    when(tab){
                        0->{require(copy.optString("name").isNotBlank());copy.remove("lorebook_id");val existing=(0 until cards.length()).firstOrNull{cards.getJSONObject(it).optString("name").equals(copy.optString("name"),true)};if(existing==null){cards.put(copy);persist();toast("Character imported")}else{StudioSheet().setTitle("Character already exists").setItems(arrayOf("Keep existing character","Import as separate copy","Replace existing definition (keep portrait)")){_,choice->when(choice){1->{cards.put(copy);persist();toast("Separate copy imported")};2->{val old=cards.getJSONObject(existing);for(key in listOf("avatar_data","avatar_builtin"))if(old.has(key)&&!copy.has(key))copy.put(key,old.get(key));cards.put(existing,copy);persist();toast("Character updated")}}}.show()}}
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
        addCard(p,card("Import plain text","Keep full character definitions and examples"){importReferenceText()})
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
        currentRoute={profileDialog(fresh)}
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
    private fun privateModelDir()=File(filesDir,"models").apply{mkdirs()}
    private fun sharedAccess()=android.os.Build.VERSION.SDK_INT>=30 && android.os.Environment.isExternalStorageManager()
    private fun sharedModelDir()=File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOCUMENTS),"CharacterStudio/models")
    private fun modelDir()=if(sharedAccess())sharedModelDir().apply{mkdirs()}else privateModelDir()
    private fun modelFiles():List<File> {
        val folders=if(sharedAccess())listOf(modelDir(),privateModelDir())else listOf(privateModelDir())
        return folders.flatMap{it.listFiles()?.toList()?:emptyList()}.filter{it.isFile&&it.name.endsWith(".gguf",true)}.distinctBy{it.name}.sortedBy{it.name}
    }
    private fun findModel(name:String):File?=modelFiles().firstOrNull{it.name==File(name).name}
    private val sharedPermission=registerForActivityResult(ActivityResultContracts.StartActivityForResult()){
        if(sharedAccess()){models();if(!busy&&!initializing)migrateModels()}else toast("Accesso non concesso: i modelli privati restano disponibili")
    }
    private fun requestSharedAccess(){
        if(sharedAccess()){if(!busy&&!initializing)migrateModels();return}
        if(android.os.Build.VERSION.SDK_INT<30){toast("La cartella condivisa richiede Android 11 o superiore");return}
        StudioSheet().setTitle("Cartella modelli permanente").setView(textView("Android richiede il permesso di accesso a tutti i file per caricare direttamente i GGUF da Documents/CharacterStudio/models. L'app usa questo accesso per i modelli locali. Dopo una reinstallazione dovrai concederlo di nuovo.",14f)).setPositiveButton("Apri autorizzazioni"){_,_->
            try{sharedPermission.launch(android.content.Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,Uri.parse("package:"+packageName)))}catch(e:Exception){showError(e)}
        }.setNegativeButton("Annulla",null).show()
    }
    private fun requireSharedAccess():Boolean{
        if(sharedAccess()||android.os.Build.VERSION.SDK_INT<30)return true
        requestSharedAccess();return false
    }
    private fun migrateModels(){
        if(busy||initializing||!sharedAccess())return
        perform{
            val source=privateModelDir().listFiles()?.filter{it.isFile&&it.name.endsWith(".gguf",true)}?:emptyList()
            val active=model?.takeIf{it.parentFile==privateModelDir()&&ready}
            if(active!=null){ready=false;withContext(Dispatchers.IO){engine.cleanUp()};model=null;setStatus("Spostamento modelli…")}
            try{
                withContext(Dispatchers.IO){
                    val dest=modelDir();check(dest.isDirectory){"Cartella condivisa non disponibile"}
                    for(src in source){
                        ensureActive()
                        val target=File(dest,src.name)
                        if(target.exists())continue // Never overwrite a user's existing model.
                        val tmp=File(dest,src.name+".migration.partial")
                        try{
                            setStatusOnMain("Moving "+src.name)
                            src.inputStream().use{input->tmp.outputStream().use{out->val buf=ByteArray(1024*1024);while(true){ensureActive();val n=input.read(buf);if(n<0)break;out.write(buf,0,n)}}}
                            check(tmp.length()==src.length()&&tmp.renameTo(target)){"Migrazione incompleta: "+src.name}
                            src.delete()
                        }finally{tmp.delete()}
                    }
                }
            }finally{
                if(active!=null){val restore=findModel(active.name)?:active.takeIf{it.isFile};if(restore!=null)activate(restore)}
            }
            models();toast("Cartella permanente pronta")
        }
    }
    private suspend fun setStatusOnMain(value:String)=withContext(Dispatchers.Main){setStatus(value)}
    private var unloadedPssBytes=0L
    private var loadedPssDeltaBytes=0L
    private fun showError(e:Throwable){setStatus("Errore: "+(e.message?:e.javaClass.simpleName));toast(statusMessage)}
    private fun perform(response:Boolean=false,block:suspend ()->Unit){
        if(busy){toast("Operazione in corso");return}
        busy=true
        val responseSession=activeSession
        if(response){requestWorkNotifications();responseWork=true;syncBackgroundWork()}
        if(::send.isInitialized)send.text="■"
        job=lifecycleScope.launch {
            try{
                block()
                if(response){
                    persist()
                    val speaker=history.optJSONObject(history.length()-1)?.optString("name")?.ifBlank{"CharacterStudio"}?:"CharacterStudio"
                    StudioWorkService.completed(this@MainActivity,speaker,"Your response is ready.","chat",responseSession)
                }
            }catch(e:CancellationException){setStatus("Interrotto");throw e}catch(e:Throwable){showError(e)}
            finally{busy=false;if(response){responseWork=false;syncBackgroundWork()};if(::send.isInitialized)send.text="➤"}
        }
    }
    private suspend fun activate(file:File){
        if(ready&&model==file)return
        invalidateEngineContext()
        val loadStarted=android.os.SystemClock.elapsedRealtime()
        if(initializing)error("Motore ancora in inizializzazione")
        check(::engine.isInitialized){"Motore non disponibile"}
        setStatus("Loading "+file.name)
        ready=false
        withContext(Dispatchers.IO){if(engine.state.value is InferenceEngine.State.ModelReady || engine.state.value is InferenceEngine.State.Error)engine.cleanUp();unloadedPssBytes=android.os.Debug.getPss()*1024L;engine.loadModel(file.absolutePath);loadedPssDeltaBytes=(android.os.Debug.getPss()*1024L-unloadedPssBytes).coerceAtLeast(0L)}
        lastLoadSeconds=(android.os.SystemClock.elapsedRealtime()-loadStarted)/1000.0
        model=file;ready=true;prefs.edit().putString("lastModel",file.name).apply();if(assignedMode(0)==null&&assignedMode(1)!=file&&assignedMode(2)!=file&&modeDownload<0)assignDionaea(0,file);refreshDionaea();setStatus("Ready • "+file.name)
    }
    private fun models(){
        val p=resetPage("models","Modelli IA",false)
        val add=LinearLayout(this)
        button(add,"＋ Hugging Face"){searchModels()}
        button(add,"＋ File locale"){if(!busy){if(requireSharedAccess())pickModel.launch(arrayOf("*/*"))}else toast("Operazione in corso")}
        addCard(p,add)
        addCard(p,card(if(sharedAccess())"Cartella permanente · attiva" else "Attiva cartella permanente","Documents/CharacterStudio/models · conserva i GGUF dopo la disinstallazione"){if(!busy)requestSharedAccess()})
        heading(p,"Pronti all’uso")
        val files=modelFiles()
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
    private data class ModelTransfer(val url:String,val name:String,val targetMode:Int,var total:Long=0,var done:Long=0,var state:String="In coda",var error:String="",var validator:String="",var speed:Double=0.0)
    private val transfers=mutableListOf<ModelTransfer>()
    private var transferJob:Job?=null
    private var currentTransfer:ModelTransfer?=null
    private var transferConnection:HttpURLConnection?=null
    private var downloadsReturn="models"
    private var lastWeightsId=""
    private var downloadRefresh:Job?=null
    private fun saveTransfers(){
        val arr=JSONArray()
        transfers.forEach{t->arr.put(JSONObject().put("url",t.url).put("name",t.name).put("mode",t.targetMode).put("total",t.total).put("done",t.done).put("state",t.state).put("error",t.error).put("validator",t.validator))}
        prefs.edit().putString("modelTransfers",arr.toString()).apply()
    }
    private fun restoreTransfers(){
        try{
            val arr=JSONArray(prefs.getString("modelTransfers","[]")?:"[]")
            for(i in 0 until arr.length()){
                val o=arr.getJSONObject(i);val url=o.optString("url");val name=File(o.optString("name")).name
                if(name.isBlank()||!name.endsWith(".gguf",true))continue
                val t=ModelTransfer(url,name,o.optInt("mode",-1),o.optLong("total"),o.optLong("done"),o.optString("state"),o.optString("error"),o.optString("validator"))
                if(t.state=="Download"||t.state=="In coda"||t.state=="Riconnessione")t.state="In pausa"
                transfers.add(t)
            }
        }catch(_:Exception){}
    }
    private fun transferPart(t:ModelTransfer)=File(modelDir(),t.name+".download.partial")
    private fun transferFormat(n:Long)=String.format(java.util.Locale.ITALY,"%.2f GB",n/1e9)
    private fun openDownloads(){
        if(screen!="downloads")downloadsReturn=screen
        showDownloads()
    }
    private fun leaveDownloads(){
        when(downloadsReturn){"weights"->if(lastWeightsId.isNotBlank())listWeights(lastWeightsId)else searchModels();"hf"->searchModels();"home"->showHome();"chat"->showChat();else->models()}
    }
    private fun showDownloads(){
        downloadRefresh?.cancel()
        val p=resetPage("downloads","Download",false)
        val summary=textView("",14f,accent);p.addView(summary)
        val graph=object:View(this){
            private val paint=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
            override fun onDraw(canvas:android.graphics.Canvas){
                super.onDraw(canvas);val w=width.toFloat();val h=height.toFloat()
                paint.color=0xff40556d.toInt();paint.strokeWidth=1f
                for(i in 1..3)canvas.drawLine(0f,h*i/4,w,h*i/4,paint)
                val values=downloadSamples.toList();if(values.size<2)return
                val max=values.maxOrNull()?.coerceAtLeast(1.0)?:1.0
                paint.color=accent;paint.strokeWidth=dp(2).toFloat()
                for(i in 1 until values.size){val x1=w*(i-1)/59;val x2=w*i/59;canvas.drawLine(x1,h-(values[i-1]/max*h).toFloat(),x2,h-(values[i]/max*h).toFloat(),paint)}
            }
        }
        graph.background=rounded(panel,12);p.addView(graph,LinearLayout.LayoutParams(-1,dp(100)))
        val rows=mutableListOf<Triple<ModelTransfer,TextView,ProgressBar>>()
        heading(p,"Trasferimenti")
        if(transfers.isEmpty())addCard(p,card("Nessun download","Cerca un modello GGUF"){searchModels()})
        transfers.asReversed().forEach{t->
            val box=column().apply{background=rounded(panel,16);setPadding(dp(14),dp(14),dp(14),dp(14))}
            box.addView(textView(t.name,15f,accent).apply{setTypeface(null,1)})
            val info=textView("",13f,muted);box.addView(info)
            val bar=ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply{max=1000;progressTintList=ColorStateList.valueOf(accent)}
            box.addView(bar,LinearLayout.LayoutParams(-1,dp(12)));rows.add(Triple(t,info,bar))
            val actions=LinearLayout(this)
            button(actions,"Pausa"){if(t.state=="Download"||t.state=="Riconnessione"||t.state=="In coda"){t.state="In pausa";if(currentTransfer===t){transferJob?.cancel();transferConnection?.disconnect()};saveTransfers()}}
            button(actions,"Riprendi"){if(t.state=="Completato"){val file=findModel(t.name);if(file!=null&&!busy&&!initializing)perform{activate(file);if(t.targetMode in 0..2)assignDionaea(t.targetMode,file)}else toast("Modello non disponibile o motore occupato")}else if(t.state!="Download"&&t.state!="Riconnessione"){t.state="In coda";t.error="";saveTransfers();startNextTransfer()}}
            button(actions,"Rimuovi"){StudioSheet().setTitle("Rimuovere il download?").setPositiveButton("Rimuovi"){_,_->if(currentTransfer===t){toast("Metti in pausa e attendi l'arresto");return@setPositiveButton};transferPart(t).delete();transfers.remove(t);saveTransfers();showDownloads()}.setNegativeButton("Annulla",null).show()}
            box.addView(actions);addCard(p,box)
        }
        downloadRefresh=lifecycleScope.launch{
            while(screen=="downloads"){
                val running=transfers.filter{it.state=="Download"}.sumOf{it.speed}
                summary.text=String.format(java.util.Locale.ITALY,"Rete: %.2f MB/s · %d in coda · %d completati",running/1e6,transfers.count{it.state=="In coda"},transfers.count{it.state=="Completato"})
                graph.invalidate()
                rows.forEach{(t,info,bar)->
                    val pct=if(t.total>0)(100.0*t.done/t.total).coerceIn(0.0,100.0)else 0.0
                    val remaining=if(t.speed>0&&t.total>t.done)" · "+((t.total-t.done)/t.speed/60).toInt()+" min circa" else ""
                    info.text=t.state+" · "+transferFormat(t.done)+(if(t.total>0)" / "+transferFormat(t.total)+" · "+pct.toInt()+"%" else "")+remaining+(if(t.state=="Completato")" · Riprendi per caricare" else "")+(if(t.error.isNotBlank())"\n"+t.error else "")
                    bar.isIndeterminate=t.total<=0&&t.state=="Download";bar.progress=(pct*10).toInt()
                }
                delay(500)
            }
        }
    }
    private val downloadSamples=mutableListOf<Double>()
    private fun enqueueTransfer(address:String,targetMode:Int){
        try{
            val url=URL(address);require(url.protocol=="https"&&url.host=="huggingface.co"&&url.path.contains("/resolve/")&&url.path.endsWith(".gguf",true)){"Use a direct Hugging Face GGUF resolve URL"}
            val name=File(url.path).name
            val existing=findModel(name)
            if(existing!=null){
                if(!busy&&!initializing)perform{activate(existing);if(targetMode in 0..2){assignDionaea(targetMode,existing);showChat()}}
                else toast("Modello già scaricato")
                return
            }
            val old=transfers.firstOrNull{it.name==name}
            if(old!=null){if(old.url!=address){toast("Esiste già un trasferimento con questo nome");openDownloads();return};if(old.state!="Download"&&old.state!="Riconnessione"){old.state="In coda";old.error=""}}
            else transfers.add(ModelTransfer(address,name,targetMode))
            saveTransfers();openDownloads();startNextTransfer()
        }catch(e:Exception){showError(e)}
    }
    private fun startNextTransfer(){
        if(transferJob?.isActive==true||currentTransfer!=null||!sharedAccess())return
        val t=transfers.firstOrNull{it.state=="In coda"}?:return
        currentTransfer=t
        requestWorkNotifications();downloadWork=true;syncBackgroundWork()
        transferJob=lifecycleScope.launch{
            try{
                var failures=0
                while(true){
                    t.state="Download";t.error="";saveTransfers()
                    try{runTransfer(t);t.state="Completato";t.error="";saveTransfers();StudioWorkService.completed(this@MainActivity,"Download complete",t.name,"downloads");break}
                    catch(e:CancellationException){throw e}
                    catch(e:Exception){
                        failures++;t.speed=0.0;t.error=e.message?:e.javaClass.simpleName
                        if(failures>=4){t.state="Errore";saveTransfers();break}
                        t.state="Riconnessione";saveTransfers();delay(failures*3000L)
                    }
                }
            }catch(e:CancellationException){t.state="In pausa";saveTransfers();throw e}
            finally{t.speed=0.0;currentTransfer=null;transferConnection=null;transferJob=null;saveTransfers();if(!isDestroyed)startNextTransfer();if(currentTransfer==null){downloadWork=false;syncBackgroundWork()}}
        }
    }
    private suspend fun runTransfer(t:ModelTransfer){
        val part=transferPart(t);val target=File(modelDir(),t.name)
        val base=URL(t.url)
        withContext(Dispatchers.IO){
            var offset=part.length()
            // Resume only when the server previously supplied a representation validator.
            if(offset>0&&t.validator.isBlank()){part.delete();offset=0}
            val conn=base.openConnection() as HttpURLConnection
            transferConnection=conn
            conn.connectTimeout=30000;conn.readTimeout=30000;conn.setRequestProperty("Accept-Encoding","identity")
            if(offset>0){conn.setRequestProperty("Range","bytes="+offset+"-");conn.setRequestProperty("If-Range",t.validator)}
            try{
                val code=conn.responseCode
                require(code==200||code==206){"HTTP "+code}
                val responseValidator=conn.getHeaderField("ETag")?.takeUnless{it.startsWith("W/")}?:conn.getHeaderField("Last-Modified")?:""
                var append=false
                var total=conn.contentLengthLong
                if(code==206){
                    val match=Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)").matchEntire(conn.getHeaderField("Content-Range")?:"")
                    require(match!=null&&match.groupValues[1].toLong()==offset){"Invalid resume range"}
                    total=match.groupValues[3].toLong();append=offset>0
                    if(append&&responseValidator.isNotBlank())require(responseValidator==t.validator){"File changed on server"}
                }else{offset=0}
                require(total>0){"Unknown file size; cannot verify download"}
                require(offset<=total){"Invalid partial file"}
                require(android.os.StatFs(modelDir().absolutePath).availableBytes>=total-offset){"Spazio insufficiente"}
                val finalOffset=offset;val finalTotal=total
                withContext(Dispatchers.Main){t.total=finalTotal;t.done=finalOffset;t.validator=responseValidator.ifBlank{if(append)t.validator else ""};saveTransfers()}
                var lastBytes=offset;var lastTime=android.os.SystemClock.elapsedRealtime();var count=offset
                conn.inputStream.use{src->java.io.FileOutputStream(part,append).use{out->
                    val buf=ByteArray(256*1024)
                    while(true){ensureActive();val n=src.read(buf);if(n<0)break;out.write(buf,0,n);count+=n;require(count<=total){"Download larger than expected"}
                        val now=android.os.SystemClock.elapsedRealtime()
                        if(now-lastTime>=750){val bytes=count;val speed=(count-lastBytes)*1000.0/(now-lastTime);lastBytes=count;lastTime=now;withContext(Dispatchers.Main){t.done=bytes;t.speed=speed;downloadSamples.add(speed);if(downloadSamples.size>60)downloadSamples.removeAt(0);saveTransfers()}}
                    }
                }}
                require(part.length()==total){"Download incompleto: "+part.length()+" / "+total}
                part.inputStream().use{input->val magic=ByteArray(4);require(input.read(magic)==4&&String(magic,Charsets.US_ASCII)=="GGUF"){"File non GGUF"}}
                require(!target.exists()){"File già presente"}
                check(part.renameTo(target)){"Impossibile salvare il modello"}
                withContext(Dispatchers.Main){t.done=total;t.speed=0.0;saveTransfers()}
            }finally{conn.disconnect();transferConnection=null}
        }
    }
    private fun downloadDialog(initial:String=""){
        if(!requireSharedAccess())return
        val field=EditText(this).apply{hint="https://huggingface.co/.../resolve/main/model.gguf";setSingleLine(false);setText(initial.ifBlank{prefs.getString("hfDirectUrl","")?:""})}
        field.addTextChangedListener(object:android.text.TextWatcher{override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){};override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){prefs.edit().putString("hfDirectUrl",s.toString()).apply()};override fun afterTextChanged(s:android.text.Editable?){}})
        StudioSheet().setTitle("Hugging Face GGUF").setView(field).setPositiveButton("Scarica"){_,_->
            val address=field.text.toString().trim();prefs.edit().putString("hfDirectUrl",address).apply();val targetMode=modeDownload;modeDownload=-1
            enqueueTransfer(address,targetMode)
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
        currentRoute={editCard(index)}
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
        val greetings=EditText(this).apply{hint="Separate greetings with a line containing ---";minLines=4;maxLines=12;textSize=16f;gravity=Gravity.TOP or Gravity.START;inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE;setTextColor(0xffcdd6f4.toInt());setHintTextColor(muted);background=rounded(0xff242b3d.toInt(),12).apply{setStroke(dp(1),0xff52647b.toInt())};setPadding(dp(12),dp(12),dp(12),dp(12));val arr=old.optJSONArray("alternate_greetings")?:JSONArray();setText((0 until arr.length()).joinToString("\n---\n"){arr.optString(it)})}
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
    private fun savedChatModel():File?=prefs.getString("lastModel",null)?.let{findModel(it)}?:assignedMode(0)
    private fun generate(user:String?){
        if(busy||initializing){toast("Wait for the engine");return}
        if(!ready&&savedChatModel()==null){toast("Load a model first");models();return}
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
        perform(response=true) {
            if(!ready)activate(savedChatModel()?:error("No model selected"))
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
            val recentTerms=Regex("[a-zA-Z]{4,}").findAll(recent.lowercase()).map{it.value}.filter{it !in setOf("this","that","with","have","what","your","from","about","would","there","their","they","were","been","when","will","just","like","some","than","them","then","into")}.toSet()
            val sample=card.optString("mes_example")
            val blocks=sample.split(Regex("\\n[ \\t]*\\n")).filter{it.isNotBlank()}
            val exampleBudget=prefs.getInt("characterExampleBudget",2400).coerceIn(600,6000)
            val chosen=mutableListOf<String>();var used=0
            for(b in blocks){
                if(used+b.length+2<=exampleBudget){chosen.add(b);used+=b.length+2}
            }
            val examples=if(chosen.isEmpty())sample.take(exampleBudget)else chosen.joinToString("\n\n")
            val definitionBudget=prefs.getInt("characterDefinitionBudget",8000).coerceIn(2500,10000)
            val fullDefinition=listOf(card.optString("description"),card.optString("personality").takeIf{it.isNotBlank()}?.let{"Personality:\n"+it}.orEmpty(),card.optString("costume").takeIf{it.isNotBlank()}?.let{"Appearance and costume:\n"+it}.orEmpty()).filter{it.isNotBlank()}.joinToString("\n\n")
            val definitionText=if(fullDefinition.length<=definitionBudget)fullDefinition else {
                val ruleStart=fullDefinition.lastIndexOf("Roleplay rules:",ignoreCase=true)
                val rules=if(ruleStart>=0)fullDefinition.substring(ruleStart).take(1000)else ""
                val body=if(ruleStart>=0)fullDefinition.substring(0,ruleStart)else fullDefinition
                val budget=(definitionBudget-rules.length-2).coerceAtLeast(0)
                val paragraphs=body.split(Regex("\\n[ \\t]*\\n"));val selected=mutableListOf<String>();var consumed=0
                val priority=paragraphs.withIndex().sortedBy{(i,part)->when{ i==0->0;part.startsWith("Personality:",true)||part.startsWith("Psychology:",true)||part.startsWith("Speech:",true)||part.startsWith("Contradictions:",true)->1;else->2 }}
                for((i,part) in priority){if(consumed+part.length+2<=budget){selected.add(i.toString());consumed+=part.length+2}}
                val chosenParagraphs=selected.map{it.toInt()}.sorted().map{paragraphs[it]}
                (chosenParagraphs.joinToString("\n\n")+"\n\n"+rules).trim().take(definitionBudget)
            }
            val userName=prefs.getString("userName","You")?:"You"
            fun expand(value:String)=value.replace("{{char}}",name).replace("{{user}}",userName)
            val system=expand(card.optString("system_prompt").ifBlank{"You are a roleplay engine. Follow the selected character definition and respond only as that character."}+"\nRoleplay only as "+name+". Do not speak for other participants."+castContext()+"\n"+definitionText+"\n"+("Rules: "+card.optString("rulebook")).take(1200)+"\n"+card.optString("scenario").take(1000)+"\nMemory: "+(prefs.getString("memory","")?:"").take(800)+"\nUser profile: "+userName+" "+(prefs.getString("userDescription","")?:"").take(600)+"\nExample dialogue: "+examples+"\n"+card.optString("post_history_instructions"))
            val count=history.length()
            fun historyPrefix(n:Int):String{val arr=JSONArray();for(j in 0 until n)arr.put(history.getJSONObject(j));return arr.toString()}
            val reuse=!isGroupChat()&&count>0&&history.getJSONObject(count-1).optString("role")=="user"&&engineSession==activeSession&&enginePrefix==system&&engineHistory==historyPrefix(count-1)
            val turn=if(reuse)history.getJSONObject(count-1).optString("name")+": "+history.getJSONObject(count-1).optString("text").takeLast(1200)else "Conversation:\n"+recent
            val prompt=expand(turn+"\n"+relevant.joinToString("\n").take(1200)+"\nRespond as "+name+".")
            val out=StringBuilder();val started=android.os.SystemClock.elapsedRealtime();lastChunks=0;lastFirstToken=0.0;lastOutputChars=0;lastStreamUpdate=0L;render(name+": …");lastPromptChars=prompt.length+if(reuse)0 else system.length
            check(model!=null){"No model loaded"}
            invalidateEngineContext()
            if(!reuse)engine.setSystemPrompt(system)
            engine.sendUserPrompt(prompt,maxTokens).collect{token->if(token.isNotEmpty()){val now=android.os.SystemClock.elapsedRealtime();if(lastChunks==0)lastFirstToken=(now-started)/1000.0;out.append(token);lastChunks++;lastOutputChars=out.length;if(now-lastStreamUpdate>=100){lastStreamUpdate=now;render(name+": "+out)}}}
            if(out.isBlank()) error("Model returned no tokens. Reload the model and try a shorter character definition.")
            lastSeconds=(android.os.SystemClock.elapsedRealtime()-started)/1000.0
            if(out.isNotBlank()){val m=JSONObject().put("role","assistant").put("speaker",index).put("name",name).put("text",out.toString());if(pendingSpeaker==index){val a=pendingAlternatives?:JSONArray();a.put(out.toString());m.put("alternatives",a)};history.put(m);persist()}
            if(!isGroupChat()&&pendingSpeaker<0&&lastChunks>0){enginePrefix=system;engineHistory=history.toString();engineSession=activeSession}
            render();setStatus("Ready • "+model?.name)
        }
    }
    private fun settingsDialog(){
        if(busy)return
        val box=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
        val turns=EditText(this).apply{hint="Risposte per turno (1-5)";inputType=2;setText(autoTurns.toString())}
        val tokens=EditText(this).apply{hint="Token massimi (64-512)";inputType=2;setText(maxTokens.toString())}
        val definition=EditText(this).apply{inputType=2;setText(prefs.getInt("characterDefinitionBudget",8000).toString())}
        val examples=EditText(this).apply{inputType=2;setText(prefs.getInt("characterExampleBudget",2400).toString())}
        box.addView(TextView(this).apply{text="Risposte del gruppo per messaggio"});box.addView(turns)
        box.addView(TextView(this).apply{text="Token massimi per risposta"});box.addView(tokens)
        box.addView(TextView(this).apply{text="Definition character budget (2500–10000)"});box.addView(definition)
        box.addView(TextView(this).apply{text="Dialogue example character budget (600–6000)"});box.addView(examples)
        StudioSheet().setTitle("Parametri di generazione").setView(box).setPositiveButton("Salva"){_,_->
            autoTurns=(turns.text.toString().toIntOrNull()?:1).coerceIn(1,5)
            maxTokens=(tokens.text.toString().toIntOrNull()?:256).coerceIn(64,512)
            prefs.edit().putInt("autoTurns",autoTurns).putInt("maxTokens",maxTokens).putInt("characterDefinitionBudget",(definition.text.toString().toIntOrNull()?:8000).coerceIn(2500,10000)).putInt("characterExampleBudget",(examples.text.toString().toIntOrNull()?:2400).coerceIn(600,6000)).apply()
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
    private var hfSearchJob:Job?=null
    private fun searchModels(initialPurpose:Int=-1){
        if(busy){toast("Operation in progress");return}
        val p=resetPage("hf","Hugging Face",false)
        val field=EditText(this).apply{hint="Search GGUF models";setText(prefs.getString("hfQuery",""));setSingleLine(true);setTextColor(0xffcdd6f4.toInt());setHintTextColor(muted);background=rounded(panel,16);setPadding(dp(14),dp(12),dp(14),dp(12))}
        addCard(p,field)
        val author=EditText(this).apply{hint="Author (optional)";setText(prefs.getString("hfAuthor",""));setSingleLine(true);setTextColor(0xffcdd6f4.toInt());setHintTextColor(muted);background=rounded(panel,16);setPadding(dp(14),dp(12),dp(14),dp(12))}
        addCard(p,author)
        val sort=Spinner(this).apply{adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,arrayOf("Relevance","Downloads","Likes","Recently updated"));setSelection(prefs.getInt("hfSort",0).coerceIn(0,3))}
        p.addView(sort)
        heading(p,"Purpose")
        val purposes=arrayOf("All models","Chatting","Romance","Adult")
        val terms=arrayOf(arrayOf(""),arrayOf("instruct","assistant","roleplay"),arrayOf("romance","romantic"),arrayOf("adult","nsfw"))
        val category=Spinner(this).apply{adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,purposes);setSelection((if(initialPurpose>=0)initialPurpose else prefs.getInt("hfPurpose",0)).coerceIn(0,purposes.lastIndex))}
        p.addView(category)
        p.addView(textView("Categories use repository names and metadata, not quality benchmarks.",12f,muted))
        val results=column()
        fun saveSearch(){prefs.edit().putString("hfQuery",field.text.toString()).putString("hfAuthor",author.text.toString()).putInt("hfSort",sort.selectedItemPosition).putInt("hfPurpose",category.selectedItemPosition).apply()}
        val watcher=object:android.text.TextWatcher{
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){saveSearch()}
            override fun afterTextChanged(s:android.text.Editable?){}
        }
        field.addTextChangedListener(watcher);author.addTextChangedListener(watcher)
        val listener=object:android.widget.AdapterView.OnItemSelectedListener{
            override fun onItemSelected(parent:android.widget.AdapterView<*>?,view:View?,position:Int,id:Long){saveSearch()}
            override fun onNothingSelected(parent:android.widget.AdapterView<*>?){}
        }
        sort.onItemSelectedListener=listener;category.onItemSelectedListener=listener
        fun load(){
            saveSearch();hfSearchJob?.cancel()
            results.removeAllViews();results.addView(textView("Loading…",14f,muted))
            val query=field.text.toString().trim();val chosen=category.selectedItemPosition.coerceIn(0,purposes.lastIndex)
            val who=java.net.URLEncoder.encode(author.text.toString().trim(),"UTF-8")
            val order=arrayOf("","&sort=downloads&direction=-1","&sort=likes&direction=-1","&sort=lastModified&direction=-1")[sort.selectedItemPosition.coerceIn(0,3)]
            hfSearchJob=lifecycleScope.launch{
                try{
                    val merged=linkedMapOf<String,JSONObject>()
                    val searches=if(query.isNotBlank())arrayOf(query)else terms[chosen]
                    for(term in searches){
                        val q=java.net.URLEncoder.encode(term,"UTF-8")
                        val batch=JSONArray(fetchJson("https://huggingface.co/api/models?filter=gguf&limit=50&full=true&search="+q+(if(who.isBlank())"" else "&author="+who)+order))
                        for(j in 0 until batch.length()){
                            val obj=batch.getJSONObject(j);val id=obj.optString("id",obj.optString("modelId"))
                            val metadata=(id+" "+obj.optJSONArray("tags").toString()).lowercase(java.util.Locale.ROOT)
                            if(id.isNotBlank()&&(query.isNotBlank()||chosen==0||terms[chosen].any{metadata.contains(it)}))merged[id]=obj
                        }
                    }
                    val entries=when(sort.selectedItemPosition){1->merged.values.sortedByDescending{it.optLong("downloads")};2->merged.values.sortedByDescending{it.optLong("likes")};3->merged.values.sortedByDescending{it.optString("lastModified")};else->merged.values.toList()}
                    val data=JSONArray(entries.take(100))
                    if(screen!="hf")return@launch
                    results.removeAllViews()
                    for(i in 0 until data.length()){
                        val obj=data.getJSONObject(i);val id=obj.optString("id",obj.optString("modelId"))
                        if(id.isBlank())continue
                        addCard(results,card(id.substringAfter("/"),id.substringBefore("/")+" · ↓ "+obj.optLong("downloads")+" · ♡ "+obj.optLong("likes")){saveSearch();hfSearchJob?.cancel();listWeights(id)})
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
        lastWeightsId=id
        val p=resetPage("weights","Quantizzazioni",false)
        heading(p,id)
        val am=getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
        val mem=android.app.ActivityManager.MemoryInfo().also{am.getMemoryInfo(it)}
        val storage=android.os.StatFs(modelDir().absolutePath).availableBytes
        val cores=Runtime.getRuntime().availableProcessors()
        val gib=1024.0*1024*1024
        // Estimate reclaimable RAM from measured process growth, not the entire GGUF file or entire process.
        val currentDelta=(android.os.Debug.getPss()*1024L-unloadedPssBytes).coerceAtLeast(0L)
        val reclaim=if(ready&&model!=null&&unloadedPssBytes>0)minOf(maxOf(currentDelta,loadedPssDeltaBytes).toDouble(),model!!.length()*1.20+0.25*gib)*0.75 else 0.0
        val reserve=maxOf(mem.threshold.toDouble(),0.25*gib)
        val availableBudget=minOf((mem.availMem+reclaim-reserve).coerceAtLeast(0.0),mem.totalMem*0.85)
        // Hardware target is a planning heuristic, independent of temporary memory pressure.
        val budget=mem.totalMem*0.60
        fun estimatedRam(bytes:Long):Double=if(bytes<=0)Double.NaN else bytes*1.10+maxOf(0.45*gib,bytes*0.15)
        fun bytesLabel(bytes:Double)=if(bytes.isFinite())String.format(java.util.Locale.ITALY,"%.2f GB",bytes/1e9)else "—"
        fun gb(n:Long)=String.format(java.util.Locale.ITALY,"%.2f GB",n/1e9)
        val chip=if(android.os.Build.VERSION.SDK_INT>=31)android.os.Build.SOC_MODEL else android.os.Build.HARDWARE
        addCard(p,card("Analisi del dispositivo",chip+" · "+cores+" core disponibili\nRAM libera: "+gb(mem.availMem)+" / "+gb(mem.totalMem)+"\nRAM recuperabile stimata: "+bytesLabel(reclaim)+"\nMargine Android: "+bytesLabel(reserve)+"\nSpazio libero: "+gb(storage)+"\nBudget hardware (60% RAM): "+bytesLabel(budget)+"\nBudget disponibile ora: "+bytesLabel(availableBudget)+"\nCompatibilità teorica e disponibilità attuale sono stime, non benchmark"){toast("La memoria necessaria dipende anche dal contesto e dal motore di inferenza")})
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
                fun fits(item:JSONObject):Boolean{val bytes=item.optLong("size",0);return bytes>0&&estimatedRam(bytes)<=budget&&bytes+200000000L<storage}
                fun usage(item:JSONObject):Double=if(budget>0&&item.optLong("size",0)>0)estimatedRam(item.optLong("size"))/budget*100 else Double.NaN
                val compatible=files.filter{fits(it)&&score(quant(it.optString("rfilename")))>0}
                val ideal=compatible.filter{usage(it) in 70.0..80.0}
                val recommended=ideal.minByOrNull{kotlin.math.abs(usage(it)-75.0)}
                if(recommended==null)addCard(p,textView("Nessuna quantizzazione nella fascia ideale 70–80%; controlla le alternative.",14f,muted))
                for(item in files){
                    val name=item.optString("rfilename");val size=item.optLong("size",0);val q=quant(name)
                    val quality=when{q.startsWith("Q2")||q.startsWith("IQ2")->"Qualità ridotta";q.startsWith("Q3")||q.startsWith("IQ3")->"Qualità discreta";q.startsWith("Q4")||q.startsWith("IQ4")->"Buon equilibrio";q.startsWith("Q5")->"Qualità superiore";q.startsWith("Q6")||q.startsWith("Q8")||q=="F16"||q=="BF16"->"Alta qualità, più memoria";else->"Prestazioni non stimate"}
                    val percent=usage(item)
                    val currentPercent=if(availableBudget>0&&size>0)estimatedRam(size)/availableBudget*100 else Double.NaN
                    val currentOk=currentPercent.isFinite()&&currentPercent<=100
                    val currentLabel=when{size<=0->"Disponibilità attuale: ignota";availableBudget<=0->"Disponibilità attuale: budget esaurito";else->"Disponibilità attuale: "+String.format(java.util.Locale.ITALY,"%.0f%%",currentPercent)+(if(currentOk)" · entro il budget" else " · RAM insufficiente stimata")}
                    val best=item===recommended
                    val diskOk=size>0&&size+200000000L<storage
                    val symbol=when{size<=0->"?";!diskOk->"↑";!percent.isFinite()->"↑";percent in 70.0..80.0->"✓";percent<70->"↓";else->"↑"}
                    val tint=when{symbol=="✓"->0xffa6e3a1.toInt();!diskOk||!percent.isFinite()->0xfffab387.toInt();percent>100->0xfff38ba8.toInt();symbol=="↑"->0xfffab387.toInt();symbol=="↓"->accent;else->muted}
                    val pct=if(percent.isFinite())String.format(java.util.Locale.ITALY,"%.0f%%",percent)else "—"
                    val hint=when{size<=0->"Dimensione ignota";!diskOk->"Spazio insufficiente";!percent.isFinite()->"Budget RAM insufficiente";percent>100->"Hardware · oltre il budget teorico";best->"Hardware · consigliato (vicino al 75%)";percent in 70.0..80.0->"Hardware · fascia ideale";percent<70->"Hardware · puoi salire di qualità";else->"Hardware · margine ridotto"}
                    val tile=LinearLayout(this@MainActivity).apply{
                        gravity=Gravity.CENTER_VERTICAL;setPadding(dp(14),dp(14),dp(14),dp(14))
                        background=rounded(if(best)0xff294c63.toInt() else panel,20).apply{if(best)setStroke(dp(2),tint)}
                        val details=column()
                        details.addView(textView(name,15f,accent).apply{setTypeface(null,1)})
                        details.addView(textView((if(size>0)"File: "+gb(size)+" · RAM stimata: "+bytesLabel(estimatedRam(size))+"\n" else "")+quality,12f,muted))
                        details.addView(textView(hint,12f,tint))
                        details.addView(textView(currentLabel,12f,if(size<=0)muted else if(currentOk)0xffa6e3a1.toInt() else 0xfff38ba8.toInt()).apply{setPadding(0,dp(5),0,0)})
                        addView(details,LinearLayout.LayoutParams(0,-2,1f))
                        addView(textView(symbol+" "+pct,19f,tint).apply{setTypeface(null,1);setPadding(dp(10),0,0,0)},LinearLayout.LayoutParams(-2,-2))
                        setOnClickListener{if(size>0&&!diskOk)toast("Spazio libero insufficiente")else if(size>0&&(!currentOk||(percent.isFinite()&&percent>100)))StudioSheet().setTitle("Attenzione alla RAM").setView(textView("Il modello supera "+(if(percent.isFinite()&&percent>100)"il budget hardware teorico" else "la memoria disponibile al momento")+". Il download è possibile, ma il caricamento potrebbe fallire. Chiudi altre app prima di caricarlo.",14f)).setPositiveButton("Scarica comunque"){_,_->downloadDialog("https://huggingface.co/"+id+"/resolve/main/"+name)}.setNegativeButton("Annulla",null).show()else downloadDialog("https://huggingface.co/"+id+"/resolve/main/"+name)}
                    }
                    addCard(p,tile)
                }
                if(files.isEmpty())p.addView(textView("Nessun GGUF disponibile",14f,muted))
            }catch(e:Exception){loading.text="Errore: "+e.message;if(loading.parent==null)p.addView(loading)}
        }
    }
    private fun render(extra:String=""){
        if(screen!="chat"||!::messageList.isInitialized)return
        val signature=history.toString()
        val nearBottom=scroll.getChildAt(0).height-scroll.height-scroll.scrollY<dp(120)
        if(signature!=renderedHistory){
            renderedHistory=signature;messageList.removeAllViews();streamingText=null
            for(i in 0 until history.length()){
                val m=history.getJSONObject(i);val user=m.optString("role")=="user"
                val box=column().apply{background=rounded(if(user)0xff294c63.toInt() else panel,16);setPadding(dp(12),dp(10),dp(12),dp(8))}
                box.addView(textView(m.optString("name"),13f,accent).apply{setTypeface(null,1)})
                box.addView(textView(m.optString("text"),prefs.getInt("chatFont",16).toFloat()).apply{setTextIsSelectable(true);setPadding(0,dp(6),0,dp(4));setOnLongClickListener{messageActions(i);true}})
                val tools=LinearLayout(this).apply{gravity=Gravity.END}
                fun action(label:String,desc:String,fn:()->Unit){tools.addView(textView(label,16f,muted).apply{gravity=Gravity.CENTER;contentDescription=desc;setOnClickListener{fn()}},LinearLayout.LayoutParams(dp(46),dp(38)))}
                action("⧉","Copy"){copyMessage(m.optString("text"))}
                if(!user)action("↻","Reroll"){regenerate(i)}
                action("⋮","Message actions"){messageActions(i)}
                box.addView(tools)
                messageList.addView(box,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(10);if(user)marginStart=dp(28)else marginEnd=dp(20)})
            }
        }
        if(extra.isNotEmpty()){
            val stream=streamingText?:textView("",prefs.getInt("chatFont",16).toFloat()).apply{background=rounded(panel,16);setPadding(dp(12),dp(12),dp(12),dp(12));messageList.addView(this);streamingText=this}
            stream.text=extra
        }else{streamingText?.let{messageList.removeView(it)};streamingText=null}
        if(nearBottom||scroll.scrollY==0)scroll.post{scroll.fullScroll(View.FOCUS_DOWN)}
    }
    private fun persist(){if(activeSession in 0 until sessions.length()){sessions.getJSONObject(activeSession).put("history",history).put("selected",JSONArray(selected)).put("memory",prefs.getString("memory","")).put("turnMode",mode)};prefs.edit().putString("cards",cards.toString()).putString("history",history.toString()).putString("selected",JSONArray(selected).toString()).putString("sessions",sessions.toString()).putInt("activeSession",activeSession).putInt("mode",mode).apply()}
    override fun onDestroy(){responseWork=false;downloadWork=false;syncBackgroundWork();downloadRefresh?.cancel();transferJob?.cancel();transferConnection?.disconnect();speech?.shutdown();job?.cancel();if(isFinishing && ::engine.isInitialized)engine.destroy();super.onDestroy()}
}

/** Keeps the existing in-process operations awake only while explicitly requested work is active. */
class StudioWorkService:android.app.Service(){
    private var wake:android.os.PowerManager.WakeLock?=null
    override fun onBind(intent:android.content.Intent?):android.os.IBinder?=null
    override fun onStartCommand(intent:android.content.Intent?,flags:Int,startId:Int):Int{
        val state=workState
        if(state==0){stopSelf();return START_NOT_STICKY}
        channels(this)
        val label=when(state){3->"Generating response and downloading model";2->"Downloading model";else->"Generating response"}
        val destination=if(state==2)"downloads" else "chat"
        val n=builder(this,ACTIVE).setSmallIcon(android.R.drawable.stat_notify_sync).setContentTitle("CharacterStudio").setContentText(label).setOngoing(true).setOnlyAlertOnce(true).setContentIntent(pending(this,destination,-1,50)).build()
        try{
            if(android.os.Build.VERSION.SDK_INT>=34){
                var type=0
                if(state and 1 != 0)type=type or android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                if(state and 2 != 0)type=type or android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                startForeground(501,n,type)
            }else if(android.os.Build.VERSION.SDK_INT>=29){
                startForeground(501,n,android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            }else startForeground(501,n)
            if(wake?.isHeld!=true){
                val pm=getSystemService(POWER_SERVICE) as android.os.PowerManager
                wake=pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK,"CharacterStudio:ActiveWork").apply{setReferenceCounted(false);acquire(6*60*60*1000L)}
            }
        }catch(e:Exception){android.util.Log.e("CharacterStudio","Background service failed",e);stopSelf()}
        return START_NOT_STICKY
    }
    override fun onDestroy(){
        wake?.let{if(it.isHeld)it.release()};wake=null
        stopForeground(STOP_FOREGROUND_REMOVE);super.onDestroy()
    }
    companion object{
        private const val ACTIVE="studio_active_work"
        private const val DONE="studio_completed_work"
        @Volatile private var workState=0
        private var nextId=600
        fun update(context:android.content.Context,response:Boolean,download:Boolean){
            val next=(if(response)1 else 0) or (if(download)2 else 0)
            if(workState==next)return
            workState=next
            val intent=android.content.Intent(context,StudioWorkService::class.java)
            try{
                if(next==0)context.stopService(intent)
                else if(android.os.Build.VERSION.SDK_INT>=26)context.startForegroundService(intent)
                else context.startService(intent)
            }catch(e:Exception){android.util.Log.e("CharacterStudio","Cannot update background work",e)}
        }
        private fun channels(c:android.content.Context){
            if(android.os.Build.VERSION.SDK_INT>=26){
                val nm=c.getSystemService(android.content.Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
                nm.createNotificationChannel(android.app.NotificationChannel(ACTIVE,"Active work",android.app.NotificationManager.IMPORTANCE_LOW))
                nm.createNotificationChannel(android.app.NotificationChannel(DONE,"Completed work",android.app.NotificationManager.IMPORTANCE_DEFAULT))
            }
        }
        @Suppress("DEPRECATION")
        private fun builder(c:android.content.Context,channel:String):android.app.Notification.Builder=
            if(android.os.Build.VERSION.SDK_INT>=26)android.app.Notification.Builder(c,channel)else android.app.Notification.Builder(c)
        private fun pending(c:android.content.Context,destination:String,session:Int,id:Int):android.app.PendingIntent{
            val i=android.content.Intent(c,MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("workDestination",destination).putExtra("workSession",session)
            return android.app.PendingIntent.getActivity(c,id,i,android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)
        }
        fun completed(c:android.content.Context,title:String,message:String,destination:String,session:Int=-1){
            try{
                channels(c);val id=nextId++
                val n=builder(c,DONE).setSmallIcon(if(destination=="downloads")android.R.drawable.stat_sys_download_done else android.R.drawable.ic_dialog_email).setContentTitle(title).setContentText(message).setAutoCancel(true).setVisibility(android.app.Notification.VISIBILITY_PRIVATE).setContentIntent(pending(c,destination,session,id)).build()
                (c.getSystemService(android.content.Context.NOTIFICATION_SERVICE) as android.app.NotificationManager).notify(id,n)
            }catch(e:Exception){android.util.Log.w("CharacterStudio","Completion notification unavailable",e)}
        }
    }
}
