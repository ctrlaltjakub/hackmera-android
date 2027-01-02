package computer.jakub.hackmera.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.*
import android.os.SystemClock
import android.widget.VideoView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.Lifecycle
import computer.jakub.hackmera.media.*
import kotlinx.coroutines.*
import java.io.File
import java.io.RandomAccessFile
import java.util.Locale

private suspend fun sound(file:File,index:Avi,from:Double) = withContext(Dispatchers.IO) {
    val fmt=index.pcm ?: return@withContext
    if(index.audio.isEmpty())return@withContext
    val encoding=if(fmt.bits==16) AudioFormat.ENCODING_PCM_16BIT else AudioFormat.ENCODING_PCM_8BIT
    val layout=if(fmt.channels==1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
    val size=AudioTrack.getMinBufferSize(fmt.rate,layout,encoding)
    if(size<1) return@withContext
    val track=AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
        .setAudioFormat(AudioFormat.Builder().setSampleRate(fmt.rate).setEncoding(encoding).setChannelMask(layout).build())
        .setBufferSizeInBytes(size*2).setTransferMode(AudioTrack.MODE_STREAM).build()
    try {
        track.play()
        RandomAccessFile(file,"r").use { input ->
            val start=(from*fmt.rate).toLong()
            for(packet in index.audio) {
                if(packet.startSample+packet.length/fmt.block<=start) continue
                ensureActive()
                val data=input.bytes(packet)
                var n=((start-packet.startSample).coerceAtLeast(0)*fmt.block).toInt()
                while(n<data.size) {
                    ensureActive()
                    val step=track.write(data,n,minOf(size,data.size-n),AudioTrack.WRITE_BLOCKING)
                    if(step<=0) break
                    n+=step
                }
            }
        }
        awaitCancellation()
    } finally { track.pause();track.flush();track.release() }
}

// Own the temporary copy until this viewer is disposed, including cancellation
// between finishing an IO operation and resuming on the UI thread.
internal suspend fun loadClip(item:Item,cache:()->File,ready:(File,Avi?)->Unit):Nothing {
    var temp:File?=null
    try {
        val (path,index)=withContext(Dispatchers.IO) {
            val file=item.local?.takeIf { item.payload()==null } ?: run {
                val dir=cache()
                require(item.file.size>=0 && dir.usableSpace-10_000_000L>item.file.size)
                val dest=File.createTempFile("clip-","."+item.file.ext.lowercase(),dir)
                temp=dest
                ensureActive()
                dest.outputStream().use { out ->
                    item.open().use { input ->
                        ensureActive()
                        val digest=transfer(input,out,item.file.size) { ensureActive() }
                        check(item.digest.isEmpty() || digest==item.digest) { "Video changed after the privacy check." }
                    }
                }
                dest
            }
            ensureActive()
            val parsed=if(item.file.ext=="AVI") RandomAccessFile(file,"r").use(Avi::read) else null
            file to parsed
        }
        ready(path,index)
        awaitCancellation()
    } finally {
        temp?.let { file -> withContext(NonCancellable+Dispatchers.IO) { file.delete() } }
    }
}

@Composable fun Clip(item:Item, modifier:Modifier) {
    val ctx=LocalContext.current
    var movie by remember(item) { mutableStateOf<File?>(null) }
    var index by remember(item) { mutableStateOf<Avi?>(null) }
    var problem by remember(item) { mutableStateOf(false) }
    LaunchedEffect(item) {
        try {
            loadClip(item,{ ctx.cacheDir }) { path,parsed ->
                index=parsed
                movie=path
            }
        } catch(e:CancellationException) { throw e }
        catch(e:Exception) { problem=true }
    }
    val path=movie
    val avi=index
    Box(modifier,contentAlignment=Alignment.Center) {
        if(problem) Text("Couldn’t open this clip. You can save the original.",color=Paper)
        else if(path==null) CircularProgressIndicator(color=Gold)
        else if(avi==null) AndroidView(factory={ context ->
            VideoView(context).also {
                it.setVideoPath(path.absolutePath)
                it.setMediaController(android.widget.MediaController(context))
                it.setOnErrorListener { _,_,_ -> problem=true;true }
                it.setOnPreparedListener { it.seekTo(1) }
            }
        },onRelease={it.stopPlayback()})
        else AviView(path,avi) { problem=true }
    }
}
@Composable private fun AviView(path:File,index:Avi,error:()->Unit) {
    var playing by remember { mutableStateOf(false) }
    var muted by remember { mutableStateOf(false) }
    var start by remember { mutableDoubleStateOf(0.0) }
    var at by remember { mutableDoubleStateOf(0.0) }
    var frame by remember { mutableStateOf<Bitmap?>(null) }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { playing=false;start=at }
    LaunchedEffect(playing,start,muted) {
        val audio=if(playing && !muted) launch {
            try { sound(path,index,start) }
            catch(e: CancellationException) { throw e }
            catch(_:Exception) { start=at;muted=true }
        } else null
        try {
            withContext(Dispatchers.IO) {
                RandomAccessFile(path,"r").use { src ->
                    var last:Packet?=null
                    val init=SystemClock.elapsedRealtime()
                    do {
                        val t=start+(if(playing)(SystemClock.elapsedRealtime()-init)/1000.0 else 0.0)
                        val packet=index.frames[(t*index.fps).toInt().coerceIn(0,index.frames.lastIndex)]
                        if(last!=packet) {
                            val bytes=src.bytes(packet)
                            val check=BitmapFactory.Options().apply {inJustDecodeBounds=true}
                            BitmapFactory.decodeByteArray(bytes,0,bytes.size,check)
                            require(check.outWidth in 1..4096 && check.outHeight in 1..4096)
                            frame=requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size))
                            last=packet
                        }
                        at=t.coerceAtMost(index.duration)
                        if(t>=index.duration) { playing=false;start=0.0;break }
                        if(playing) delay(10)
                    } while(playing && isActive)
                }
            }
        } catch(e:CancellationException){throw e}
        catch(_:Exception) { error() }
        finally { audio?.cancel() }
    }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f)) { frame?.let { ZoomImage(it,path.name,0,Modifier.fillMaxSize()) } }
        Row(Modifier.fillMaxWidth().padding(4.dp),verticalAlignment=Alignment.CenterVertically) {
            TextButton(onClick={ start=at.takeIf {it<index.duration} ?: 0.0;playing=!playing }) { Text(if(playing)"Pause" else "Play",color=Gold) }
            Slider(at.toFloat(),{ playing=false;start=it.toDouble();at=start },Modifier.weight(1f),
                valueRange=0f..index.duration.toFloat(),colors=SliderDefaults.colors(activeTrackColor=Mint,thumbColor=Gold))
            Text(String.format(Locale.ROOT,"%d:%02d",at.toInt()/60,at.toInt()%60),color=Paper)
            if(index.audio.isNotEmpty())TextButton(onClick={start=at;muted=!muted}){ Text(if(muted)"Sound" else "Mute",color=Gold) }
        }
    }
}
