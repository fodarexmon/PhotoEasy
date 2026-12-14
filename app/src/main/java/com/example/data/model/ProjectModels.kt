package com.example.data.model

import android.graphics.Bitmap
import android.graphics.PointF
import androidx.annotation.FontRes
import com.example.R

enum class ProFilterType(val displayNameResId: Int) {
    GAUSSIAN_BLUR(R.string.effect_gaussian_blur),
    SURFACE_BLUR(R.string.effect_surface_blur),
    OIL_PAINT(R.string.effect_oil_paint),
    SHARPEN(R.string.effect_sharpen),
    NOISE_REDUCTION(R.string.effect_noise_reduction),
    MOTION_BLUR(R.string.effect_motion_blur),
    RADIAL_BLUR(R.string.effect_radial_blur),
    LENS_BLUR(R.string.effect_lens_blur),
    TILT_SHIFT(R.string.effect_tilt_shift),
    HIGH_PASS(R.string.effect_high_pass),
    LENS_CORRECTION(R.string.effect_lens_correction);

    val resId: Int get() = displayNameResId
}

enum class BlendModeType(val displayName: String, val resId: Int, val minApiLevel: Int = 24) {
    NORMAL("Normal", R.string.blend_normal, 24),
    MULTIPLY("Multiply", R.string.blend_multiply, 24),
    SCREEN("Screen", R.string.blend_screen, 24),
    OVERLAY("Overlay", R.string.blend_overlay, 24),
    DARKEN("Darken", R.string.blend_darken, 24),
    LIGHTEN("Lighten", R.string.blend_lighten, 24),
    SOFT_LIGHT("Soft Light", R.string.blend_soft_light, 29),
    HARD_LIGHT("Hard Light", R.string.blend_hard_light, 29),
    DIFFERENCE("Difference", R.string.blend_difference, 29),
    ADD("Add", R.string.blend_add, 24),
    COLOR_DODGE("Color Dodge", R.string.blend_color_dodge, 29),
    COLOR_BURN("Color Burn", R.string.blend_color_burn, 29),
    EXCLUSION("Exclusion", R.string.blend_exclusion, 29),
    HUE("Hue", R.string.blend_hue, 29),
    SATURATION("Saturation", R.string.blend_saturation, 29),
    COLOR("Color", R.string.blend_color, 29),
    LUMINOSITY("Luminosity", R.string.blend_luminosity, 29),
    /** base + 2 * layer - 1; computed by PhotoEasy itself (used by frequency separation). */
    LINEAR_LIGHT("Linear Light", R.string.blend_linear_light, 24),
    // Computed by PhotoEasy itself (engine/BlendMath), so available on every Android version.
    DISSOLVE("Dissolve", R.string.blend_dissolve, 24),
    DARKER_COLOR("Darker Color", R.string.blend_darker_color, 24),
    LIGHTER_COLOR("Lighter Color", R.string.blend_lighter_color, 24),
    LINEAR_BURN("Linear Burn", R.string.blend_linear_burn, 24),
    VIVID_LIGHT("Vivid Light", R.string.blend_vivid_light, 24),
    PIN_LIGHT("Pin Light", R.string.blend_pin_light, 24),
    HARD_MIX("Hard Mix", R.string.blend_hard_mix, 24),
    SUBTRACT("Subtract", R.string.blend_subtract, 24),
    DIVIDE("Divide", R.string.blend_divide, 24),
    /** Groups only: the members blend straight into what is under the group. */
    PASS_THROUGH("Pass Through", R.string.blend_pass_through, 24);

    companion object {
        /** Photoshop's order, in sections (null = divider). Every mode works on every API level. */
        val ORDERED: List<BlendModeType?> = listOf(
            NORMAL, DISSOLVE, null,
            DARKEN, MULTIPLY, COLOR_BURN, LINEAR_BURN, DARKER_COLOR, null,
            LIGHTEN, SCREEN, COLOR_DODGE, ADD, LIGHTER_COLOR, null,
            OVERLAY, SOFT_LIGHT, HARD_LIGHT, VIVID_LIGHT, LINEAR_LIGHT, PIN_LIGHT, HARD_MIX, null,
            DIFFERENCE, EXCLUSION, SUBTRACT, DIVIDE, null,
            HUE, SATURATION, COLOR, LUMINOSITY
        )

        /** Modes offered for a layer ([group]: also Pass Through), Photoshop's order. */
        fun getAvailableModes(group: Boolean = false): List<BlendModeType> =
            (if (group) listOf(PASS_THROUGH) else emptyList()) + ORDERED.filterNotNull()
    }
}

