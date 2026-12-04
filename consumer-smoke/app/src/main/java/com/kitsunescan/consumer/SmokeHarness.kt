package com.kitsunescan.consumer
import android.graphics.Bitmap
import com.kitsunescan.lab.*
import java.io.File
object SmokeHarness {
    fun run(model:File,hash:String,source:Bitmap):Bitmap {
        AndroidRestorationEngine().use { engine ->
            val out=engine.restore(ModelPackage("synthetic","1",hash,model,256),source,
                ProcessingProfile(),RuntimeConfig(threads=2))
            check(out.images.preprocessed==null && out.images.score==null)
            check(out.images.execution!!.actualProviders.containsKey("CPUExecutionProvider"))
            return out.images.result
        }
    }
}
