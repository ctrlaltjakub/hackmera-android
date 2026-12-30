package computer.jakub.hackmera.camera

/** A Video shutter toggles recording. Losing the response tells us nothing
 * about whether the camera started or stopped. Keep only the warning state
 * when the USB worker stops, never a frame or a command to replay. */
internal enum class RemoteVideo {
    NONE, IDLE, POSSIBLE;

    fun queued(key:RemoteKey)=if(this==IDLE && key==RemoteKey.SHUTTER) POSSIBLE else this

    fun observed(screen:RemoteScreen,waiting:Boolean)=when {
        screen.mode==5 -> POSSIBLE
        screen.mode!=4 -> NONE
        this==POSSIBLE && (waiting || screen.result==1 || screen.locked) -> POSSIBLE
        else -> IDLE
    }
}