enum class FilterType(val displayName: String, val resId: Int) {
    NONE("Original", R.string.filter_none),
    VINTAGE("Vintage", R.string.filter_vintage),
    SEPIA("Sepia", R.string.filter_sepia),
    GRAYSCALE("B&W", R.string.filter_grayscale),
    CYBERPUNK("Cyberpunk", R.string.filter_cyberpunk),
    CINEMATIC("Cinematic", R.string.filter_cinematic),
    HDR("HDR Look", R.string.filter_hdr),
    WARM("Warm Sunset", R.string.filter_warm),
    COOL("Cool Breeze", R.string.filter_cool),
    GLOW("Soft Glow", R.string.filter_glow),
    PIXELATE("Pixelate", R.string.filter_pixelate),
    EDGES("Edge Detect", R.string.filter_edges),
    GLITCH("Glitch", R.string.filter_glitch),
    ORANGE_TEAL("Orange & Teal", R.string.filter_orange_teal),
    MOODY_DARK("Moody Dark", R.string.filter_moody_dark),
    VAPORWAVE("Vaporwave", R.string.filter_vaporwave),
    FILM_NOIR("Film Noir", R.string.filter_film_noir),
    KODACHROME("Kodachrome", R.string.filter_kodachrome),
    PASTEL_DREAM("Pastel Dream", R.string.filter_pastel_dream),
    DUOTONE_VIOLET("Duotone", R.string.filter_duotone_violet),
    EMERALD_MINT("Emerald", R.string.filter_emerald_mint),
    GOLDEN_HOUR("Golden Hour", R.string.filter_golden_hour),
    SOLARIZE("Solarize", R.string.filter_solarize),
    BLEACH_BYPASS("Bleach Bypass", R.string.filter_bleach_bypass),
    CROSS_PROCESS("Cross Process", R.string.filter_cross_process),
    PORTRA_FILM("Portra Film", R.string.filter_portra_film),
    FUJI_FILM("Fuji Film", R.string.filter_fuji_film),
    TRI_X_BW("Tri-X B&W", R.string.filter_tri_x_bw),
    FADED_MATTE("Faded Matte", R.string.filter_faded_matte),
    LIGHT_LEAK("Light Leak", R.string.filter_light_leak),
    BRIGHT_AIRY("Bright & Airy", R.string.filter_bright_airy),
    CLEAN_PORTRAIT("Clean Portrait", R.string.filter_clean_portrait),
    MOODY_FOREST("Moody Forest", R.string.filter_moody_forest),
    VELVIA("Velvia", R.string.filter_velvia),
    DESERT_EARTH("Desert Earth", R.string.filter_desert_earth),
    SUNSET_BOOST("Sunset Boost", R.string.filter_sunset_boost),
    KODAK_GOLD("Kodak Gold", R.string.filter_kodak_gold),
    CLASSIC_CHROME("Classic Chrome", R.string.filter_classic_chrome),
    CINESTILL_800T("CineStill 800T", R.string.filter_cinestill_800t),
    EKTAR("Ektar", R.string.filter_ektar),
    URBAN_STREET("Urban Street", R.string.filter_urban_street),
    NEON_NIGHT("Neon Night", R.string.filter_neon_night),
    BW_RED_FILTER("B&W Red Filter", R.string.filter_bw_red),
    INFRARED("Infrared", R.string.filter_infrared),
    FOOD("Food", R.string.filter_food),
    OIL_PAINTING("Oil Painting", R.string.filter_oil_painting),
    CHARCOAL("Charcoal Drawing", R.string.filter_charcoal)
}

/**
 * What an adjustment layer does, as in Photoshop's Layer > New Adjustment Layer menu. The first
 * group edits the layer's [ColorAdjustments] (shown with only the matching controls); the rest use
 * [AdjustmentLayerParams]. GENERAL is the older all-in-one adjustment layer.
 */
enum class AdjustmentKind(val labelRes: Int) {
    GENERAL(R.string.adjk_general),
    BRIGHTNESS_CONTRAST(R.string.adjk_brightness_contrast),
    LEVELS(R.string.adjk_levels),
    CURVES(R.string.adjk_curves),
    EXPOSURE(R.string.adjk_exposure),
    VIBRANCE(R.string.adjk_vibrance),
    HUE_SATURATION(R.string.adjk_hue_saturation),
    COLOR_BALANCE(R.string.adjk_color_balance),
    BLACK_WHITE(R.string.adjk_black_white),
    PHOTO_FILTER(R.string.adjk_photo_filter),
    GRADIENT_MAP(R.string.adjk_gradient_map),
    INVERT(R.string.adjk_invert),
    POSTERIZE(R.string.adjk_posterize),
    THRESHOLD(R.string.adjk_threshold);

    companion object {
        /** Kinds offered when adding a layer (GENERAL stays for older projects only). */
        val addable: List<AdjustmentKind> get() = values().filter { it != GENERAL }
    }
}

/** Settings of the adjustment kinds that are not plain [ColorAdjustments]. Immutable. */
/** One Smart Filter: a Pro effect with its settings, shown or hidden, with its own opacity and blend mode. */
data class SmartFilter(
    val id: String = java.util.UUID.randomUUID().toString(),
    val effect: ProFilterType,
    val params: com.example.engine.ProEffectParams,
    val enabled: Boolean = true,
    val opacity: Float = 1f,
    val blendMode: BlendModeType = BlendModeType.NORMAL
)

/** Levels of one colour channel: input black / gamma / white and output black / white (0..255). */
data class LevelsChannel(
    val inBlack: Float = 0f,
    val inWhite: Float = 255f,
    val gamma: Float = 1f,
    val outBlack: Float = 0f,
    val outWhite: Float = 255f
) {
    fun isIdentity(): Boolean = inBlack <= 0f && inWhite >= 255f && gamma == 1f && outBlack <= 0f && outWhite >= 255f
}

