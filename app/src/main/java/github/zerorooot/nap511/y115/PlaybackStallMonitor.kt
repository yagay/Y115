package github.zerorooot.nap511.y115

/** Monotonic-time watchdog. Never treats pause, suppression or episode transition as a stall. */
internal class PlaybackStallMonitor {
    enum class Mode{IDLE,BUFFERING,PLAYING}
    enum class Fault{BUFFER_TIMEOUT,POSITION_STALLED,FRAMES_STALLED}
    private var mode=Mode.IDLE
    private var lastPosition=0L
    private var lastFrames:Int?=null
    private var positionSince=0L
    private var framesSince=0L
    private var modeSince=0L
    private var notified=false
    fun reset(){mode=Mode.IDLE;lastFrames=null;notified=false}
    fun sample(now:Long,current:Mode,position:Long,frames:Int?):Fault?{
        if(current==Mode.IDLE){reset();return null}
        if(current!=mode||position<lastPosition||position-lastPosition>5000L||
            (frames!=null&&lastFrames!=null&&frames<lastFrames!!)){
            mode=current;modeSince=now;positionSince=now;framesSince=now
            lastPosition=position;lastFrames=frames;notified=false
            return null
        }
        if(position!=lastPosition){positionSince=now;lastPosition=position}
        if(frames!=lastFrames||frames==null){framesSince=now;lastFrames=frames}
        val fault=when{
            current==Mode.BUFFERING&&now-modeSince>=25000->Fault.BUFFER_TIMEOUT
            current==Mode.PLAYING&&now-positionSince>=12000->Fault.POSITION_STALLED
            current==Mode.PLAYING&&frames!=null&&now-framesSince>=12000->Fault.FRAMES_STALLED
            else->null
        }
        if(fault==null){notified=false;return null}
        if(notified)return null
        notified=true
        return fault
    }
}
