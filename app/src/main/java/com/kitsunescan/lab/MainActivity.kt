package com.kitsunescan.lab

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.widget.*
import android.view.View
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.*

class MainActivity : Activity() {
    private val executor=Executors.newSingleThreadExecutor()
    private val cancelled=AtomicBoolean(false)
    private val sessionCache=SessionCache()
    private var busy=false
    private var model:File?=null
    private var modelHash=""
    private var image:Uri?=null
    private var output:LabResult?=null
    private var diagnosticExport:DiagnosticExport?=null
    private lateinit var status:TextView
    private lateinit var originalView:ImageView
    private lateinit var resultView:ImageView
    private lateinit var modelButton:Button
    private lateinit var encryptedButton:Button
    private lateinit var imageButton:Button
    private lateinit var runButton:Button
    private lateinit var repeatButton:Button
    private lateinit var cancelButton:Button
    private lateinit var saveButton:Button
    private lateinit var exportButton:Button
    private lateinit var tile:Spinner
    private lateinit var edge:Spinner
    private lateinit var scale:Spinner
    private lateinit var interpolation:Spinner
    private lateinit var scaleWindow:CheckBox
    private lateinit var window:EditText
    private lateinit var offset:EditText
    private lateinit var threads:Spinner
    private lateinit var backend:Spinner
    private lateinit var strict:CheckBox
    private lateinit var blend:Spinner
    private lateinit var samples:Spinner
    private lateinit var reuseSession:CheckBox
    private lateinit var releaseSession:Button
    private lateinit var probeButton:Button
    private var lastReport=""
    private var backends=listOf(Backend.CPU,Backend.XNNPACK)
    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        val scroll=ScrollView(this)
        val layout=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(24,24,24,24) }
        scroll.addView(layout); setContentView(scroll)
        fun text(s:String)=TextView(this).apply { text=s; textSize=16f; layout.addView(this) }
        fun button(s:String, action:()->Unit)=Button(this).apply { text=s; setOnClickListener { action() }; layout.addView(this) }
        fun spinner(values:List<String>, index:Int)=Spinner(this).apply {
            adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,values)
            setSelection(index); layout.addView(this)
        }
        fun number(s:String)=EditText(this).apply { inputType=android.text.InputType.TYPE_CLASS_NUMBER; setText(s); layout.addView(this) }
        text("STRnet2 Android Lab · 0.2.7 推理尺度实验")
        modelButton=button("导入 ONNX 模型") { pick(1,"application/octet-stream") }
        encryptedButton=button("导入加密模型 ZIP") { pick(4,"application/zip") }
        imageButton=button("选择图片") { pick(2,"image/*") }
        text("处理配置（ProcessingProfile）"); text("分块大小（与模型对应）"); tile=spinner(listOf("256","512"),1)
        text("基础图像最长边（放大前）"); edge=spinner(listOf("原始","2400","1600","1200"),0)
        text("推理放大倍率"); scale=spinner(listOf("原始 (1×)","1.5×","2×","2.5×"),0)
        text("放大插值"); interpolation=spinner(listOf("Bicubic","Lanczos4"),0)
        scaleWindow=CheckBox(this).apply { text="高斯窗口随放大倍率调整"; layout.addView(this) }
        text("高斯局部窗口（11–151 奇数）"); window=number("101")
        text("二值化偏移"); offset=number("10")
        val libs=File(applicationInfo.nativeLibraryDir)
        val dspSetup=runCatching { Backend.configureDspPath(libs.absolutePath) }.exceptionOrNull()
        backends=Backend.available(libs.absolutePath)
        text("运行配置（RuntimeConfig）"); text("推理后端（实际执行结果见日志）")
        backend=spinner(backends.map { it.label },0)
        strict=CheckBox(this).apply { text="严格禁止 CPU 回退（加速后端）"; layout.addView(this) }
        text("融合实现（同模型同规则）")
        blend=spinner(BlendMode.values().map { it.label },2)
        text("内存采样间隔（块）"); samples=spinner(listOf("8","1"),0)
        reuseSession=CheckBox(this).apply { text="复用已验证模型 Session"; isChecked=true; layout.addView(this) }
        releaseSession=button("释放模型 Session") { releaseModelSession() }
        text("CPU / XNNPACK 线程"); threads=spinner(listOf("1","2","4","6","8"),2)
        text("QNN 库: GPU=${File(libs,"libQnnGpu.so").isFile} / HTP=${File(libs,"libQnnHtp.so").isFile}")
        text("ORT 注册后端: ${ai.onnxruntime.OrtEnvironment.getAvailableProviders().joinToString()}"+(dspSetup?.let { "\nDSP 路径设置失败: ${it.message}" } ?: ""))
        probeButton=button("测试所选后端（无需照片或模型）") { probe() }
        runButton=button("开始处理") { start() }
        repeatButton=button("连续10轮测试（同图，首轮冷启动）") { start(10) }
        cancelButton=button("取消（分块边界）") { cancelled.set(true) }
        saveButton=button("保存结果 PNG") {
            if(output!=null) startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                type="image/png"; addCategory(Intent.CATEGORY_OPENABLE); putExtra(Intent.EXTRA_TITLE,"kitsunescan-result.png")
            },3)
        }
        exportButton=button("导出画质实验 ZIP") {
            if(diagnosticExport!=null) AlertDialog.Builder(this)
                .setTitle("导出画质实验数据")
                .setMessage("ZIP 包含原始试卷（含手写）、模型输入、AI 结果、手写分数和运行参数。仅保存到你选择的位置，不自动上传。分享前请确认隐私。")
                .setNegativeButton("取消",null)
                .setPositiveButton("选择保存位置") { _,_ ->
                    startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                        type="application/zip"; addCategory(Intent.CATEGORY_OPENABLE)
                        putExtra(Intent.EXTRA_TITLE,"kitsunescan-quality.zip")
                    },5)
                }.show()
        }
        status=text("未选择模型及图片。无网络权限。").apply { setTextIsSelectable(true) }
        button("复制最近诊断日志") {
            val clipboard=getSystemService(android.content.ClipboardManager::class.java)
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("KitsuneScan Lab",lastReport.ifBlank { status.text.toString() }))
            Toast.makeText(this,"已复制诊断",Toast.LENGTH_SHORT).show()
        }
        text("原图")
        originalView=ImageView(this).apply { adjustViewBounds=true; maxHeight=800; layout.addView(this) }
        text("结果 / 诊断")
        resultView=ImageView(this).apply { adjustViewBounds=true; maxHeight=800; layout.addView(this) }
        val diagnostic=spinner(listOf("结果","模型输入","手写分数"),0)
        diagnostic.onItemSelectedListener=object:android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(p:AdapterView<*>?) {}
            override fun onItemSelected(p:AdapterView<*>?,v:View?,pos:Int,id:Long) {
                output?.let { resultView.setImageBitmap(when(pos){1->it.preprocessed;2->it.score;else->it.result}) }
            }
        }
        val existing=File(cacheDir,"strnet2.onnx")
        val previousHash=getPreferences(MODE_PRIVATE).getString("modelHash",null)
        if(existing.isFile && previousHash!=null) {
            model=existing; modelHash=previousHash
            val previousTile=getPreferences(MODE_PRIVATE).getInt("modelTile",512)
            tile.setSelection(if(previousTile==256)0 else 1)
            status.text="已恢复上次模型 SHA256: $previousHash"
        }
        controls(false)
    }
    private fun controls(value:Boolean) {
        busy=value; modelButton.isEnabled=!value; encryptedButton.isEnabled=!value; imageButton.isEnabled=!value
        runButton.isEnabled=!value && model!=null && image!=null
        repeatButton.isEnabled=runButton.isEnabled
        cancelButton.isEnabled=value; saveButton.isEnabled=!value && output!=null; probeButton.isEnabled=!value
        exportButton.isEnabled=!value && diagnosticExport!=null
        listOf(tile,edge,scale,interpolation,scaleWindow,window,offset,threads,backend,strict,blend,samples,reuseSession,releaseSession).forEach { it.isEnabled=!value }
    }
    private fun pick(code:Int,type:String) {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            this.type=if(code==1 || code==4) "*/*" else type; addCategory(Intent.CATEGORY_OPENABLE)
        },code)
    }
    @Deprecated("Activity result API for P0")
    override fun onActivityResult(request:Int,result:Int,data:Intent?) {
        super.onActivityResult(request,result,data)
        val uri=data?.data ?: return
        if(result!=RESULT_OK || busy) return
        when(request) {
            1 -> importModel(uri, null)
            4 -> {
                val password=EditText(this).apply {
                    inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                    isSingleLine=true
                }
                AlertDialog.Builder(this).setTitle("模型包密码（本地解密）")
                    .setView(password).setNegativeButton("取消",null)
                    .setPositiveButton("导入") { _,_ ->
                        val chars=password.text.toString().toCharArray()
                        password.text.clear()
                        importModel(uri,chars)
                    }.show()
            }
            2 -> { image=uri; output=null; diagnosticExport=null; originalView.setImageDrawable(null); resultView.setImageDrawable(null); status.text="图片已选择"; controls(false) }
            5 -> {
                val snapshot=diagnosticExport ?: return
                controls(true); cancelButton.isEnabled=false
                executor.execute {
                    var temp:File?=null
                    try {
                        val archive=File.createTempFile("quality-", ".zip", cacheDir)
                        temp=archive
                        archive.outputStream().use { snapshot.writeTo(it) }
                        checkNotNull(contentResolver.openOutputStream(uri,"wt")).use { dest ->
                            archive.inputStream().use { it.copyTo(dest) }
                        }
                        runOnUiThread { status.append("\n已保存画质实验 ZIP"); controls(false) }
                    } catch(e:Exception) {
                        runOnUiThread { status.append("\n导出失败（请删除不完整的目标文件）: ${e.message}"); controls(false) }
                    } finally { temp?.delete() }
                }
            }
            3 -> {
                val bitmap=output?.result ?: return
                controls(true); cancelButton.isEnabled=false
                executor.execute {
                    try {
                        contentResolver.openOutputStream(uri,"wt")!!.use { check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) }
                        runOnUiThread { status.append("\n已保存 PNG"); controls(false) }
                    } catch(e:Exception) { runOnUiThread { status.append("\n保存失败: ${e.message}"); controls(false) } }
                }
            }
        }
    }
    private fun importModel(uri:Uri,password:CharArray?) {
        val block=tile.selectedItem.toString().toInt()
        controls(true); cancelButton.isEnabled=false
        executor.execute {
            try {
                sessionCache.close()
                val file=File(cacheDir,"strnet2.onnx")
                val hash=contentResolver.openInputStream(uri)!!.use { ModelFiles.importModel(it,file,block,password) }
                runOnUiThread {
                    model=file; modelHash=hash; output=null; diagnosticExport=null; resultView.setImageDrawable(null)
                    getPreferences(MODE_PRIVATE).edit().putString("modelHash",hash).putInt("modelTile",block).apply()
                    status.text="模型 SHA256: $hash"; controls(false)
                }
            } catch(e:Exception) {
                runOnUiThread { status.text="模型导入失败（请检查密码、分块或文件）: ${e.javaClass.simpleName}"; controls(false) }
            } finally { password?.fill('\u0000') }
        }
    }
    private fun releaseModelSession() {
        controls(true); cancelButton.isEnabled=false
        executor.execute {
            val report=try { sessionCache.close(); "模型 Session 已释放，下一次将重新加载" }
                       catch(e:Exception) { "释放 Session 失败: ${e.message}" }
            runOnUiThread { lastReport=report; status.text=report; controls(false) }
        }
    }
    private fun probe() {
        val selected=backends[backend.selectedItemPosition]
        val cores=threads.selectedItem.toString().toInt()
        controls(true); cancelButton.isEnabled=false
        status.text="硬件探针运行中：${selected.label}"
        executor.execute {
            val since=BackendDiagnostics.timestamp()
            val report=try {
                sessionCache.close()
                val bytes=assets.open("backend-probe.b64").bufferedReader().use { android.util.Base64.decode(it.readText(),android.util.Base64.DEFAULT) }
                BackendDiagnostics.probe(bytes,cacheDir,applicationInfo.nativeLibraryDir,selected,cores)
            } catch(e:Exception) {
                "硬件探针失败：${selected.label}\n${e.message}\n"+BackendDiagnostics.nativeLogs(since)
            }
            runOnUiThread { lastReport=report; status.text=report; controls(false) }
        }
    }
    private fun start(repeat:Int=1) {
        val file=model ?: return; val uri=image ?: return
        val block=tile.selectedItem.toString().toInt()
        val maxEdge=edge.selectedItem.toString().toIntOrNull() ?: 0
        val factor=InferenceScaleAdapter.FACTORS[scale.selectedItemPosition]
        val method=ScaleInterpolation.values()[interpolation.selectedItemPosition]
        val adjustWindow=scaleWindow.isChecked
        val win=window.text.toString().toIntOrNull()
        val off=offset.text.toString().toIntOrNull()
        if(win==null || win !in 11..151 || win%2==0 || off==null || off !in 0..30) {
            status.text="窗口须为11–151奇数；偏移0–30"; return
        }
        val actualWindow=InferenceScaleAdapter.window(win,factor,adjustWindow)
        val cores=threads.selectedItem.toString().toInt()
        val chosen=backends[backend.selectedItemPosition]
        val noFallback=strict.isChecked
        val blendMode=BlendMode.values()[blend.selectedItemPosition]
        val sampleEvery=samples.selectedItem.toString().toInt()
        val reuse=reuseSession.isChecked
        if(repeat>1 && !reuse) { status.text="连续测试请先勾选 Session 复用"; return }
        cancelled.set(false); output=null; diagnosticExport=null; originalView.setImageDrawable(null); resultView.setImageDrawable(null); controls(true)
        status.text="读取图片…"
        lastReport=""
        executor.execute {
            val since=BackendDiagnostics.timestamp()
            val rounds=mutableListOf<BenchmarkRound>()
            fun partialReport(message:String):String =
                if(repeat==1) message else RepeatBenchmark.summary(rounds,repeat)+"\n"+message+
                    "\n\n"+rounds.mapIndexed { i,r -> "第${i+1}轮\n${r.log}" }.joinToString("\n\n")+
                    "\n模型 SHA256: "+modelHash
            try {
                if(!reuse || repeat>1) sessionCache.close()
                val hash=java.security.MessageDigest.getInstance("SHA-256")
                file.inputStream().use { src -> val b=ByteArray(65536); while(true) { val n=src.read(b); if(n<0)break; hash.update(b,0,n) } }
                require(hash.digest().joinToString(""){"%02x".format(it)}==modelHash) { "模型 SHA256 不符，请重新导入" }
                var decodedWidth=0; var decodedHeight=0
                val source=ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver,uri)) { decoder, info, _ ->
                    val w=info.size.width; val h=info.size.height
                    decodedWidth=w; decodedHeight=h
                    val plan=InferenceScaleAdapter.plan(w,h,maxEdge,factor)
                    decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setTargetSize(plan.baseWidth,plan.baseHeight)
                }
                // Flatten transparency against white, as PC Lab does.
                val baseImage=Bitmap.createBitmap(source.width,source.height,Bitmap.Config.ARGB_8888)
                android.graphics.Canvas(baseImage).apply { drawColor(android.graphics.Color.WHITE); drawBitmap(source,0f,0f,null) }
                source.recycle()
                val plan=InferenceScaleAdapter.plan(baseImage.width,baseImage.height,0,factor)
                val scaleStart=android.os.SystemClock.elapsedRealtime()
                val opaque=InferenceScaleAdapter.resize(baseImage,plan,method)
                val scaleMs=android.os.SystemClock.elapsedRealtime()-scaleStart
                val scaleReport="基础图 ${baseImage.width}×${baseImage.height} → 推理 ${opaque.width}×${opaque.height} | ${factor}× | ${if(opaque===baseImage) "无插值" else method.name} | 窗口 $win → $actualWindow | 放大 ${scaleMs}ms（推理计时外）"
                runOnUiThread { originalView.setImageBitmap(opaque) }
                for(index in 1..repeat) {
                    if(cancelled.get()) throw java.util.concurrent.CancellationException("已取消")
                    val r=Engine.run(file,opaque,block,actualWindow,off,cores,{cancelled.get()},chosen,applicationInfo.nativeLibraryDir,noFallback,blendMode,sampleEvery,
                        if(reuse) sessionCache else null,modelHash) { done,total ->
                        runOnUiThread { status.text="${if(repeat>1) "第 $index/$repeat 轮 · " else ""}${chosen.label} 推理 $done / $total" }
                    }
                    rounds.add(BenchmarkRound(r.totalMs,r.runMs,r.peakPssMiB,r.sessionHit,scaleReport+"\n"+r.log))
                    if(index<repeat) {
                        // Intermediate images were never published to the UI; safe to recycle.
                        r.result.recycle(); r.preprocessed?.recycle(); r.score?.recycle()
                        val report=partialReport("继续下一轮")
                        runOnUiThread { lastReport=report }
                    } else {
                        val report=if(repeat==1) scaleReport+"\n"+r.log+"\n模型 SHA256: "+modelHash else partialReport("测试结束")
                        val display=if(repeat==1) report else RepeatBenchmark.summary(rounds,repeat)+"\n\n最后一轮\n"+scaleReport+"\n"+r.log+"\n模型 SHA256: "+modelHash
                        val parameters=org.json.JSONObject().apply {
                            put("app_version",packageManager.getPackageInfo(packageName,0).versionName)
                            put("profile_id","strnet2-experimental"); put("profile_version",1); put("profile_schema_version",1)
                            put("model_sha256",modelHash); put("source_width",decodedWidth); put("source_height",decodedHeight)
                            put("requested_max_edge",maxEdge); put("tile",block); put("window",actualWindow); put("offset",off)
                            put("base_width",baseImage.width); put("base_height",baseImage.height)
                            put("inference_scale",factor); put("interpolation",if(opaque===baseImage) "none" else method.name)
                            put("requested_interpolation",method.name); put("scale_window",adjustWindow)
                            put("base_window",win); put("scale_ms",scaleMs)
                            put("inference_width",opaque.width); put("inference_height",opaque.height)
                            put("threads",cores); put("backend",chosen.name); put("strict",noFallback)
                            put("blend",blendMode.name); put("sample_every",sampleEvery); put("reuse_session",reuse)
                            put("repeat_requested",repeat); put("exported_round",index)
                        }
                        val snapshot=DiagnosticExport(opaque,r,parameters,report,if(opaque!==baseImage) baseImage else null)
                        runOnUiThread {
                            diagnosticExport=snapshot
                            output=r; resultView.setImageBitmap(r.result)
                            lastReport=report; status.text=display; controls(false)
                        }
                    }
                }
            } catch(e:Exception) {
                runCatching { sessionCache.close() }
                val details="处理结束: ${e.message}"+if(chosen==Backend.GPU || chosen==Backend.NPU) "\n"+BackendDiagnostics.nativeLogs(since) else ""
                val report=partialReport(details)
                runOnUiThread { lastReport=report; status.text=report; controls(false) }
            }
            catch(e:OutOfMemoryError) { runCatching { sessionCache.close() }; val report=partialReport("内存不足，请选择更小的图像/分块"); runOnUiThread { lastReport=report; status.text=report; controls(false) } }
            catch(e:LinkageError) { runCatching { sessionCache.close() }; val report=partialReport("原生库加载失败: ${e.message}"); runOnUiThread { lastReport=report; status.text=report; controls(false) } }
        }
    }
    override fun onDestroy() {
        cancelled.set(true)
        // Queue disposal on the same worker, after any in-flight inference.
        executor.execute { runCatching { sessionCache.close() } }
        executor.shutdown()
        super.onDestroy()
    }
}
