package com.mizan.sreebnews

import android.graphics.Bitmap
import android.util.Log
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * Fanous TV design language (Noir & Gold), tokens taken from
 * fanous-tv-iptv141 NoirKit.java / Theme.java / Frost.java:
 * warm black INK 0E0C0B, PANEL 151210, IVORY F4EDE1, IVORY_SOFT D8CDBB,
 * MUTED 9C9184, CAPTION 8C7A5C, LINE 3A322C, GOLD D4A64A, GOLD_LIGHT E8C877;
 * glass white tint 8-20% with 32% edge; card radius 28 / panel 30 design px
 * (14/15 dp at 960dp-wide TV), button radius 4 design px; primary = solid
 * gold with dark capitals, secondary = bronze outline ivory capitals;
 * focus = gold double frame + sheen, posters grow 1.07; serif titles
 * (Fanous Fraunces; system serif here), spaced-capitals labels (Outfit).
 */
object Noir {
    val Ink = Color(0xFF0E0C0B)
    val Panel = Color(0xFF151210)
    val Ivory = Color(0xFFF4EDE1)
    val IvorySoft = Color(0xFFD8CDBB)
    val Muted = Color(0xFF9C9184)
    val Caption = Color(0xFF8C7A5C)
    val Line = Color(0xFF3A322C)
    val LineLight = Color(0xFF4A4036)
    val Gold = Color(0xFFD4A64A)
    val GoldLight = Color(0xFFE8C877)
    val DarkOnGold = Color(0xFF14100C)
    val Glass = Color.White.copy(alpha = 0.08f)
    val GlassHigh = Color.White.copy(alpha = 0.14f)
    val GlassEdge = Color.White.copy(alpha = 0.32f)
    val GlassSmoke = Color(0xB40E0E10)
    val GlassSheen = Color(0x47FFFFFF)
    val Hairline = Color(0x2EFFFFFF)
    val Smoke = Color(0xFF0B0B0D).copy(alpha = 0.55f)
    val CardRadius = 14.dp
    val PanelRadius = 15.dp
    val ButtonRadius = 4.dp
    val Margin = 43.dp
    val Serif = FontFamily.Serif
    val EaseOut = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
}

/** Gold rule before a heading, Fanous style. */
@Composable
fun SectionHeading(text: String, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(22.dp).height(2.dp).background(Noir.Gold))
        Spacer(Modifier.width(10.dp))
        Text(text.uppercase(), color = Noir.Ivory, fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = Logic.spacedFor(text, 2f).sp)
    }
}

/**
 * Fanous TV DoubleFrameDrawable.java (#102) ported to Compose:
 * two concentric gold rounded strokes (wide 1.6dp outer, fine 1dp inner
 * inset by 3.5dp) with adjusted inner corner radius.
 */
fun Modifier.fanousDoubleFrame(
    focused: Boolean,
    radius: androidx.compose.ui.unit.Dp = 10.dp,
    color: Color = Noir.Gold,
    innerColor: Color = Noir.GoldLight,
): Modifier = if (!focused) this else this.drawWithContent {
    drawContent()
    val r = radius.toPx()
    val outerW = maxOf(1f, 1.6.dp.toPx())
    val innerW = maxOf(1f, 1.dp.toPx())
    val inset = 3.5.dp.toPx()
    drawRoundRect(
        color = color,
        style = Stroke(width = outerW),
        cornerRadius = CornerRadius(r, r),
    )
    if (size.width > inset * 2 && size.height > inset * 2) {
        val innerR = maxOf(1f, r - inset)
        drawRoundRect(
            color = innerColor,
            topLeft = Offset(inset, inset),
            size = Size(size.width - inset * 2, size.height - inset * 2),
            style = Stroke(width = innerW),
            cornerRadius = CornerRadius(innerR, innerR),
        )
    }
}

/**
 * Fanous TV Frost.java (plate / topEdge / sheen) + GlassKit.java (panel)
 * ported to Compose: dark smoke fill, translucent vertical glass gradient,
 * fine hairline border, and fading top-edge specular highlight.
 */
