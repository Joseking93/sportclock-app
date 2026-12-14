package app.sportclock

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * Liquid glass (2.38). Three pieces:
 *  - [glass]: a card, chip or pill drawn as a pane of glass: a thin see-through fill, a bright rim along the top edge, a
 *    soft highlight in the top corner and a shadow under it. Pure drawing, so it costs nothing and works on every phone.
 *  - [GlassWash]: soft glows of colour behind the screens, so the glass has something to show through it.
 *  - [GlassTabBar]: the tab bar floats over the list. On Android 12+ it blurs what scrolls under it, and on Android 13+
 *    a small shader bends the picture near its rim the way thick glass does (see LENS).
 * Settings › Look › Glass turns it all back into the flat 2.37 look ([Themes.glass]).
 */

/** Room the floating tab bar needs under a list, so the last row can scroll clear of it. Zero anywhere the bar isn't. */
val LocalBarSpace = compositionLocalOf { 0.dp }

/** A list's bottom padding: the bar's room, plus [extra]. */
@Composable
fun barPad(extra: Dp = 0.dp) = PaddingValues(bottom = LocalBarSpace.current + extra)

private fun Color.a(v: Float) = copy(alpha = v)

/**
 * A pane of glass in [shape]. [inner] is for glass inside glass (a pill on a card): lighter, no shadow. [tint] colours
 * the pane (a live match's red, a team's colour); null keeps it clear. Off, it is the old flat tile.
 */
fun Modifier.glass(shape: Shape, inner: Boolean = false, tint: Color? = null): Modifier =
    if (!Themes.glass) clip(shape).background(if (inner) C.tile2 else C.tile)
    else this
        .then(if (inner) Modifier else Modifier.drawBehind { glassShadow(shape) })
        .clip(shape)
        .drawWithContent {
            glassFill(shape, inner, tint)
            drawContent()
            glassRim(shape, inner)
        }

private fun DrawScope.outline(shape: Shape) = shape.createOutline(size, layoutDirection, this)

private fun DrawScope.glassShadow(shape: Shape) {
    if (!C.dark) return
    val o = outline(shape)
    // a soft dark halo, drawn as a few widening outlines rather than a blur so it costs no offscreen pass
    for (i in 1..4) translate(0f, 3.dp.toPx()) {
        drawOutline(o, Color.Black.a(.05f), style = Stroke(i * 3.dp.toPx()))
    }
}

private fun DrawScope.glassFill(shape: Shape, inner: Boolean, tint: Color?) {
    val o = outline(shape)
    val dark = C.dark
    val top = if (dark) Color.White.a(if (inner) .10f else .085f) else Color.White.a(if (inner) .55f else .62f)
    val bottom = if (dark) Color.White.a(if (inner) .05f else .03f) else Color.White.a(if (inner) .30f else .38f)
    drawOutline(o, Brush.verticalGradient(listOf(top, bottom)))
    if (tint != null) drawOutline(o, Brush.verticalGradient(listOf(tint.a(if (dark) .30f else .22f), tint.a(if (dark) .12f else .08f))))
    // the highlight: light caught in the top-left of the pane
    drawRect(Brush.radialGradient(listOf(Color.White.a(if (dark) .11f else .30f), Color.Transparent),
        center = Offset(size.width * .15f, -size.height * .1f), radius = maxOf(size.width, size.height) * .75f))
}

private fun DrawScope.glassRim(shape: Shape, inner: Boolean) {
    val o = outline(shape)
    val w = 1.dp.toPx()
    val dark = C.dark
    // a hairline all round, brightest along the top edge and fading down the sides
    drawOutline(o, Brush.verticalGradient(
        0f to Color.White.a(if (dark) (if (inner) .40f else .46f) else .95f),
        0.35f to Color.White.a(if (dark) .12f else .55f),
        1f to (if (dark) Color.White.a(.09f) else Color.Black.a(.07f)),
    ), style = Stroke(w * 1.6f))
}

/** Just the rim and highlight, for cards that paint their own picture (the hero card). */
fun Modifier.glassRim(shape: Shape): Modifier = if (!Themes.glass) this else drawWithContent {
    drawContent()
    drawRect(Brush.radialGradient(listOf(Color.White.a(.10f), Color.Transparent),
        center = Offset(size.width * .12f, -size.height * .15f), radius = size.width * .7f))
    glassRim(shape, false)
}