data class AdjustmentLayerParams(
    // Levels (0..255 input / output, gamma 0.1..9.99)
    val levelsInBlack: Float = 0f,
    val levelsInWhite: Float = 255f,
    val levelsGamma: Float = 1f,
    val levelsOutBlack: Float = 0f,
    val levelsOutWhite: Float = 255f,
    // Exposure (stops), offset (-0.5..0.5), gamma correction (0.1..9.99)
    val exposureEv: Float = 0f,
    val exposureOffset: Float = 0f,
    val exposureGamma: Float = 1f,
    // Color balance: cyan-red, magenta-green, yellow-blue per tonal range, -100..100
    val balanceShadows: FloatArray = floatArrayOf(0f, 0f, 0f),
    val balanceMidtones: FloatArray = floatArrayOf(0f, 0f, 0f),
    val balanceHighlights: FloatArray = floatArrayOf(0f, 0f, 0f),
    val balancePreserveLuminosity: Boolean = true,
    // Black & White: reds, yellows, greens, cyans, blues, magentas (-200..300 %), optional tint
    val bwWeights: FloatArray = floatArrayOf(40f, 60f, 40f, 60f, 20f, 80f),
    val bwTint: Boolean = false,
    val bwTintHue: Float = 35f,
    val bwTintSaturation: Float = 25f,
    // Photo filter
    val photoFilterColor: Int = 0xFFEC8A00.toInt(),
    val photoFilterDensity: Float = 25f,
    val photoFilterPreserveLuminosity: Boolean = true,
    // Gradient map (shadows -> highlights)
    val gradientStart: Int = 0xFF000000.toInt(),
    val gradientEnd: Int = 0xFFFFFFFF.toInt(),
    val gradientReverse: Boolean = false,
    // Posterize levels 2..255, threshold level 1..255
    val posterizeLevels: Int = 4,
    val thresholdLevel: Int = 128,
    // Levels per channel (applied before the RGB levels above, as in Photoshop).
    val levelsRed: LevelsChannel = LevelsChannel(),
    val levelsGreen: LevelsChannel = LevelsChannel(),
    val levelsBlue: LevelsChannel = LevelsChannel(),
    // Hue/Saturation "Colorize": one hue (0..360), saturation 0..100, lightness -100..100.
    val colorize: Boolean = false,
    val colorizeHue: Float = 0f,
    val colorizeSaturation: Float = 25f,
    val colorizeLightness: Float = 0f
) {
    // FloatArray fields: compare by content (used to skip redundant renders and undo steps).
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AdjustmentLayerParams) return false
        return levelsInBlack == other.levelsInBlack && levelsInWhite == other.levelsInWhite && levelsGamma == other.levelsGamma &&
            levelsOutBlack == other.levelsOutBlack && levelsOutWhite == other.levelsOutWhite &&
            exposureEv == other.exposureEv && exposureOffset == other.exposureOffset && exposureGamma == other.exposureGamma &&
            balanceShadows.contentEquals(other.balanceShadows) && balanceMidtones.contentEquals(other.balanceMidtones) &&
            balanceHighlights.contentEquals(other.balanceHighlights) && balancePreserveLuminosity == other.balancePreserveLuminosity &&
            bwWeights.contentEquals(other.bwWeights) && bwTint == other.bwTint && bwTintHue == other.bwTintHue &&
            bwTintSaturation == other.bwTintSaturation && photoFilterColor == other.photoFilterColor &&
            photoFilterDensity == other.photoFilterDensity && photoFilterPreserveLuminosity == other.photoFilterPreserveLuminosity &&
            gradientStart == other.gradientStart && gradientEnd == other.gradientEnd && gradientReverse == other.gradientReverse &&
            posterizeLevels == other.posterizeLevels && thresholdLevel == other.thresholdLevel &&
            levelsRed == other.levelsRed && levelsGreen == other.levelsGreen && levelsBlue == other.levelsBlue &&
            colorize == other.colorize && colorizeHue == other.colorizeHue &&
            colorizeSaturation == other.colorizeSaturation && colorizeLightness == other.colorizeLightness
    }

    override fun hashCode(): Int =
        listOf(levelsInBlack, levelsInWhite, levelsGamma, exposureEv, photoFilterColor, posterizeLevels, thresholdLevel).hashCode() * 31 +
            balanceMidtones.contentHashCode() + bwWeights.contentHashCode()
}

/**
 * A layer's pixels before its first pixel edit (retouch, Liquify, effects…) in this session, shown by Before/After.
 * Used only while the layer keeps the same content size (else the "before" would not line up).
 */
class LayerBefore(val bitmap: Bitmap, val contentWidth: Float, val contentHeight: Float)

/**
 * Blend If: the layer shows only where its own pixels ([thisLow]..[thisHigh]) and the pixels
 * under it ([underLow]..[underHigh]) are in range, measured on [channel] (0 = grey / luminosity,
 * 1 = red, 2 = green, 3 = blue), 0..255. Each end is a pair: equal values give a hard edge, a
 * split pair (Alt-drag in Photoshop) fades between its two values.
 */
data class BlendIf(
    val channel: Int = 0,
    val thisLow0: Float = 0f, val thisLow1: Float = 0f, val thisHigh0: Float = 255f, val thisHigh1: Float = 255f,
    val underLow0: Float = 0f, val underLow1: Float = 0f, val underHigh0: Float = 255f, val underHigh1: Float = 255f,
    /**
     * Every channel's own ranges (grey, R, G, B), all applied together as in Photoshop. Null in
     * old projects: then only [channel] has the ranges above. When set, the flat values above
     * mirror the range of [channel] (the one being edited).
     */
    val ranges: List<BlendIfRange>? = null
) {
    val thisIsDefault: Boolean get() = thisLow1 <= 0f && thisHigh0 >= 255f
    val underIsDefault: Boolean get() = underLow1 <= 0f && underHigh0 >= 255f

    private fun flat() = BlendIfRange(thisLow0, thisLow1, thisHigh0, thisHigh1, underLow0, underLow1, underHigh0, underHigh1)

    /** The ranges of channel [c] (0 = grey, 1..3 = R, G, B). */
    fun rangeFor(c: Int): BlendIfRange =
        ranges?.getOrNull(c) ?: if (c == channel) flat() else BlendIfRange()

    /** All four channels' ranges. */
    fun all(): List<BlendIfRange> = List(4) { rangeFor(it) }

    /** Channel [c]'s ranges set to [r]; [c] becomes the edited channel. */
    fun withRange(c: Int, r: BlendIfRange): BlendIf {
        val list = all().toMutableList().also { it[c] = r }
        return BlendIf(c, r.thisLow0, r.thisLow1, r.thisHigh0, r.thisHigh1, r.underLow0, r.underLow1, r.underHigh0, r.underHigh1, list)
    }

    /** The same ranges with [c] chosen for editing. */
    fun editing(c: Int): BlendIf = withRange(c, rangeFor(c))

    /** True when it hides nothing. */
    fun isIdentity(): Boolean = all().all { it.isIdentity() }

    /** True when some channel's "underlying" range is set (the image below is needed). */
    fun needsUnder(): Boolean = all().any { !it.underIsDefault }
}

