package app.couplespace.twogether

import android.app.Activity
import android.os.Bundle
import java.io.File
import java.io.IOException
import org.json.JSONArray
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import androidx.media3.datasource.DataSpec
import android.net.Uri

class CloudQA : Activity() {
    private fun say(s:String) { File(filesDir,"result").appendText("$s\n") }
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        check(BuildConfig.DEBUG && packageName.endsWith(".cloudqa"))
        check(BuildConfig.SERVER_URL.startsWith("http://127.0.0.1:"))
        CoroutineScope(Dispatchers.IO).launch {
            try { verify() } catch (e: Throwable) {
                say("ERROR ${e.javaClass.simpleName} ${(e as? ServerError)?.status} ${e.stackTrace.filter { it.className.startsWith("app.couplespace") }.take(3)}")
            } finally { runOnUiThread { finish() } }
        }
    }
    suspend fun verify() {
        val accounts=JSONArray(File(filesDir,"accounts").readText())
        val api=PocketBase(this)
        val storage=CloudTransfer(api)
        val repo=(application as CoupleApplication).repository
        repo.state.first { it.ready }
        fun cred(i:Int)=accounts.getJSONObject(i)
        val owner=api.login(cred(0).getString("email"),cred(0).getString("password"))
        val peer=api.login(cred(1).getString("email"),cred(1).getString("password"))
        val local=LocalData(this,owner.id)
        val other=LocalData(this,peer.id)
        val movie=File(filesDir,"fixture.mp4")
        val photo=File(filesDir,"fixture.jpg")
        val checkpointID = File(filesDir, "video-id")
        if (intent.getStringExtra("mode") == "first") checkpointID.writeText(newId())
        val draft = if (checkpointID.exists()) checkpointID.readText() else newId()
        val binding="album/$draft"
        val staged=Attachment("fixture.mp4","video/mp4",movie)
        val mode=intent.getStringExtra("mode")
        say("start $mode")
        if (mode=="first") {
            try {
                storage.upload(owner,local,binding,staged) { done,total ->
                    if (done in 1 until total) throw IOException("intentional stop")
                }
                error("pause not hit")
            } catch(e:IOException) {
                if (e.message!="intentional stop") throw e
                say("paused 1")
                return
            }
        }
        if (mode=="resume") {
            val ref=storage.upload(owner,local,binding,staged) { done,total ->say("checkpoint $done/$total")}
            val original=api.write(owner,"album",null,json("id" to draft,"owner" to owner.id,"space" to owner.space,"cloudMedia" to JSONArray().put(ref)))
            check(original.refs().single().id==ref.id)
            check(api.record(peer,"album",draft).id==draft)
            val r=storage.Reader(peer,other,ref.id,binding,File(filesDir,"testblocks")) {true}
            check(r.layout().count==2)
            val data=r.chunk(0)
            check(data.contentEquals(movie.inputStream().use { it.readNBytes(CLOUD_PLAIN) }))
            say("read paused 1")
            return
        }
        if (mode=="read") {
            val rec=api.record(peer,"album",draft)
            val ref=rec.refs().single()
            val r=storage.Reader(peer,other,ref.id,binding,File(filesDir,"testblocks")){true}
            val saved=File(filesDir,"received.mp4")
            r.write(saved)
            check(movie.readBytes().contentEquals(saved.readBytes()))
            val video=CloudVideoSource(r)
            val pos=CLOUD_PLAIN-271
            val buffer=ByteArray(512)
            video.open(DataSpec.Builder().setUri(Uri.parse("twogether://private/video")).setPosition(pos.toLong()).build())
            val first=video.read(buffer,0,512)
            check(first==271 && video.read(buffer,first,512-first)==512-first)
            check(movie.readBytes().copyOfRange(pos,pos+512).contentEquals(buffer))
            video.close()
            say("video verified")
            val done=CompletableDeferred<Boolean>()
            val player=withContext(Dispatchers.Main){
                androidx.media3.exoplayer.ExoPlayer.Builder(this@CloudQA).build().apply {
                    addListener(object:androidx.media3.common.Player.Listener{
                        override fun onPlaybackStateChanged(state:Int) {
                            if (state==androidx.media3.common.Player.STATE_READY) done.complete(true)
                        }
                        override fun onPlayerError(error:androidx.media3.common.PlaybackException){ done.complete(false) }
                    })
                    val source=androidx.media3.exoplayer.source.ProgressiveMediaSource.Factory { CloudVideoSource(r) }
                    setMediaSource(source.createMediaSource(androidx.media3.common.MediaItem.fromUri("twogether://private/video")))
                    prepare()
                }
            }
            try {
                check(withTimeout(18000){done.await()})
                say("Media3 prepared")
            } finally {withContext(Dispatchers.Main){player.release()}}

            val poster=storage.Reader(peer,other,ref.getString("tile"),binding,File(filesDir,"testblocks")){true}
            val dest=File(filesDir,"poster.jpg")
            poster.write(dest)
            check(android.graphics.BitmapFactory.decodeFile(dest.path)!=null)
            api.delete(owner,"album",draft)
            try { api.storage(peer,"/${ref.id}/download",json());error("retired grant") }
            catch(e:ServerError){check(e.status==404)}
            say("poster+revocation verified")
            return
        }
        if (mode=="photo") {
            repo.login(cred(0).getString("email"),cred(0).getString("password"))
            val id=newId()
            val src=File(filesDir,"image.jpg")
            photo.copyTo(src,true)
            repo.save("album",json(),draftId=id,field="photo",files=listOf(Attachment("sample.jpg","image/jpeg",src)))
            val row=api.record(peer,"album",id)
            check(row.refs().size==1)
            val old=api.write(owner,"album",null,json("id" to newId(),"owner" to owner.id,"space" to owner.space),"photo",listOf(Attachment("fixture.jpg","image/jpeg",photo)))
            repo.logout()
            repo.login(cred(1).getString("email"),cred(1).getString("password"))
            repo.synchronize("album")
            check(repo.mediaFile("album",row,"photo")==null)
            val tile=repo.albumImage(row,AlbumSize.TILE)
            check(tile.isFile && repo.mediaFile("album",row,"photo")==null)
            val preview=repo.albumImage(row,AlbumSize.PREVIEW)
            check(preview.isFile && repo.mediaFile("album",row,"photo")==null)
            val full=repo.albumImage(row,AlbumSize.ORIGINAL)
            check(photo.readBytes().contentEquals(full.readBytes()))
            check(repo.albumImage(row,AlbumSize.ORIGINAL)==full)
            check(repo.albumImage(old,AlbumSize.ORIGINAL).readBytes().contentEquals(photo.readBytes()))
            api.delete(owner,"album",id);api.delete(owner,"album",old.id)
            repo.synchronize("album")
            check(!tile.exists() && !preview.exists() && !full.exists())
            say("new photo+thumbnail+cache+legacy+delete verified")
        }
        if (mode=="mixed") {
            if(repo.state.value.session!=null) repo.logout()
            repo.login(cred(0).getString("email"),cred(0).getString("password"))
            fun attach():Attachment{
                val source=File(filesDir,newId()+".jpg")
                photo.copyTo(source,true)
                return Attachment(source.name,"image/jpeg",source)
            }
            val base=json("owner" to owner.id, "space" to owner.space,"body" to "old entry")
            val old=api.write(owner,"journals",null,base,"photos",listOf(attach()))
            repo.save("journals",json("body" to "both"),old.id,field="photos+",files=listOf(attach()))
            val both=api.record(peer,"journals",old.id)
            check(both.refs().size==1 && both.legacyNames("photos").size==1 && both.filenames("photos").size==2)
            val names=both.filenames("photos")
            val ref=both.refs()[0]
            try {
                api.write(owner,"album",null,json("id" to newId(),"space" to owner.space,"owner" to owner.id,"cloudMedia" to JSONArray().put(ref)))
                error("unrelated media accepted")
            }catch(e:ServerError){check(e.status==400)}
            repo.save("journals",json("body" to "cloud","photos-" to JSONArray().put(names[0])),old.id)
            val cloudOnly=api.record(peer,"journals",old.id)
            check(cloudOnly.filenames("photos")==listOf(names[1]))
            val journalReader=storage.Reader(peer,other,ref.id,"journals/"+old.id,File(filesDir,"testblocks")){true}
            val original=File(filesDir,"orig.jpg")
            journalReader.write(original)
            check(original.readBytes().contentEquals(photo.readBytes()))
            repo.save("journals",json("body" to "text","photos-" to JSONArray().put(names[1])),old.id)
            check(api.record(peer,"journals",old.id).filenames("photos").isEmpty())
            try {api.storage(peer,"/${ref.id}/download",json());error("unlinked still visible")}catch(e:ServerError){check(e.status==404)}
            api.delete(owner,"journals",old.id)
            say("journal+cross-record refusal ok")
            val checklist=api.write(owner,"checklist",null,json("space" to owner.space,"title" to newId()))
            repo.save("checklist",json("completed" to true),checklist.id,field="completionMedia",files=listOf(attach()))
            val loaded=api.record(peer,"checklist",checklist.id)
            check(loaded.refs().size==1)
            api.write(peer,"checklist",checklist.id,json("completed" to false))
            check(api.record(owner,"checklist",checklist.id).refs().isEmpty())
            api.delete(owner,"checklist",checklist.id)
            say("checklist ok")
            repo.save("spaces",json(),owner.space,field="cover",files=listOf(attach()))
            check(api.record(peer,"spaces",owner.space).refs().size==1)
            repo.save("spaces",json("cover" to ""),owner.space)
            check(api.record(peer,"spaces",owner.space).refs().isEmpty())
            say("cover ok")
            val voice=File(filesDir,"fixture.m4a")
            for ((kind,attachment) in listOf("voice" to Attachment(voice.name,"audio/mp4",voice),"image" to attach())) {
                val messageID=newId()
                val result=storage.upload(owner,local,"messages/"+messageID,attachment){_,_->}
                val msg=api.write(owner,"messages",null,json("owner" to owner.id,"space" to owner.space,"kind" to kind,"id" to messageID,"cloudMedia" to JSONArray().put(result)))
                check(msg.refs().single().id==result.id)
                val audio=storage.Reader(peer,other,result.id,"messages/"+messageID,File(filesDir,"testblocks")) {true}
                audio.write(original)
                check(original.readBytes().contentEquals(attachment.file.readBytes()))
                api.action(owner,"recall",messageID)
                check(api.record(peer,"messages",messageID).refs().isEmpty())
                try {api.storage(peer,"/${result.id}/download",json());error("recalled still visible")}catch(e:ServerError){check(e.status==404)}
                say("chat $kind + recall verified")
            }
            say("PASS mixed")
        }
        if(mode=="legacy") {
            val old = api.write(owner,"album",null,json("id" to newId(),"owner" to owner.id,"space" to owner.space),
                "photo",listOf(Attachment("fixture.jpg","image/jpeg",photo)))
            val name=old.getString("photo")
            val token=api.fileToken(peer)
            val target=File(filesDir,"legacy-resume.jpg")
            val url=BuildConfig.SERVER_URL+"/api/files/album/"+old.id+"/"+name+"?token="+token
            val req=okhttp3.Request.Builder().url(url).header("Range","bytes=0-8191").build()
            okhttp3.OkHttpClient().newCall(req).execute().use { r ->
                say("old range status="+r.code+" hasEtag="+(r.header("ETag")!=null))
                target.writeBytes(r.body!!.bytes().take(8192).toByteArray())
                File(target.path+".etag").delete()
            }
            api.legacyMedia(token,"album",old.id,name,target)
            check(target.readBytes().contentEquals(photo.readBytes()))
            target.writeBytes(ByteArray(8300))
            api.legacyMedia(token,"album",old.id,name,target)
            check(target.readBytes().contentEquals(photo.readBytes()))
            target.writeBytes(ByteArray(3890))
            File(target.path+".etag").writeText("\"wrong-tag\"")
            api.legacyMedia(token,"album",old.id,name,target)
            check(target.readBytes().contentEquals(photo.readBytes()))
            api.delete(owner,"album",old.id)
            say("legacy ETag resume and stale fallback OK")
        }
    }
}