/* ---------- the wash ---------- */

private fun hueShift(c: Color, deg: Float, sat: Float, value: Float): Color {
    val hsv = FloatArray(3); android.graphics.Color.colorToHSV(c.toArgb(), hsv)
    return Color.hsv((hsv[0] + deg + 360f) % 360f, sat, value)
}

/** Soft glows of colour behind a screen: the accent in the top corner, and two hues around it lower down. [extra] adds more (a match's two clubs). */
@Composable
fun GlassWash(modifier: Modifier = Modifier, extra: List<Color> = emptyList()) {
    val p = Themes.current
    val dark = p.dark
    val accent = p.accent
    val second = remember(accent, dark) { hueShift(accent, 160f, .65f, if (dark) .55f else .95f) }
    val third = remember(accent, dark) { hueShift(accent, 220f, .75f, if (dark) .85f else .98f) }
    Box(modifier.background(p.bg).drawBehind {
        val w = size.width; val h = size.height
        fun glow(c: Color, x: Float, y: Float, r: Float, a: Float) =
            drawRect(Brush.radialGradient(listOf(c.a(a), c.a(a * .45f), Color.Transparent), Offset(x, y), r))
        glow(accent, w * .05f, h * .16f, w * .85f, if (dark) .15f else .20f)
        glow(second, w * .1f, h * .62f, w * .95f, if (dark) .32f else .16f)
        glow(third, w * .95f, h * .9f, w * .9f, if (dark) .20f else .14f)
        extra.forEachIndexed { i, c -> glow(c, if (i % 2 == 0) 0f else w, h * .1f, w * .95f, if (dark) .42f else .22f) }
    })
}

/* ---------- the floating tab bar ---------- */

/**
 * The lens, in AGSL. Inside the rounded rect the picture is untouched; within [rim] pixels of the edge it is sampled
 * from further in, squeezing a sliver of what's under the bar into the rim, the way the edge of thick glass bends light.
 */
private const val LENS = """
uniform shader content;
uniform float2 size;
uniform float radius;
uniform float rim;
uniform float depth;
half4 main(float2 p) {
    float2 c = size * 0.5;
    float2 q = abs(p - c) - (c - float2(radius));
    float d = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - radius;
    float t = clamp(1.0 + d / rim, 0.0, 1.0);
    float2 n = (q.x > 0.0 || q.y > 0.0) ? normalize(max(q, float2(0.0001))) : (q.x > q.y ? float2(1.0, 0.0) : float2(0.0, 1.0));
    n *= sign(p - c);
    return content.eval(p - n * depth * t * t);
}
"""

/** Blur, plus the lens where the phone can run it. Null before Android 12, where the bar is a frosted fill instead. */
private fun barEffect(w: Float, h: Float, density: Float): androidx.compose.ui.graphics.RenderEffect? {
    if (Build.VERSION.SDK_INT < 31) return null
    val blur = runCatching { RenderEffect.createBlurEffect(14f * density, 14f * density, Shader.TileMode.CLAMP) }.getOrNull() ?: return null
    // the lens on top of the blur; a phone whose shader compiler balks still gets the blur
    val fx = if (Build.VERSION.SDK_INT >= 33) runCatching {
        val s = RuntimeShader(LENS)
        s.setFloatUniform("size", w, h)
        s.setFloatUniform("radius", h / 2f)
        s.setFloatUniform("rim", 16f * density)
        s.setFloatUniform("depth", 14f * density)
        RenderEffect.createChainEffect(RenderEffect.createRuntimeShaderEffect(s, "content"), blur)
    }.getOrNull() ?: blur else blur
    return fx.asComposeRenderEffect()
}

/** Where what scrolls under the tab bar is recorded, so the bar can show it through its glass. */
class Backdrop {
    var layer: GraphicsLayer? = null
    var recorded = false
    var origin by mutableStateOf(Offset.Zero)
}

