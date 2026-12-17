package app.couplespace.twogether

import android.app.Activity
import android.os.Bundle
import org.json.JSONObject
import java.io.File

class AlbumBookUploadQA : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        check(BuildConfig.DEBUG && packageName.endsWith(".cloudqa"))
        try {
            val item = AlbumItem("photo-id",File("photo.jpg"),"image/jpeg")
            val packed = item.pack().put("book","book-id")
            val linked = AlbumItem.unpack(File("unused"),packed).book
            check(linked == "book-id") { "linked: $linked" }
            check(item.pack().isNull("book")) { "plain book is not null" }
            val plain = AlbumItem.unpack(File("unused"),item.pack()).book
            check(plain.isNullOrBlank()) { "plain: $plain" }
            val queue = JSONObject().put("items",org.json.JSONArray().put(packed))
                .put("dir","job-id").put("space","space-id")
            val saved = File(filesDir,"album-book-queue")
            saved.writeText(queue.toString())
            val restored = JSONObject(saved.readText()).getJSONArray("items").getJSONObject(0)
            val persisted = AlbumItem.unpack(File("unused"),restored).book
            check(persisted == "book-id") { "persisted: $persisted" }
            check(JSONObject(saved.readText()).getString("space") == "space-id") { "space mismatch" }
            File(filesDir,"album-book-result").writeText("5 assertions passed\n")
        } catch (error: Throwable) {
            File(filesDir,"album-book-result").writeText(error.stackTraceToString())
        }
        finish()
    }
}