/** One channel's Blend If ranges (see [BlendIf]). */
data class BlendIfRange(
    val thisLow0: Float = 0f, val thisLow1: Float = 0f, val thisHigh0: Float = 255f, val thisHigh1: Float = 255f,
    val underLow0: Float = 0f, val underLow1: Float = 0f, val underHigh0: Float = 255f, val underHigh1: Float = 255f
) {
    val thisIsDefault: Boolean get() = thisLow1 <= 0f && thisHigh0 >= 255f
    val underIsDefault: Boolean get() = underLow1 <= 0f && underHigh0 >= 255f
    fun isIdentity(): Boolean = thisIsDefault && underIsDefault
}

/**
 * Layer Style (Photoshop's fx): Drop Shadow, Outer Glow, Inner Glow and Stroke, drawn from the
 * layer's shape (its pixels' transparency, after its mask). Sizes and distances are in
 * document pixels; spread / choke are 0..1; angles in degrees (the light's direction).
 */
data class LayerStyle(
    val shadowOn: Boolean = false,
    val shadowColor: Int = 0xFF000000.toInt(),
    val shadowOpacity: Float = 0.75f,
    val shadowAngle: Float = 120f,
    val shadowDistance: Float = 12f,
    val shadowSpread: Float = 0f,
    val shadowSize: Float = 16f,
    val glowOn: Boolean = false,
    val glowColor: Int = 0xFFFFFFBE.toInt(),
    val glowOpacity: Float = 0.75f,
    val glowSpread: Float = 0f,
    val glowSize: Float = 20f,
    val innerGlowOn: Boolean = false,
    val innerGlowColor: Int = 0xFFFFFFBE.toInt(),
    val innerGlowOpacity: Float = 0.75f,
    val innerGlowChoke: Float = 0f,
    val innerGlowSize: Float = 16f,
    /** Glow from the centre instead of the edges. */
    val innerGlowCenter: Boolean = false,
    val strokeOn: Boolean = false,
    val strokeColor: Int = 0xFF000000.toInt(),
    val strokeOpacity: Float = 1f,
    val strokeSize: Float = 4f,
    /** [StrokePosition]. */
    val strokePosition: Int = 0
) {
    fun isEmpty(): Boolean = !shadowOn && !glowOn && !innerGlowOn && !strokeOn
}

object StrokePosition { const val OUTSIDE = 0; const val INSIDE = 1; const val CENTER = 2 }

/** Knockout (Advanced Blending): what the layer punches through to. */
object Knockout { const val NONE = 0; const val SHALLOW = 1; const val DEEP = 2 }

enum class LayerType {
    IMAGE,
    TEXT,
    COLOR_FILL,
    ADJUSTMENT,
    /**
     * A layer group (Photoshop's folder): its members are the layers whose [Layer.parentId] is
     * its id, kept directly below it in the list. Drawn as one unit with its own opacity, blend
     * mode, mask and visibility.
     */
    GROUP,
    /** A vector shape ([ShapeConfig]): drawn from its outline at any size, never pixelated. */
    SHAPE
}

/** Kinds of vector shapes; [PATH] is a free outline drawn with the Pen. */
enum class ShapeKind { RECTANGLE, ROUNDED_RECT, ELLIPSE, POLYGON, STAR, LINE, ARROW, HEART, PATH }

/** A Pen anchor with its Bézier handles (incoming and outgoing), in the shape's box units. */
data class PathNode(
    val x: Float, val y: Float,
    val inX: Float = x, val inY: Float = y,
    val outX: Float = x, val outY: Float = y
)

/**
 * A vector shape inside a [width]×[height] box (document pixels, before the layer's own scale
 * and rotation). Lines and arrows run from the box's top-left to bottom-right corner, or from
 * bottom-left to top-right when [lineFlip].
 */
data class ShapeConfig(
    val kind: ShapeKind = ShapeKind.RECTANGLE,
    val width: Float = 300f,
    val height: Float = 200f,
    val fillEnabled: Boolean = true,
    val fillColor: Int = 0xFF6366F1.toInt(),
    val strokeEnabled: Boolean = false,
    val strokeColor: Int = 0xFFFFFFFF.toInt(),
    /** Document pixels. */
    val strokeWidth: Float = 8f,
    /** Rounded rectangle: corner radius as a fraction (0..1) of half the shorter side. */
    val cornerRadius: Float = 0.25f,
    /** Polygon sides / star points. */
    val sides: Int = 5,
    /** Star: inner radius as a fraction of the outer one. */
    val innerRatio: Float = 0.45f,
    val lineFlip: Boolean = false,
    val nodes: List<PathNode> = emptyList(),
    val closed: Boolean = true
)

/** Direction of a layer-mask gradient (revealed -> hidden). */
enum class MaskGradient { TOP_TO_BOTTOM, BOTTOM_TO_TOP, LEFT_TO_RIGHT, RIGHT_TO_LEFT, RADIAL }

enum class SelectionToolType {
    QUICK_SELECTION,
    QUICK_BRUSH,
    RECTANGLE,
    ELLIPSE,
    LASSO,
    POLYGON,
    MAGIC_WAND,
    /** Drags the selection outline itself (no image pixels move). */
    MOVE_SELECTION
}

