package app.couplespace.twogether

import java.io.DataOutputStream
import java.io.File
import java.io.IOException

// Keep the original paired files available separately. This creates a portable
// JPEG+MP4 copy with XMP offsets for readers of Android Motion Photo 1.0.
internal fun writeMotionJpeg(still: File, mp4: File, output: File) {
    expectMedia(mp4.extension == "mp4" && mp4.length() > 0)
    val jpeg = File.createTempFile("cover-", ".jpg", output.parentFile)
    try {
        staticJpeg(still,jpeg)
        val length = mp4.length()
        val xml = """<x:xmpmeta xmlns:x="adobe:ns:meta/">
          <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
           <rdf:Description xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"
            xmlns:Container="http://ns.google.com/photos/1.0/container/"
            xmlns:Item="http://ns.google.com/photos/1.0/container/item/"
            GCamera:MotionPhoto="1" GCamera:MotionPhotoVersion="1"
            GCamera:MotionPhotoPresentationTimestampUs="-1"
            GCamera:MicroVideo="1" GCamera:MicroVideoVersion="1" GCamera:MicroVideoOffset="$length">
             <Container:Directory><rdf:Seq>
              <rdf:li rdf:parseType="Resource"><Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary" Item:Length="0" Item:Padding="0"/></rdf:li>
              <rdf:li rdf:parseType="Resource"><Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="$length" Item:Padding="0"/></rdf:li>
             </rdf:Seq></Container:Directory>
           </rdf:Description>
          </rdf:RDF>
        </x:xmpmeta>"""
        val xmp = ("http://ns.adobe.com/xap/1.0/\u0000"+xml).encodeToByteArray()
        DataOutputStream(output.outputStream().buffered()).use { out ->
            jpeg.inputStream().use { input ->
                if (input.read()!=255 || input.read()!=216) throw IOException("Invalid JPEG")
                out.writeShort(0xffd8)
                out.writeShort(0xffe1)
                out.writeShort(xmp.size+2)
                out.write(xmp)
                input.copyTo(out)
            }
            mp4.inputStream().use { it.copyTo(out) }
        }
        val range = MotionPhoto.inspect(output)
        expectMedia(range?.length == length && range.offset == output.length()-length)
    } catch (e: Exception) {
        output.delete()
        throw IOException("Cannot export motion photo",e)
    } finally { jpeg.delete() }
}