fun Modifier.frostSurface(
    radius: androidx.compose.ui.unit.Dp = Noir.PanelRadius,
    focused: Boolean = false,
    baseColor: Color = Noir.GlassSmoke,
): Modifier {
    val shape = RoundedCornerShape(radius)
    return this
        .clip(shape)
        .background(baseColor)
        .drawWithContent {
            val r = radius.toPx()
            val topAlpha = if (focused) 0.18f else 0.08f
            val botAlpha = if (focused) 0.06f else 0.02f
            drawRoundRect(
                brush = Brush.verticalGradient(
                    listOf(
                        Color.White.copy(alpha = topAlpha),
                        Color.White.copy(alpha = botAlpha),
                    )
                ),
                cornerRadius = CornerRadius(r, r),
            )
            drawContent()
            // Top-edge glass specular highlight (Frost.topEdge)
            val edgeAlpha = if (focused) 0.90f else 0.30f
            val fadeEnd = maxOf(r, 2.dp.toPx())
            drawRoundRect(
                brush = Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = edgeAlpha), Color.Transparent),
                    startY = 0f,
                    endY = fadeEnd,
                ),
                style = Stroke(width = maxOf(1f, 1.dp.toPx())),
                cornerRadius = CornerRadius(r, r),
            )
            // Hairline border (GlassKit neonGlass)
            drawRoundRect(
                color = if (focused) Color.White.copy(alpha = 0.60f) else Noir.Hairline,
                style = Stroke(width = maxOf(1f, (if (focused) 1.5f else 1f).dp.toPx())),
                cornerRadius = CornerRadius(r, r),
            )
        }
}

/** Focus treatment: Fanous gold double frame + Frost top sheen + 1.04x grow, zero layout shift. */
@Composable
fun Modifier.fanousFocus(focused: Boolean, radius: androidx.compose.ui.unit.Dp): Modifier {
    val scale by animateFloatAsState(
        if (focused) 1.04f else 1f,
        animationSpec = tween(durationMillis = 180, easing = Noir.EaseOut),
        label = "focusScale",
    )
    var m = this.graphicsLayer(scaleX = scale, scaleY = scale)
    if (focused) {
        m = m.drawWithContent {
            drawContent()
            val r = radius.toPx()
            val outerPad = 3.dp.toPx()
            val outerW = maxOf(1f, 1.6.dp.toPx())
            val innerW = maxOf(1f, 1.dp.toPx())
            // Frost.sheen: pale glass shine fading down from the top
            drawRoundRect(
                brush = Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = 0.22f), Color.Transparent),
                    startY = 0f,
                    endY = size.height * 0.45f,
                ),
                cornerRadius = CornerRadius(r, r),
            )
            drawRoundRect(
                color = Noir.GoldLight,
                style = Stroke(width = innerW),
                cornerRadius = CornerRadius(r, r),
            )
            drawRoundRect(
                color = Noir.Gold,
                topLeft = Offset(-outerPad, -outerPad),
                size = Size(size.width + outerPad * 2, size.height + outerPad * 2),
                style = Stroke(width = outerW),
                cornerRadius = CornerRadius(r + outerPad, r + outerPad),
            )
        }
    }
    return m
}

