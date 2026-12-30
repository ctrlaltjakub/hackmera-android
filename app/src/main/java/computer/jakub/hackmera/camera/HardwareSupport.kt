package computer.jakub.hackmera.camera

/** This is a hardware match, not a write permit. Each operation still needs
 * a fresh check on the running camera, the right build and user consent. */
enum class HardwareMatch { UNKNOWN, SUPPORTED, UNSUPPORTED }

object HardwareSupport {
    const val SENSOR = 0x140a
    const val PANEL = 0x9109
    const val PROFILE = "SP140A sensor and 0x9109 display"

    fun observed(sensor:Int?, display:Int?):HardwareMatch {
        fun present(id:Int?) = id!=null && id in 1..0xfffe
        return when {
            present(sensor) && sensor!=SENSOR || present(display) && display!=PANEL ->
                HardwareMatch.UNSUPPORTED
            sensor==SENSOR && display==PANEL -> HardwareMatch.SUPPORTED
            else -> HardwareMatch.UNKNOWN
        }
    }

    /** The live USB report has a sensor but no screen. Only a matching
     * second message in this session may supply its display reading. */
    fun live(report:CameraReport?, port:UpdatePort?):HardwareMatch {
        if(report==null || !report.responding) return HardwareMatch.UNKNOWN
        return observed(report.sensor,port?.takeIf { it.matches(report) }?.hardware?.panel)
    }
}

internal val Hardware.supportedComponents:Boolean
    get() = HardwareSupport.observed(sensor,panel)==HardwareMatch.SUPPORTED