enum class SelectionMode {
    ADD,
    SUBTRACT,
    INTERSECT,
    REPLACE
}

enum class TextAlignment {
    LEFT,
    CENTER,
    RIGHT
}

data class FontItem(
    val name: String,
    val displayNameResId: Int,
    @FontRes val fontResId: Int?
)

val AvailableFonts = listOf(
    FontItem("Cairo", R.string.font_cairo, R.font.cairo),
    FontItem("Tajawal", R.string.font_tajawal, R.font.tajawal),
    FontItem("Amiri", R.string.font_amiri, R.font.amiri),
    FontItem("Montserrat", R.string.font_montserrat, R.font.montserrat),
    FontItem("Default", R.string.font_default, null)
)

/**
 * One colour replacement: pixels close to [sourceColor] take the hue and colourfulness of
 * [targetColor] while keeping their own shading. [tolerance] 1..100 (how different a colour may
 * be and still match), [softness] 0..100 (width of the soft edge), [saturation] / [lightness]
 * -100..100 fine-tune the result.
 */
data class ColorReplacement(
    val sourceColor: Int = 0xFFFF1744.toInt(),
    val targetColor: Int = 0xFF2979FF.toInt(),
    val tolerance: Float = 35f,
    val softness: Float = 50f,
    val saturation: Float = 0f,
    val lightness: Float = 0f,
    val enabled: Boolean = true
)

/** Hue (degrees), saturation and lightness (-100..100) shift of one HSL colour range. */
data class HslBand(
    val hue: Float = 0f,
    val saturation: Float = 0f,
    val lightness: Float = 0f,
    /** Range width multiplier (0.5 = narrower, 2 = wider); 1 = neighbouring ranges meet smoothly. */
    val width: Float = 1f
) {
    fun isIdentity(): Boolean = hue == 0f && saturation == 0f && lightness == 0f
}

/**
 * The eight HSL colour ranges (Lightroom layout) with their centre hues. "CYANS" keeps its old id
 * for saved projects and is shown as Aqua.
 */
object HslRanges {
    val keys = arrayOf("REDS", "ORANGES", "YELLOWS", "GREENS", "CYANS", "BLUES", "PURPLES", "MAGENTAS")
    val centers = floatArrayOf(0f, 30f, 60f, 120f, 180f, 240f, 270f, 300f)

    private fun circDist(a: Float, b: Float): Float {
        val d = kotlin.math.abs(a - b) % 360f
        return if (d > 180f) 360f - d else d
    }

    /**
     * Weight of every range for a colour of [hue] (degrees). With width 1 the weights of the two
     * neighbouring ranges add up to 1, so edits blend smoothly across the colour wheel.
     */
    fun weights(hue: Float, widths: FloatArray? = null): FloatArray {
        val n = keys.size
        val out = FloatArray(n)
        for (k in 0 until n) {
            val c = centers[k]
            val prev = centers[(k - 1 + n) % n]
            val next = centers[(k + 1) % n]
            val gapLeft = circDist(c, prev)
            val gapRight = circDist(next, c)
            val signed = ((hue - c + 540f) % 360f) - 180f
            val wMul = widths?.get(k) ?: 1f
            val w = if (signed < 0f) 1f - (-signed) / (gapLeft * wMul) else 1f - signed / (gapRight * wMul)
            out[k] = w.coerceIn(0f, 1f)
        }
        return out
    }
}

