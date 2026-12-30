package computer.jakub.hackmera.film

// The order is part of the HMF1/HMF2 simulation format.
data class Dial(val key: String, val label: String, val min: Int, val max: Int) {
    val initial get() = if (key == "size") 1 else 0
}

val dials = listOf(
    Dial("brightness", "Brightness", -64, 64),
    Dial("contrast", "Contrast", -80, 80),
    Dial("shadows", "Shadows", -64, 64),
    Dial("highlights", "Highlights", -64, 64),
    Dial("fade", "Fade", 0, 76),
    Dial("saturation", "Saturation", -100, 100),
    Dial("warmth", "Warmth", -40, 40),
    Dial("tint", "Tint", -40, 40),
    Dial("cool", "Cool shadows", -48, 48),
    Dial("amber", "Warm highlights", -48, 48),
    Dial("grain", "Grain strength", 0, 48),
    Dial("size", "Grain size", 1, 4),
    Dial("vignette", "Vignette", 0, 90),
    Dial("red", "Red", -40, 40),
    Dial("green", "Green", -40, 40),
    Dial("blue", "Blue", -40, 40),
    Dial("exposure", "Exposure", -9, 9),
    Dial("black", "Black point", -64, 64),
    Dial("white", "White point", -64, 64),
    Dial("mid", "Midtones", -64, 64),
    Dial("toe", "Shadow curve", -64, 64),
    Dial("shoulder", "Highlight roll-off", -64, 64),
    Dial("vibrance", "Vibrance", -100, 100),
    Dial("sharp", "Softness / sharpening", -48, 64),
    Dial("clarity", "Clarity", -64, 64),
    Dial("denoise", "Noise reduction", 0, 64),
    Dial("shadowHue", "Shadow hue", 0, 23),
    Dial("shadowTone", "Shadow intensity", 0, 64),
    Dial("lightHue", "Highlight hue", 0, 23),
    Dial("lightTone", "Highlight intensity", 0, 64),
    Dial("balance", "Balance", -100, 100),
    Dial("texture", "Texture", -64, 64),
    Dial("redHue", "Red hue", -30, 30),
    Dial("redSat", "Red saturation", -100, 100),
    Dial("redLum", "Red luminance", -64, 64),
    Dial("orangeHue", "Orange hue", -30, 30),
    Dial("orangeSat", "Orange saturation", -100, 100),
    Dial("orangeLum", "Orange luminance", -64, 64),
    Dial("yellowHue", "Yellow hue", -30, 30),
    Dial("yellowSat", "Yellow saturation", -100, 100),
    Dial("yellowLum", "Yellow luminance", -64, 64),
    Dial("greenHue", "Green hue", -30, 30),
    Dial("greenSat", "Green saturation", -100, 100),
    Dial("greenLum", "Green luminance", -64, 64),
    Dial("aquaHue", "Aqua hue", -30, 30),
    Dial("aquaSat", "Aqua saturation", -100, 100),
    Dial("aquaLum", "Aqua luminance", -64, 64),
    Dial("blueHue", "Blue hue", -30, 30),
    Dial("blueSat", "Blue saturation", -100, 100),
    Dial("blueLum", "Blue luminance", -64, 64),
    Dial("purpleHue", "Purple hue", -30, 30),
    Dial("purpleSat", "Purple saturation", -100, 100),
    Dial("purpleLum", "Purple luminance", -64, 64),
    Dial("magentaHue", "Magenta hue", -30, 30),
    Dial("magentaSat", "Magenta saturation", -100, 100),
    Dial("magentaLum", "Magenta luminance", -64, 64),
)

val originals = listOf(
    "Normal", "Warm", "Cool", "Monochrome", "Film strip", "Retro desktop", "Stickers", "1987", "Pixel red", "Pixel blue", "Pixel yellow", "Pixel grey"
)