/** Fanous button: primary solid gold dark capitals; else bronze outline. */
@Composable
fun FanousButton(
    text: String, modifier: Modifier = Modifier, primary: Boolean = false,
    selected: Boolean = false, compact: Boolean = false,
    focusName: String = "",
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(Noir.ButtonRadius)
    Box(
        modifier
            // v1.8: explicit minimum height — a button can never
            // collapse to a thin unlabeled bar when its parent row
            // is height-constrained (v1.6/v1.7 loaded-hero defect:
            // title+meta+buttons overflowed the fixed hero height
            // and the buttons clipped to label-less strips).
            .heightIn(min = if (compact) 34.dp else 44.dp)
            .fanousFocus(focused, Noir.ButtonRadius)
            .clip(shape)
            .background(
                when {
                    primary && focused -> Noir.GoldLight
                    primary -> Noir.Gold
                    selected -> Noir.Gold.copy(alpha = 0.22f)
                    focused -> Noir.GlassHigh
                    else -> Color(0x99100C0B)
                }
            )
            .border(1.dp, when {
                primary -> Color.Transparent
                focused -> Noir.Gold
                selected -> Noir.Gold
                else -> Noir.Caption
            }, shape)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused && focusName.isNotBlank())
                    Log.i("SreebNav", "focus=$focusName")
            }
            .focusable()
            .clickable(interactionSource = remember { MutableInteractionSource() },
                indication = null) { onClick() }
            .padding(horizontal = if (compact) 10.dp else 16.dp,
                vertical = if (compact) 5.dp else 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        // v1.6: single line, never wraps/clips — hero button labels
        // vanished/clipped in the loaded hero (v1.5 test).
        val label = (if (selected && !primary) "✓ " else "") + text
        Text(
            label,
            color = when {
                primary -> Noir.DarkOnGold
                focused || selected -> Noir.GoldLight
                else -> Noir.Ivory
            },
            fontSize = if (compact) 13.sp else 14.sp, lineHeight = if (compact) 16.sp else 18.sp, fontWeight = FontWeight.SemiBold,
            letterSpacing = Logic.spacedFor(label, 1f).sp, maxLines = 1, softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Glass artwork card with Fanous focus; content drawn over bottom scrim. */
@Composable
fun ArtCard(
    modifier: Modifier = Modifier, onClick: () -> Unit,
    onFocus: (Boolean) -> Unit = {}, focusName: String = "", 
    content: @Composable BoxScope.() -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(Noir.CardRadius)
    Box(
        modifier
            .fanousFocus(focused, Noir.CardRadius)
            .clip(shape)
            .background(Noir.Panel)
            .border(1.dp, if (focused) Color.Transparent else Noir.Line, shape)
            .onFocusChanged {
                focused = it.isFocused; onFocus(it.isFocused)
                if (it.isFocused && focusName.isNotBlank())
                    Log.i("SreebNav", "focus=$focusName")
            }
            .focusable()
            .clickable(interactionSource = remember { MutableInteractionSource() },
                indication = null) { onClick() },
    ) { content() }
}

/** Bottom scrim for text over artwork (Fanous smoke gradient). */
@Composable
fun BoxScope.BottomScrim() {
    Box(
        Modifier.align(Alignment.BottomStart).fillMaxWidth().fillMaxHeight(0.72f)
            .background(Brush.verticalGradient(
                listOf(Color.Transparent, Color(0xE60B0B0D))))
    )
}

// Thumbnail cache: memory LRU + disk, downsampled to TV card size.
// v1.2 re-downloaded and full-decoded every thumbnail on every launch.
private val imageCache = LruCache<String, ImageBitmap>(96)
private val blurImageCache = LruCache<String, ImageBitmap>(24)

private fun decodeDownsampledBitmap(bytes: ByteArray, maxPx: Int = 640): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    var sample = 1
    while (bounds.outWidth / sample > maxPx || bounds.outHeight / sample > maxPx)
        sample *= 2
    val opts = BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
}

private fun decodeDownsampled(bytes: ByteArray, maxPx: Int = 640): ImageBitmap? =
    decodeDownsampledBitmap(bytes, maxPx)?.asImageBitmap()

private fun boxBlurBitmap(src: Bitmap, radius: Int = 8): Bitmap {
    val w = src.width
    val h = src.height
    if (w < 2 || h < 2 || radius < 1) return src
    val pix = IntArray(w * h)
    val tmp = IntArray(w * h)
    src.getPixels(pix, 0, w, 0, 0, w, h)
    val div = radius * 2 + 1
    repeat(2) {
        for (y in 0 until h) {
            var rSum = 0; var gSum = 0; var bSum = 0
            val rowOff = y * w
            for (dx in -radius..radius) {
                val c = pix[rowOff + dx.coerceIn(0, w - 1)]
                rSum += (c ushr 16) and 0xFF
                gSum += (c ushr 8) and 0xFF
                bSum += c and 0xFF
            }
            for (x in 0 until w) {
                tmp[rowOff + x] = (0xFF shl 24) or
                    ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                val add = pix[rowOff + (x + radius + 1).coerceIn(0, w - 1)]
                val rem = pix[rowOff + (x - radius).coerceIn(0, w - 1)]
                rSum += ((add ushr 16) and 0xFF) - ((rem ushr 16) and 0xFF)
                gSum += ((add ushr 8) and 0xFF) - ((rem ushr 8) and 0xFF)
                bSum += (add and 0xFF) - (rem and 0xFF)
            }
        }
        for (x in 0 until w) {
            var rSum = 0; var gSum = 0; var bSum = 0
            for (dy in -radius..radius) {
                val c = tmp[dy.coerceIn(0, h - 1) * w + x]
                rSum += (c ushr 16) and 0xFF
                gSum += (c ushr 8) and 0xFF
                bSum += c and 0xFF
            }
            for (y in 0 until h) {
                pix[y * w + x] = (0xFF shl 24) or
                    ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                val add = tmp[(y + radius + 1).coerceIn(0, h - 1) * w + x]
                val rem = tmp[(y - radius).coerceIn(0, h - 1) * w + x]
                rSum += ((add ushr 16) and 0xFF) - ((rem ushr 16) and 0xFF)
                gSum += ((add ushr 8) and 0xFF) - ((rem ushr 8) and 0xFF)
                bSum += (add and 0xFF) - (rem and 0xFF)
            }
        }
    }
    return Bitmap.createBitmap(pix, w, h, Bitmap.Config.ARGB_8888)
}

private fun fetchThumbBytes(ctx: android.content.Context, url: String): ByteArray? {
    val dir = java.io.File(ctx.cacheDir, "thumbs").apply { mkdirs() }
    val file = java.io.File(dir, url.hashCode().toUInt().toString(16) + ".img")
    if (file.exists() && file.length() > 0) return file.readBytes()
    var c: HttpURLConnection? = null
    return try {
        c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 6000; c.readTimeout = 6000
        c.setRequestProperty("User-Agent", "SreebNews/1.4")
        if (c.responseCode !in 200..299) null
        else c.inputStream.use { it.readBytes() }
    } finally {
        try { c?.disconnect() } catch (_: Exception) { }
    }
}

private fun cacheThumbIfValid(ctx: android.content.Context, url: String, bytes: ByteArray) {
    val dir = java.io.File(ctx.cacheDir, "thumbs").apply { mkdirs() }
    val file = java.io.File(dir, url.hashCode().toUInt().toString(16) + ".img")
    if (!file.exists()) {
        try { file.writeBytes(bytes) } catch (_: Exception) { }
    }
}

/** Fanous ArtBackdrop-style blurred full-screen backdrop with 700ms HeroFade crossfade. */
@Composable
fun BlurredBackdropImage(url: String, modifier: Modifier = Modifier) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    Crossfade(targetState = url, animationSpec = tween(700), label = "backdropFade") { targetUrl ->
        var bmp by remember(targetUrl) { mutableStateOf(blurImageCache.get(targetUrl)) }
        LaunchedEffect(targetUrl) {
            if (targetUrl.isBlank() || bmp != null) return@LaunchedEffect
            val loaded = withContext(Dispatchers.IO) {
                try {
                    val bytes = fetchThumbBytes(ctx, targetUrl) ?: return@withContext null
                    val small = decodeDownsampledBitmap(bytes, maxPx = 160) ?: return@withContext null
                    cacheThumbIfValid(ctx, targetUrl, bytes)
                    withContext(Dispatchers.Default) {
                        boxBlurBitmap(small, radius = 8).asImageBitmap()
                    }
                } catch (_: Exception) { null }
            }
            if (loaded != null) {
                blurImageCache.put(targetUrl, loaded)
                bmp = loaded
            }
        }
        val b = bmp
        if (b != null) Image(b, null, modifier, contentScale = ContentScale.Crop)
        else Box(modifier.background(Noir.Ink))
    }
}