data class ColorAdjustments(
    val brightness: Float = 0f,    // -100 to 100
    val contrast: Float = 0f,      // -100 to 100
    val saturation: Float = 0f,    // -100 to 100
    val temperature: Float = 0f,   // -100 to 100
    val tint: Float = 0f,          // -100 to 100
    val exposure: Float = 0f,      // -100 to 100
    val highlights: Float = 0f,    // -100 to 100
    val shadows: Float = 0f,       // -100 to 100
    val sharpness: Float = 0f,     // 0 to 100
    val vignette: Float = 0f,      // -100 (lighten edges) to 100 (darken edges)
    val whites: Float = 0f,        // -100 to 100 (white point)
    val blacks: Float = 0f,        // -100 to 100 (black point)
    val vibrance: Float = 0f,      // -100 to 100 (saturation that protects skin and saturated colours)
    val clarity: Float = 0f,       // -100 to 100 (local mid-tone contrast)
    val dehaze: Float = 0f,        // -100 to 100
    /** Noise reduction 0..100 (luminance, edge preserving, and colour noise). */
    val noiseReduction: Float = 0f,
    /** Film grain (Camera Raw): amount 0..100, size 0..100, roughness 0..100. */
    val grainAmount: Float = 0f,
    val grainSize: Float = 25f,
    val grainRoughness: Float = 50f,
    /**
     * Color Grading (Camera Raw / Lightroom): a hue (0..360) and saturation (0..100) for the
     * shadows, midtones and highlights; balance (-100..100) moves the split towards shadows or
     * highlights, blending (0..100) widens the overlap.
     */
    val gradeShadowHue: Float = 220f, val gradeShadowSat: Float = 0f,
    val gradeMidHue: Float = 30f, val gradeMidSat: Float = 0f,
    val gradeHighHue: Float = 45f, val gradeHighSat: Float = 0f,
    val gradeBalance: Float = 0f, val gradeBlending: Float = 50f,
    // Curves (control points in [0..255] range)
    val curvesRgb: List<PointF> = listOf(PointF(0f, 0f), PointF(255f, 255f)),
    val curvesRed: List<PointF> = listOf(PointF(0f, 0f), PointF(255f, 255f)),
    val curvesGreen: List<PointF> = listOf(PointF(0f, 0f), PointF(255f, 255f)),
    val curvesBlue: List<PointF> = listOf(PointF(0f, 0f), PointF(255f, 255f)),
    // Hue / Saturation / Lightness (HSL)
    val hueShift: Float = 0f,       // -180 to 180
    val hslSaturation: Float = 0f,  // -100 to 100
    val hslLightness: Float = 0f,   // -100 to 100
    val hslColorRange: String = "ALL", // ALL, REDS, YELLOWS, GREENS, CYANS, BLUES, MAGENTAS (range shown in the panel)
    /** Independent HSL shift per colour range (keys as [hslColorRange]). [hueShift]/[hslSaturation]/
     *  [hslLightness] are the older single-range values, migrated into this map when edited. */
    val hslBands: Map<String, HslBand> = emptyMap(),
    // Color Replacement
    val replaceColorEnabled: Boolean = false,
    val replaceSourceColorHex: Int = 0xFFFF0000.toInt(),
    val replaceTolerance: Float = 35f, // 1 to 100
    val replaceTargetHue: Float = 120f, // 0 to 360
    val replaceTargetSaturation: Float = 0f, // -100 to 100
    val replaceTargetLightness: Float = 0f, // -100 to 100
    /** Up to three colour replacements (supersedes the single legacy replace* fields above). */
    val colorReplacements: List<ColorReplacement> = emptyList(),
    /** Transient (not saved): render the replacement match as a black / white mask. */
    val replacePreviewMask: Boolean = false,
    /** Colorize: the whole image in one hue (keeps its light and shade). */
    val colorizeEnabled: Boolean = false,
    val colorizeHue: Float = 30f,          // 0..360
    val colorizeSaturation: Float = 35f,   // 0..100
    val colorizeLightness: Float = 0f      // -100..100
) {
    fun hasCurves(): Boolean =
        curvesRgb.size > 2 || (curvesRgb.size == 2 && (curvesRgb[0].x != 0f || curvesRgb[0].y != 0f || curvesRgb[1].x != 255f || curvesRgb[1].y != 255f)) ||
        curvesRed.size > 2 || (curvesRed.size == 2 && (curvesRed[0].x != 0f || curvesRed[0].y != 0f || curvesRed[1].x != 255f || curvesRed[1].y != 255f)) ||
        curvesGreen.size > 2 || (curvesGreen.size == 2 && (curvesGreen[0].x != 0f || curvesGreen[0].y != 0f || curvesGreen[1].x != 255f || curvesGreen[1].y != 255f)) ||
        curvesBlue.size > 2 || (curvesBlue.size == 2 && (curvesBlue[0].x != 0f || curvesBlue[0].y != 0f || curvesBlue[1].x != 255f || curvesBlue[1].y != 255f))

    fun isIdentity(): Boolean =
        brightness == 0f && contrast == 0f && saturation == 0f &&
                temperature == 0f && tint == 0f && exposure == 0f &&
                highlights == 0f && shadows == 0f && sharpness == 0f && vignette == 0f &&
                whites == 0f && blacks == 0f && vibrance == 0f && clarity == 0f && dehaze == 0f &&
                noiseReduction == 0f && grainAmount == 0f &&
                gradeShadowSat == 0f && gradeMidSat == 0f && gradeHighSat == 0f &&
                !hasCurves() && !hasHsl() && effectiveReplacements().none { it.enabled } && !replacePreviewMask && !colorizeEnabled

    fun hasHsl(): Boolean = effectiveHslBands().values.any { !it.isIdentity() } || colorizeEnabled

    /**
     * The colour replacements to apply, including one converted from the older single-replacement
     * fields. Older versions also stored the tolerance as 0..1 by mistake; that is scaled back.
     */
    fun effectiveReplacements(): List<ColorReplacement> {
        if (colorReplacements.isNotEmpty()) return colorReplacements
        if (!replaceColorEnabled) return emptyList()
        val tol = (if (replaceTolerance <= 1f) replaceTolerance * 100f else replaceTolerance).coerceIn(1f, 100f)
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(replaceSourceColorHex, hsv)
        val target = android.graphics.Color.HSVToColor(floatArrayOf(((replaceTargetHue % 360f) + 360f) % 360f, hsv[1], hsv[2]))
        return listOf(ColorReplacement(replaceSourceColorHex, target, tol, 40f, replaceTargetSaturation, replaceTargetLightness))
    }

    /** Stores [list] as the replacements and retires the legacy single replacement. */
    fun withReplacements(list: List<ColorReplacement>): ColorAdjustments =
        copy(colorReplacements = list.take(3), replaceColorEnabled = false)

    /** All HSL bands, including the legacy single-range values. */
    fun effectiveHslBands(): Map<String, HslBand> {
        val legacy = HslBand(hueShift, hslSaturation, hslLightness)
        if (legacy.isIdentity() || hslBands.containsKey(hslColorRange)) return hslBands
        return hslBands + (hslColorRange to legacy)
    }

    fun hslBand(range: String): HslBand = effectiveHslBands()[range] ?: HslBand()

    /** Moves legacy single-range values into [hslBands] so switching ranges never moves an edit. */
    fun migrateHsl(): ColorAdjustments =
        copy(hslBands = effectiveHslBands().filterValues { !it.isIdentity() }, hueShift = 0f, hslSaturation = 0f, hslLightness = 0f)

    fun withHslBand(range: String, band: HslBand): ColorAdjustments {
        val m = migrateHsl()
        val bands = if (band.isIdentity()) m.hslBands - range else m.hslBands + (range to band)
        return m.copy(hslBands = bands, hslColorRange = range)
    }
}

