package github.zerorooot.nap511.y115

import java.util.Locale

object MediaInfoPolicy {
    const val UNKNOWN="未知"
    fun resolution(width:Int,height:Int)=if(width>0&&height>0)"$width × $height" else UNKNOWN
    fun decimal(n:Double)=String.format(Locale.ROOT,"%.2f",n).trimEnd('0').trimEnd('.')
    fun frameRate(rate:Float)=if(rate.isFinite()&&rate>0)decimal(rate.toDouble())+" fps" else UNKNOWN
    fun bitrate(rate:Int)=when {
        rate<=0->UNKNOWN
        rate>=1000000->decimal(rate/1000000.0)+" Mbps"
        else->decimal(rate/1000.0)+" kbps"
    }
    fun time(ms:Long):String {
        if(ms<0)return UNKNOWN
        val seconds=ms/1000
        return String.format(Locale.ROOT,"%02d:%02d:%02d",seconds/3600,seconds/60%60,seconds%60)
    }
    fun codec(mime:String?)=when(mime){
        "video/avc"->"H.264 / AVC"
        "video/hevc"->"H.265 / HEVC"
        "video/av01"->"AV1"
        "video/x-vnd.on2.vp9"->"VP9"
        "video/x-vnd.on2.vp8"->"VP8"
        "video/dolby-vision"->"Dolby Vision"
        "video/mp4v-es"->"MPEG-4 Visual"
        "video/mpeg2"->"MPEG-2"
        "audio/mp4a-latm"->"AAC"
        "audio/mpeg"->"MP3"
        "audio/ac3"->"AC-3"
        "audio/eac3"->"E-AC-3"
        "audio/eac3-joc"->"E-AC-3 JOC"
        "audio/opus"->"Opus"
        "audio/vorbis"->"Vorbis"
        "audio/flac"->"FLAC"
        "audio/raw"->"PCM"
        else->UNKNOWN
    }
    fun codecId(mime:String?)=when(mime){
        "video/avc"->"avc"
        "video/hevc"->"hevc"
        "video/av01"->"av1"
        "video/x-vnd.on2.vp9"->"vp9"
        "video/x-vnd.on2.vp8"->"vp8"
        "video/dolby-vision"->"dolby_vision"
        "audio/mp4a-latm"->"aac"
        "audio/mpeg"->"mp3"
        "audio/ac3"->"ac3"
        "audio/eac3","audio/eac3-joc"->"eac3"
        "audio/opus"->"opus"
        "audio/vorbis"->"vorbis"
        "audio/flac"->"flac"
        "audio/raw"->"pcm"
        else->"unknown"
    }
}
