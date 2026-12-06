package github.zerorooot.nap511.data.model

/** Native directory video icon (vdi); app directory def/def2 are optional alternatives.
 * Never infer resolution from filename, playback selection or file size.
 */
object OfficialVideoDefinition {
    fun label(vararg values:String?):String = values.firstNotNullOfOrNull{raw->
        when(raw?.trim()?.lowercase()){
            "1","video-sd","sd","标清"->"标清"
            "2","video-hd","hd","高清"->"高清"
            "3","video-fhd","fhd","超清"->"超清"
            "4","video-1080p","1080p","1080"->"1080P"
            "5","video-4k","4k","2160p","2160"->"4K"
            "100","video-origin","origin","原画"->"原画"
            "360p","360"->"360P"
            "480p","480"->"480P"
            "720p","720"->"720P"
            else->null
        }
    }.orEmpty()
}
val FileBean.officialVideoLabel:String
    get()=if(isVideo==1)OfficialVideoDefinition.label(videoIconDefinition,videoDefinition,videoDefinition2) else ""