data class TextLayerConfig(
    val text: String = "PhotoEasy",
    val fontName: String = "Cairo",
    val fontSizeSp: Float = 42f,
    val colorHex: Int = 0xFFFFFFFF.toInt(),
    val strokeColorHex: Int = 0xFF000000.toInt(),
    val strokeWidthDp: Float = 0f,
    val alignment: TextAlignment = TextAlignment.CENTER,
    /** Shadow colour (RGB); its transparency is [shadowOpacity]. */
    val shadowColorHex: Int = 0xFF000000.toInt(),
    val shadowRadiusDp: Float = 0f,
    val shadowDxDp: Float = 4f,
    val shadowDyDp: Float = 6f,
    val outerGlowColorHex: Int = 0xFF00E5FF.toInt(),
    val outerGlowRadiusDp: Float = 0f,
    val lineSpacingMultiplier: Float = 1.0f,
    val letterSpacingEm: Float = 0f,
    val maxLineWidthPercent: Float = 80f,
    val isBold: Boolean = false,
    val isItalic: Boolean = false,
    val isUnderline: Boolean = false,
    val shadowOpacity: Float = 0.5f,
    val glowOpacity: Float = 0.9f,
    /** Rounded box behind the text. */
    val backgroundEnabled: Boolean = false,
    val backgroundColorHex: Int = 0xFF000000.toInt(),
    val backgroundOpacity: Float = 0.6f,
    val backgroundPadding: Float = 12f,
    val backgroundCorner: Float = 12f,
    /** Linear gradient fill from [colorHex] to [gradientEndColorHex]. */
    val gradientEnabled: Boolean = false,
    val gradientEndColorHex: Int = 0xFF06B6D4.toInt(),
    val gradientAngle: Float = 90f,
    /**
     * Each effect has its own switch, so it can be removed completely (a slider dragged "to 0"
     * could stop at 0.3, which still drew a visible shadow or glow). Off by default.
     */
    val strokeEnabled: Boolean = false,
    val glowEnabled: Boolean = false,
    val shadowEnabled: Boolean = false
) {
    /** Outline width actually drawn (0 when the outline is off). */
    val effectiveStrokeDp: Float get() = if (strokeEnabled) strokeWidthDp else 0f
}

/**
 * The layer transform at the moment its (document-space) mask pixels were last written. While the
 * mask is linked, the renderer moves the mask by (current transform) x (anchor transform)^-1, so
 * it follows the layer when it is moved, scaled or rotated.
 */
data class MaskAnchor(val x: Float, val y: Float, val scaleX: Float, val scaleY: Float, val rotation: Float)

