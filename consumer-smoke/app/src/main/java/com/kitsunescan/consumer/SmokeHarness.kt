package com.kitsunescan.consumer
import android.graphics.Bitmap
import com.kitsunescan.lab.*
import java.io.File
object SmokeHarness {
    fun run(model:File,hash:String,source:Bitmap,scale:Double=1.0):Bitmap {
        AndroidRestorationEngine().use { engine ->
            val out=engine.restore(ModelPackage("synthetic","1",hash,model,256),source,
                ProcessingProfile(scale=scale),RuntimeConfig(threads=2,selection=BackendSelection.AUTO))
            check(out.images.preprocessed==null && out.images.score==null)
            check(out.images.execution!!.actualProviders.containsKey("CPUExecutionProvider"))
            check(out.images.execution!!.actualBackend==Backend.CPU)
            check(out.images.execution!!.fallbackOccurred)
            check(out.effectiveConfig.outputWidth==source.width && out.effectiveConfig.outputHeight==source.height)
            return out.images.result
        }
    }
}