/** Records this box's drawing into [b] (and draws it as usual). */
@Composable
fun Modifier.backdropSource(b: Backdrop): Modifier {
    val layer = androidx.compose.ui.graphics.rememberGraphicsLayer()
    b.layer = layer
    return this.onGloballyPositioned { b.origin = it.positionInRoot() }.drawWithContent {
        // a software canvas (a screenshot drawn into a bitmap) can't draw recorded layers: just draw
        if (!drawContext.canvas.nativeCanvas.isHardwareAccelerated) { b.recorded = false; drawContent(); return@drawWithContent }
        layer.record { this@drawWithContent.drawContent() }
        b.recorded = true
        drawLayer(layer)
    }
}

class BarItem(val label: String, val selected: Boolean, val onClick: () -> Unit, val icon: @Composable (Color) -> Unit)

/** The floating capsule of tabs. The selected tab sits in a lens bubble of its own. */
@Composable
fun GlassTabBar(b: Backdrop, items: List<BarItem>, modifier: Modifier = Modifier) {
    val shape = CircleShape
    var pos by remember { mutableStateOf(Offset.Zero) }
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    Box(modifier.fillMaxWidth().height(66.dp).onGloballyPositioned { pos = it.positionInRoot() }
        .drawBehind { glassShadow(shape) }) {
        // what's under the bar, blurred and bent
        Box(Modifier.matchParentSize().graphicsLayer {
            renderEffect = barEffect(size.width, size.height, density)
            this.shape = shape; clip = true
        }.drawBehind {
            val l = b.layer
            if (l != null && b.recorded && drawContext.canvas.nativeCanvas.isHardwareAccelerated && Build.VERSION.SDK_INT >= 31) translate(b.origin.x - pos.x, b.origin.y - pos.y) { drawLayer(l) }
        })
        // the pane itself: more frost where there is no blur to hide what's behind
        Box(Modifier.matchParentSize().clip(shape).drawWithContent {
            val o = outline(shape)
            if (Build.VERSION.SDK_INT < 31 || !b.recorded) drawOutline(o, C.nav)
            drawOutline(o, Brush.verticalGradient(listOf(
                (if (C.dark) Color.Black else Color.White).a(if (C.dark) .30f else .45f),
                (if (C.dark) Color.Black else Color.White).a(if (C.dark) .42f else .60f))))
            glassFill(shape, false, null)
            glassRim(shape, false)
        })
        Row(Modifier.fillMaxSize().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            items.forEach { item ->
                val tint = if (item.selected) C.lime else C.fg2
                Column(Modifier.weight(1f).fillMaxHeight().padding(vertical = 5.dp)
                    .then(if (item.selected) Modifier.glass(CircleShape, inner = true) else Modifier)
                    .clip(CircleShape).clickable(onClick = item.onClick),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    item.icon(tint)
                    Text(item.label, color = tint, fontFamily = Inter, fontWeight = if (item.selected) FontWeight.Bold else FontWeight.SemiBold,
                        fontSize = 10.5.sp, maxLines = 1, modifier = Modifier.padding(top = 2.dp))
                }
            }
        }
    }
}

/** A segmented strip of glass: the options sit on one pane, the chosen one in a brighter lens. */
@Composable
fun GlassSegments(options: List<String>, selected: String, modifier: Modifier = Modifier, onPick: (String) -> Unit) {
    // up to four share the strip evenly; more scroll sideways inside the pane
    val even = options.size <= 4
    Box(modifier.fillMaxWidth().height(44.dp).glass(CircleShape)) {
    Row((if (even) Modifier.fillMaxWidth() else Modifier.horizontalScroll(rememberScrollState())).fillMaxHeight().padding(4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        options.forEach { o ->
            val on = o == selected
            Box((if (even) Modifier.weight(1f) else Modifier.widthIn(min = 64.dp)).fillMaxHeight()
                .then(if (on) Modifier.glass(CircleShape, inner = true) else Modifier).clip(CircleShape).clickable { onPick(o) }
                .padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                Text(o, color = if (on) C.fg else C.fg2, fontFamily = Inter, fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
                    fontSize = if (on) 14.5.sp else 13.5.sp, maxLines = 1)
            }
        }
    }
    }
}

/** The two clubs' colours while a match page is open, glowing behind its sheet (set by MatchPage). */
object SheetWash {
    var colors by mutableStateOf<List<Color>>(emptyList())
}