data class Layer(
    val id: String,
    var name: String,
    var type: LayerType = LayerType.IMAGE,
    var bitmap: Bitmap? = null,
    var maskBitmap: Bitmap? = null,
    var isMaskEnabled: Boolean = true,
    var isEditingMask: Boolean = false,
    var maskDensity: Float = 1.0f,       // 0.0 to 1.0
    var maskFeather: Float = 0f,          // 0 to 30 dp
    var opacity: Float = 1.0f,          // 0.0 to 1.0
    var isVisible: Boolean = true,
    var isLocked: Boolean = false,
    var blendMode: BlendModeType = BlendModeType.NORMAL,
    var positionX: Float = 0f,
    var positionY: Float = 0f,
    var scaleX: Float = 1.0f,
    var scaleY: Float = 1.0f,
    var rotation: Float = 0f,
    var textConfig: TextLayerConfig = TextLayerConfig(),
    var shapeConfig: ShapeConfig = ShapeConfig(),
    var colorFillHex: Int = 0xFF10111A.toInt(),
    var filter: FilterType = FilterType.NONE,
    var filterIntensity: Float = 1.0f,
    /** Imported 3D LUT (FilterLibrary id). When set it is the layer's look; [filterIntensity] applies. */
    var lutId: String? = null,
    var adjustments: ColorAdjustments = ColorAdjustments(),
    var isBitmapDirty: Boolean = true,
    var sourceAssetPath: String? = null,
    var originalWidth: Int = 0,
    var originalHeight: Int = 0,
    var contentWidth: Float = 0f,
    var contentHeight: Float = 0f,
    /** Mask follows the layer's move / scale / rotate (Photoshop's chain link). */
    var isMaskLinked: Boolean = true,
    var maskAnchor: MaskAnchor? = null,
    /** Clipping mask: drawn only where the nearest non-clipped layer below is opaque. */
    var isClipped: Boolean = false,
    /** Added from the Stickers tab: hidden in the Before view of Before/After. */
    var isSticker: Boolean = false,
    /** Made by an effect from the layer below (AI colorize): hidden in the Before view too. */
    var isEffectResult: Boolean = false,
    /** Skew in degrees (horizontal / vertical), applied around the layer centre. */
    var skewX: Float = 0f,
    var skewY: Float = 0f,
    /**
     * Free distort: where the layer's four corners (TL, TR, BR, BL) go, in units of its own width
     * and height (identity = 0,0, 1,0, 1,1, 0,1). Null = no distortion. Non-destructive.
     */
    var distort: FloatArray? = null,
    /**
     * EXIF tags of the photo this layer was imported from (see ExportEngine.readMetadata). Kept
     * separately because destructive edits replace [sourceAssetPath] with a file without EXIF.
     */
    var exifTags: Map<String, String>? = null,
    /** Adjustment layers: which Photoshop-style adjustment this is, and its own settings. */
    var adjustmentKind: AdjustmentKind = AdjustmentKind.GENERAL,
    var adjustmentParams: AdjustmentLayerParams = AdjustmentLayerParams(),
    /** The group this layer belongs to (id of a [LayerType.GROUP] layer), or null at the top level. */
    var parentId: String? = null,
    /** Groups: members hidden in the layers panel. */
    var isCollapsed: Boolean = false,
    /** Photoshop's Blend If (Layer Style > Blending Options). */
    var blendIf: BlendIf = BlendIf(),
    /** Fill opacity (Photoshop): like opacity, but works inside the blend for the "special eight" modes. */
    var fillOpacity: Float = 1f,
    /** Advanced Blending channels the layer may change: bit 0 = R, 1 = G, 2 = B. */
    var blendChannels: Int = 7,
    /** [Knockout] mode. */
    var knockout: Int = 0,
    /** Layer Style effects (shadow, glows, stroke). */
    var style: LayerStyle = LayerStyle(),
    /**
     * Smart Object: pixel effects become [smartFilters] (editable, drawn on every render)
     * instead of changing the pixels, and pixel tools ask to rasterize first.
     */
    var isSmartObject: Boolean = false,
    var smartFilters: List<SmartFilter> = emptyList(),
    var smartFiltersVisible: Boolean = true,
    /** Where the smart filters show (ALPHA_8 over the layer's own pixels, any size), or null = everywhere. */
    var smartFilterMask: Bitmap? = null
) {
    fun currentMaskAnchor(): MaskAnchor = MaskAnchor(positionX, positionY, scaleX, scaleY, rotation)

    /** Records the anchor if a mask exists without one (new or legacy masks). */
    fun ensureMaskAnchor() {
        if (maskBitmap != null && maskAnchor == null) maskAnchor = currentMaskAnchor()
    }

    fun intrinsicDocumentWidth(): Float = when {
        contentWidth > 0f -> contentWidth
        originalWidth > 0 -> originalWidth.toFloat()
        bitmap != null -> bitmap!!.width.toFloat()
        else -> 1f
    }

    fun intrinsicDocumentHeight(): Float = when {
        contentHeight > 0f -> contentHeight
        originalHeight > 0 -> originalHeight.toFloat()
        bitmap != null -> bitmap!!.height.toFloat()
        else -> 1f
    }
    /**
     * Snapshot for Undo/Redo history.
     * Preserves exact layer ID and name, and shares the bitmap AND mask references without extra
     * RAM: every edit replaces a layer's bitmap / mask with a new object (masks are copy-on-write,
     * e.g. a mask stroke paints a private copy made at the start of the stroke), so a snapshot's
     * pixels never change. Copying a document-sized mask on every step used to cost up to 12 MB
     * per masked layer per undo step, outside the history memory budget.
     */
    fun snapshotLayer(): Layer {
        return this.copy(
            textConfig = textConfig.copy(),
            adjustments = adjustments.copy(),
            isBitmapDirty = isBitmapDirty,
            distort = distort?.copyOf()
        )
    }

    /**
     * Cheap, per-frame snapshot for the background preview renderer: freezes the layer's scalar
     * properties but shares bitmap and mask references (they are replaced, never recycled, while
     * a render may be reading them), avoiding a full mask copy on every frame.
     */
    fun previewSnapshot(): Layer = this.copy()

    /**
     * Explicit layer duplication by user action.
     * Creates new layer ID, names it [newName] (localized by the caller), and duplicates bitmap pixels.
     */
    fun duplicateLayer(newName: String = "$name copy"): Layer {
        val copiedBitmap = bitmap?.copy(bitmap?.config ?: Bitmap.Config.ARGB_8888, true)
        val copiedMask = maskBitmap?.copy(maskBitmap?.config ?: Bitmap.Config.ALPHA_8, true)
        return this.copy(
            id = java.util.UUID.randomUUID().toString(),
            name = newName,
            bitmap = copiedBitmap,
            maskBitmap = copiedMask,
            isMaskEnabled = isMaskEnabled,
            isEditingMask = isEditingMask,
            maskDensity = maskDensity,
            maskFeather = maskFeather,
            textConfig = textConfig.copy(),
            adjustments = adjustments.copy(),
            isBitmapDirty = true,
            sourceAssetPath = sourceAssetPath,
            originalWidth = originalWidth,
            originalHeight = originalHeight,
            contentWidth = contentWidth,
            contentHeight = contentHeight
        )
    }
}

data class CanvasPreset(
    val titleResId: Int,
    val width: Int,
    val height: Int,
    val description: String
)

val StandardCanvasPresets = listOf(
    CanvasPreset(R.string.preset_square, 1080, 1080, "1:1 Instagram Post"),
    CanvasPreset(R.string.preset_story, 1080, 1920, "9:16 Story / Reel"),
    CanvasPreset(R.string.preset_landscape, 1920, 1080, "16:9 HD Display"),
    CanvasPreset(R.string.preset_portrait, 1080, 1350, "4:5 Portrait Feed")
)

data class ProjectSummary(
    val id: String,
    val name: String,
    val width: Int,
    val height: Int,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val thumbnailPath: String? = null
)

data class Project(
    val id: String = java.util.UUID.randomUUID().toString(),
    var name: String = "Untitled Project",
    var width: Int = 1080,
    var height: Int = 1080,
    val createdAt: Long = System.currentTimeMillis(),
    var updatedAt: Long = System.currentTimeMillis(),
    val layers: MutableList<Layer> = mutableListOf(),
    var thumbnailPath: String? = null,
    var renderRevision: Long = 0L,
    /** Fixed guides: vertical lines at these x and horizontal lines at these y (document px). */
    var guidesX: List<Float> = emptyList(),
    var guidesY: List<Float> = emptyList()
) {
    fun markDirty() {
        renderRevision++
        updatedAt = System.currentTimeMillis()
    }
}

data class ProjectSnapshot(
    val width: Int,
    val height: Int,
    val layers: List<Layer>,
    val renderRevision: Long
)