/** Network image with memory+disk cache; draws nothing until loaded.
 *  [onLoaded] fires once the bitmap is on screen, so callers can hide
 *  fallback art instead of drawing it over the real image (v1.5:
 *  gold initials drew over loaded channel logos). */
@Composable
fun NetImage(url: String, modifier: Modifier = Modifier,
             contentScale: ContentScale = ContentScale.Crop,
             onLoaded: () -> Unit = {}) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var bmp by remember(url) { mutableStateOf(imageCache.get(url)) }
    LaunchedEffect(url) {
        if (url.isBlank() || bmp != null) return@LaunchedEffect
        val loaded = withContext(Dispatchers.IO) {
            try {
                val bytes = fetchThumbBytes(ctx, url) ?: return@withContext null
                val decoded = decodeDownsampled(bytes)
                if (decoded != null) cacheThumbIfValid(ctx, url, bytes)
                decoded
            } catch (_: Exception) { null }
        }
        if (loaded != null) {
            imageCache.put(url, loaded)
            bmp = loaded
        }
    }
    LaunchedEffect(bmp) { if (bmp != null) onLoaded() }
    bmp?.let { Image(it, null, modifier, contentScale = contentScale) }
}

/** Channel logo with initial-letter fallback UNDER it: the initial
 *  shows only until the real logo loads, never over it. */
@Composable
fun ChannelLogo(name: String, logo: String, modifier: Modifier = Modifier,
                initialSize: androidx.compose.ui.unit.TextUnit = 18.sp) {
    var loaded by remember(logo) { mutableStateOf(false) }
    Box(modifier.clip(RoundedCornerShape(6.dp)).background(Noir.Panel),
        contentAlignment = Alignment.Center) {
        if (!loaded) Text(name.trim().firstOrNull()?.uppercase() ?: "S",
            color = Noir.Gold, fontFamily = Noir.Serif, fontSize = initialSize,
            fontWeight = FontWeight.SemiBold)
        if (logo.isNotBlank())
            NetImage(logo, Modifier.fillMaxSize().padding(3.dp),
                ContentScale.Fit, onLoaded = { loaded = true })
    }
}

/** Source-initial art when no thumbnail: serif initial on panel + gold rule. */
@Composable
fun InitialArt(name: String, modifier: Modifier = Modifier) {
    Box(modifier.background(
        Brush.linearGradient(listOf(Color(0xFF1E1913), Noir.Panel))),
        contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(name.trim().firstOrNull()?.uppercase() ?: "S",
                color = Noir.Gold, fontFamily = Noir.Serif,
                fontSize = 40.sp, fontWeight = FontWeight.SemiBold)
            Box(Modifier.width(26.dp).height(2.dp).background(Noir.Gold))
        }
    }
}
