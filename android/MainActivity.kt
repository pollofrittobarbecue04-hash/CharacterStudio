package com.example.llama

import android.os.Bundle
import android.net.Uri
import android.widget.*
import android.view.View
import android.graphics.Color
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
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var controls: LinearLayout
    private lateinit var send: Button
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
            cards.put(d); persist(); chooseGroup()
        } catch(e: Exception) { showError(e) }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cards = JSONArray(prefs.getString("cards","[]"))
        history = JSONArray(prefs.getString("history","[]"))
        if(cards.length()==0) cards.put(JSONObject().put("name","GLaDOS").put("description","Aperture Science's sarcastic, analytical AI. Speak in English, with dry scientific humor. Never speak for the user."))
        val saved = JSONArray(prefs.getString("selected","[0]"))
        selected = (0 until saved.length()).map { saved.getInt(it) }.filter { it in 0 until cards.length() }.toMutableList()
        if(selected.isEmpty()) selected.add(0)
        mode = prefs.getInt("mode",0)
        autoTurns = prefs.getInt("autoTurns",1).coerceIn(1,5)
        maxTokens = prefs.getInt("maxTokens",256).coerceIn(64,512)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(16,24,16,12); setBackgroundColor(0xff17191f.toInt()) }
        status = TextView(this).apply { setTextColor(0xffb5c6e8.toInt()); text = "Character Studio • Initializing" }
        root.addView(status)
        controls = LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
        root.addView(controls)
        val a = LinearLayout(this); controls.addView(a)
        button(a,"Models"){ models() }; button(a,"Characters"){ characters() }; button(a,"Group"){ chooseGroup() }
        val b = LinearLayout(this); controls.addView(b)
        button(b,"New chat"){ androidx.appcompat.app.AlertDialog.Builder(this).setMessage("Clear current conversation?").setPositiveButton("Clear"){_,_->history=JSONArray();persist();render()}.setNegativeButton("Cancel",null).show() }
        button(b,"Next speaker"){ generate(null) }
        button(b,"Stop"){ job?.cancel() }
        val settings = LinearLayout(this); controls.addView(settings)
        button(settings,"Settings"){ settingsDialog() }
        button(settings,"Memory"){ memoryDialog() }
        button(settings,"Hugging Face"){ searchModels() }
        transcript=TextView(this).apply { setTextColor(Color.WHITE); textSize=16f; setPadding(4,12,4,12); setTextIsSelectable(true) }
        scroll=ScrollView(this).apply { addView(transcript) }
        root.addView(scroll, LinearLayout.LayoutParams(-1,0,1f))
        val row=LinearLayout(this); input=EditText(this).apply { hint="Your message";setTextColor(Color.WHITE);setHintTextColor(Color.LTGRAY);maxLines=4 }
        row.addView(input,LinearLayout.LayoutParams(0,-2,1f))
        send=Button(this).apply { text="Send";setOnClickListener { val s=input.text.toString().trim();if(s.isNotEmpty() && ready && !busy){input.text.clear();generate(s)} } }
        row.addView(send); root.addView(row);setContentView(root);render()
        perform {
            engine=withContext(Dispatchers.Default){ AiChat.getInferenceEngine(applicationContext) }
            withTimeout(30000){ engine.state.first { it is InferenceEngine.State.Initialized || it is InferenceEngine.State.ModelReady } }
            status.text="Import or download a GGUF model"
            val last = prefs.getString("lastModel",null)?.let { File(modelDir(),it) }
            if(last?.isFile == true) activate(last)
        }
    }
    private fun button(row: LinearLayout,label:String,action:()->Unit) {
        row.addView(Button(this).apply {text=label;setOnClickListener{action()}},LinearLayout.LayoutParams(0,-2,1f))
    }
    private fun modelDir()=File(filesDir,"models").apply{mkdirs()}
    private fun showError(e:Throwable){status.text="Error: "+(e.message?:e.javaClass.simpleName)}
    private fun perform(block:suspend ()->Unit){
        if(busy)return
        busy=true
        job=lifecycleScope.launch {
            try{block()}catch(e:CancellationException){status.text="Stopped";throw e}catch(e:Exception){showError(e)}finally{busy=false}
        }
    }
    private suspend fun activate(file:File){
        status.text="Loading "+file.name
        ready=false
        withContext(Dispatchers.IO){if(engine.state.value is InferenceEngine.State.ModelReady || engine.state.value is InferenceEngine.State.Error)engine.cleanUp();engine.loadModel(file.absolutePath)}
        model=file;ready=true;prefs.edit().putString("lastModel",file.name).apply();status.text="Ready • "+file.name
    }
    private fun models(){
        if(busy)return
        val files=modelDir().listFiles()?.filter{it.name.endsWith(".gguf",true)}?:emptyList()
        val labels=listOf("Import from phone","Download from Hugging Face URL")+files.map{it.name}
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Models").setItems(labels.toTypedArray()){_,i->
            when(i){0->pickModel.launch(arrayOf("*/*"));1->downloadDialog();else->perform{activate(files[i-2])}}
        }.show()
    }
    private fun downloadDialog(initial:String=""){
        val field=EditText(this).apply{hint="https://huggingface.co/.../resolve/main/model.gguf";setSingleLine(false);setText(initial)}
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Hugging Face GGUF").setView(field).setPositiveButton("Download"){_,_->
            val address=field.text.toString().trim()
            perform{
                val url=URL(address);require(url.protocol=="https" && url.host=="huggingface.co" && url.path.contains("/resolve/") && url.path.endsWith(".gguf",true)){"Use a direct Hugging Face GGUF resolve URL"}
                val file=File(modelDir(),File(url.path).name);val tmp=File(file.path+".partial")
                status.text="Downloading "+file.name
                withContext(Dispatchers.IO){
                    val conn=url.openConnection() as HttpURLConnection
                    conn.connectTimeout=30000;conn.readTimeout=60000
                    try{require(conn.responseCode in 200..299){"HTTP "+conn.responseCode}
                    conn.inputStream.use{src->tmp.outputStream().use{out->val buf=ByteArray(65536);while(true){ensureActive();val n=src.read(buf);if(n<0)break;out.write(buf,0,n)}}};check(tmp.renameTo(file))}
                    finally{conn.disconnect();tmp.delete()}
                };activate(file)
            }
        }.setNegativeButton("Cancel",null).show()
    }
    private fun characters(){
        if(busy)return
        val names=Array(cards.length()){cards.getJSONObject(it).optString("name")}
        val items=arrayOf("Create character","Import JSON")+names
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Characters").setItems(items){_,i->
            when(i){0->editCard(-1);1->pickCard.launch(arrayOf("application/json","text/*","application/octet-stream"));else->editCard(i-2)}
        }.show()
    }
    private fun editCard(index:Int){
        val old=if(index<0)JSONObject() else cards.getJSONObject(index)
        val box=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
        val name=EditText(this).apply{hint="Name";setText(old.optString("name"))}
        val desc=EditText(this).apply{hint="Personality and definition";setText(old.optString("description"));minLines=4}
        val scenario=EditText(this).apply{hint="Scenario";setText(old.optString("scenario"))}
        box.addView(name);box.addView(desc);box.addView(scenario)
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Character").setView(box).setPositiveButton("Save"){_,_->
            if(name.text.isNotBlank()){old.put("name",name.text.toString()).put("description",desc.text.toString()).put("scenario",scenario.text.toString());if(index<0)cards.put(old)else cards.put(index,old);persist()}
        }.setNegativeButton("Cancel",null).show()
    }
    private fun chooseGroup(){
        if(busy)return
        val names=Array(cards.length()){cards.getJSONObject(it).optString("name")}
        val checked=BooleanArray(cards.length()){selected.contains(it)}
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Choose participants").setMultiChoiceItems(names,checked){_,i,v->checked[i]=v}.setPositiveButton("Next"){_,_->
            val next=checked.indices.filter{checked[it]}.take(10)
            if(next.isNotEmpty()){selected=next.toMutableList();androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Speaking order").setSingleChoiceItems(arrayOf("Automatic","Sequential","Random","Manual"),mode){d,i->mode=i;persist();d.dismiss()}.show();persist()}
        }.setNegativeButton("Cancel",null).show()
    }
    private fun generate(user:String?){
        if(!ready||busy)return
        if(user!=null){history.put(JSONObject().put("name","You").put("text",user));persist();render()}
        val chosen=when(mode){
            0->selected.firstOrNull{user?.contains(cards.getJSONObject(it).optString("name"),true)==true}?:selected[cursor++ % selected.size]
            2->selected.random()
            else->selected[cursor++ % selected.size]
        }
        if(mode==3){androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Who speaks?").setItems(selected.map{cards.getJSONObject(it).optString("name")}.toTypedArray()){_,i->reply(selected[i])}.show()}else reply(chosen)
    }
    private fun reply(index:Int){
        perform {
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
            status.text="Generating • "+name
            val recent=(maxOf(0,history.length()-12) until history.length()).joinToString("\n"){val m=history.getJSONObject(it);m.optString("name")+": "+m.optString("text").takeLast(1200)}.takeLast(4500)
            val lore=card.optJSONObject("character_book")?.optJSONArray("entries")
            val relevant=mutableListOf<String>()
            if(lore!=null)for(i in 0 until lore.length()){val e=lore.optJSONObject(i)?:continue;val keys=e.optJSONArray("keys")?:JSONArray();if(e.optBoolean("enabled",true)&&(e.optBoolean("constant")||(0 until keys.length()).any{recent.contains(keys.optString(it),true)}))relevant.add(e.optString("content"))}
            val prompt="Roleplay only as "+name+". Do not speak for other participants.\n"+card.optString("description").take(3500)+"\n"+card.optString("personality").take(1000)+"\n"+card.optString("scenario").take(1000)+"\n"+relevant.joinToString("\n").take(1200)+"\nMemory: "+(prefs.getString("memory","")?:"").take(800)+"\nMemory: "+(prefs.getString("memory","")?:"").take(800)+"\nConversation:\n"+recent+"\nRespond as "+name+"."
            val out=StringBuilder()
            val file=model ?: error("No model loaded")
            // Reset native chat context so another character cannot inherit previous hidden turns.
            withContext(Dispatchers.IO){ engine.cleanUp(); engine.loadModel(file.absolutePath) }
            engine.sendUserPrompt(prompt,maxTokens).collect{token->out.append(token);render(name+": "+out)}
            if(out.isBlank()) error("Model returned no tokens. Reload the model and try a shorter character definition.")
            if(out.isNotBlank()){history.put(JSONObject().put("name",name).put("text",out.toString()));persist()}
            render();status.text="Ready • "+model?.name
        }
    }
    private fun settingsDialog(){
        if(busy)return
        val box=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
        val turns=EditText(this).apply{hint="Replies per turn (1-5)";inputType=2;setText(autoTurns.toString())}
        val tokens=EditText(this).apply{hint="Maximum output tokens (64-512)";inputType=2;setText(maxTokens.toString())}
        box.addView(TextView(this).apply{text="Group replies per user message"});box.addView(turns)
        box.addView(TextView(this).apply{text="Maximum response tokens"});box.addView(tokens)
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Generation settings").setView(box).setPositiveButton("Save"){_,_->
            autoTurns=(turns.text.toString().toIntOrNull()?:1).coerceIn(1,5)
            maxTokens=(tokens.text.toString().toIntOrNull()?:256).coerceIn(64,512)
            prefs.edit().putInt("autoTurns",autoTurns).putInt("maxTokens",maxTokens).apply()
        }.setNegativeButton("Cancel",null).show()
    }
    private fun memoryDialog(){
        if(busy)return
        val field=EditText(this).apply{hint="Persistent facts for the current conversation";minLines=4;setText(prefs.getString("memory",""))}
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Conversation memory").setView(field).setPositiveButton("Save"){_,_->prefs.edit().putString("memory",field.text.toString()).apply()}.setNegativeButton("Cancel",null).show()
    }
    private suspend fun fetchJson(address:String):String=withContext(Dispatchers.IO){
        val conn=URL(address).openConnection() as HttpURLConnection
        conn.connectTimeout=15000;conn.readTimeout=20000
        try{require(conn.responseCode in 200..299){"HTTP "+conn.responseCode};conn.inputStream.bufferedReader().use{it.readText()}}finally{conn.disconnect()}
    }
    private fun searchModels(){
        if(busy)return
        val field=EditText(this).apply{hint="Search GGUF models";setText("Qwen2.5-1.5B-Instruct-GGUF")}
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Hugging Face").setView(field).setPositiveButton("Search"){_,_->
            perform{
                val q=java.net.URLEncoder.encode(field.text.toString(),"UTF-8")
                val results=JSONArray(fetchJson("https://huggingface.co/api/models?search="+q+"&limit=25&sort=downloads&direction=-1"))
                val ids=(0 until results.length()).map{results.getJSONObject(it).optString("id")}.filter{it.isNotBlank()}
                if(ids.isEmpty()){status.text="No models found";return@perform}
                androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Repositories").setItems(ids.toTypedArray()){_,i->listWeights(ids[i])}.show()
            }
        }.setNegativeButton("Cancel",null).show()
    }
    private fun listWeights(id:String){
        perform{
            val obj=JSONObject(fetchJson("https://huggingface.co/api/models/"+id))
            val siblings=obj.optJSONArray("siblings")?:JSONArray()
            val weights=(0 until siblings.length()).map{siblings.getJSONObject(it).optString("rfilename")}.filter{it.endsWith(".gguf",true)}
            if(weights.isEmpty()){status.text="No GGUF files found";return@perform}
            androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Select quantization").setItems(weights.toTypedArray()){_,i->
                downloadDialog("https://huggingface.co/"+id+"/resolve/main/"+weights[i])
            }.show()
        }
    }
    private fun render(extra:String=""){
        transcript.text=(0 until history.length()).joinToString("\n\n"){val m=history.getJSONObject(it);m.optString("name")+": "+m.optString("text")}+if(extra.isEmpty())"" else "\n\n"+extra
        scroll.post{scroll.fullScroll(View.FOCUS_DOWN)}
    }
    private fun persist(){prefs.edit().putString("cards",cards.toString()).putString("history",history.toString()).putString("selected",JSONArray(selected).toString()).putInt("mode",mode).apply()}
    override fun onDestroy(){job?.cancel();if(isFinishing && ::engine.isInitialized)engine.destroy();super.onDestroy()}
}
