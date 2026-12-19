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
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.net.HttpURLConnection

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
    // Concept 01: Cinematic Immersive (Dark Slate Mode) with subtle gold active accents
    val Ink = Color(0xFF0D1117)
    val Panel = Color(0xFF161B22)
    val Ivory = Color(0xFFF0F3F6)
    val IvorySoft = Color(0xFFC9D1D9)
    val Muted = Color(0xFF8B949E)
    val Caption = Color(0xFF6E7681)
    val Line = Color(0xFF2B323C)
    val LineLight = Color(0xFF3C4552)
    val Gold = Color(0xFFD4A64A)
    val GoldLight = Color(0xFFE8C877)
    val DarkOnGold = Color(0xFF0D1117)
    val Glass = Color(0xFF1C222B).copy(alpha = 0.78f)
    val GlassHigh = Color(0xFF293240).copy(alpha = 0.92f)
    val GlassEdge = Color.White.copy(alpha = 0.22f)
    val GlassSmoke = Color(0xCC141921)
    val GlassSheen = Color(0x38FFFFFF)
    val Hairline = Color(0x26FFFFFF)
    val Smoke = Color(0xCC0D1117)
    val CardRadius = 14.dp
    val PanelRadius = 15.dp
    val ButtonRadius = 4.dp
    val Margin = 43.dp
    val Serif = FontFamily.Serif
    val EaseOut = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
}


/**
 * Concept 01 — Cinematic Immersive (Dark Slate Mode) components:
 * borderless sidebar nav items, full-capsule top pills, minimal video-overlay
 * transport icon buttons, and clean airy slate feed cards.
 */
object C01 {
    val Canvas = Color(0xFF0C1016)
    val Sidebar = Color(0xFF090D12)
    val Divider = Color(0xFF1F2732)
    val Card = Color(0xFF161C25)
    val CardActive = Color(0xFF202936)
    val CardBorder = Color(0xFF2C3644)
    val PillFill = Color(0xFF161C24)
    val PillActive = Color(0xFF293341)
    val PillBorder = Color(0xFF333E4D)
    val NavActive = Color(0xFF232C38)
    val TextPrimary = Color(0xFFF3F6FA)
    val TextSecondary = Color(0xFFBBCAD9)
    val TextDim = Color(0xFF738091)
    val FocusRing = Color(0xFF71F6C0)
}

@Composable
fun SidebarNavItem(
    icon: String,
    label: String,
    selected: Boolean,
    focusName: String = "",
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier
            .fillMaxWidth()
            .height(40.dp)
            .clip(shape)
            .background(
                when {
                    selected -> C01.NavActive
                    focused -> Color.White.copy(alpha = 0.08f)
                    else -> Color.Transparent
                }
            )
            .border(
                width = if (focused) 1.dp else 0.dp,
                color = if (focused) C01.FocusRing.copy(alpha = 0.65f) else Color.Transparent,
                shape = shape,
            )
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused && focusName.isNotBlank()) Log.i("SreebNav", "focus=$focusName")
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onClick() }
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            icon,
            color = if (selected || focused) C01.TextPrimary else C01.TextSecondary,
            fontSize = 15.sp,
            modifier = Modifier.width(24.dp),
        )
        Text(
            label,
            color = if (selected || focused) C01.TextPrimary else C01.TextSecondary,
            fontSize = 14.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun CategoryPill(
    label: String,
    selected: Boolean,
    focusName: String = "",
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(50)
    Box(
        modifier
            .height(30.dp)
            .clip(shape)
            .background(
                when {
                    selected -> C01.FocusRing
                    focused -> Color.White.copy(alpha = 0.14f)
                    else -> Color.Transparent
                }
            )
            .border(
                width = if (focused) 1.5.dp else 1.dp,
                color = when {
                    focused -> Color.White
                    selected -> C01.FocusRing
                    else -> Color.Transparent
                },
                shape = shape,
            )
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused && focusName.isNotBlank()) Log.i("SreebNav", "focus=$focusName")
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onClick() }
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (selected) C01.Canvas else C01.TextPrimary,
            fontSize = 12.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
fun OverlayIconButton(
    label: String,
    selected: Boolean = false,
    borderedBadge: Boolean = false,
    focusName: String = "",
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = if (borderedBadge) RoundedCornerShape(5.dp) else RoundedCornerShape(percent = 50)
    Box(
        modifier
            .height(32.dp)
            .widthIn(min = 32.dp)
            .clip(shape)
            .background(
                when {
                    focused -> Color.White.copy(alpha = 0.22f)
                    selected && borderedBadge -> Color.White.copy(alpha = 0.90f)
                    else -> Color.Transparent
                }
            )
            .border(
                width = if (focused) 1.5.dp else if (borderedBadge) 1.dp else 0.dp,
                color = when {
                    focused -> C01.FocusRing
                    borderedBadge -> if (selected) Color.White else Color.White.copy(alpha = 0.72f)
                    else -> Color.Transparent
                },
                shape = shape,
            )
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused && focusName.isNotBlank()) Log.i("SreebNav", "focus=$focusName")
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onClick() }
            .padding(horizontal = if (borderedBadge) 7.dp else 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = when {
                selected && borderedBadge && !focused -> C01.Canvas
                focused -> Color.White
                else -> Color.White.copy(alpha = 0.92f)
            },
            fontSize = if (borderedBadge) 11.sp else 16.sp,
            fontWeight = if (borderedBadge) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
fun FeedCard(
    modifier: Modifier = Modifier,
    active: Boolean = false,
    focusName: String = "",
    onFocus: (Boolean) -> Unit = {},
    onClick: () -> Unit,
    content: @Composable BoxScope.() -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier
            .clip(shape)
            .background(if (focused) C01.CardActive else if (active) Color(0x241DBA95) else Color(0x44071018))
            .border(
                width = if (focused) 2.dp else 0.dp,
                color = when {
                    focused -> C01.FocusRing
                    else -> Color.Transparent
                },
                shape = shape,
            )
            .onFocusChanged {
                focused = it.isFocused
                onFocus(it.isFocused)
                if (it.isFocused && focusName.isNotBlank()) Log.i("SreebNav", "focus=$focusName")
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onClick() },
        content = content,
    )
}

/** Gold rule before a heading, Fanous style. */
@Composable
fun SectionHeading(text: String, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(22.dp).height(2.dp).background(C01.FocusRing))
        Spacer(Modifier.width(10.dp))
        Text(text.uppercase(), color = C01.TextPrimary, fontSize = 15.sp,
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
    val tint = if (focused) Color.White.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.04f)
    val edge = if (focused) Color.White.copy(alpha = 0.55f) else Noir.Hairline
    return this
        .clip(shape)
        .background(baseColor)
        .background(tint)
        .border(if (focused) 1.5.dp else 1.dp, edge, shape)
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
    focusName: String = "", cinematic: Boolean = false,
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
            .then(if (cinematic) Modifier else Modifier.fanousFocus(focused, Noir.ButtonRadius))
            .clip(shape)
            .background(
                when {
                    cinematic && focused -> C01.CardActive
                    cinematic && (primary || selected) -> C01.PillActive
                    cinematic -> C01.Card
                    primary && focused -> Noir.GoldLight
                    primary -> Noir.Gold
                    selected -> Noir.Gold.copy(alpha = 0.22f)
                    focused -> Noir.GlassHigh
                    else -> Color(0x99100C0B)
                }
            )
            .border(if (cinematic && focused) 2.dp else 1.dp, when {
                cinematic && focused -> C01.FocusRing
                cinematic && (primary || selected) -> C01.FocusRing.copy(alpha = 0.55f)
                cinematic -> C01.CardBorder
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
                cinematic -> C01.TextPrimary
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

private val artworkRequests = Semaphore(3)
private val artworkCacheLock = Any()
private fun thumbFile(ctx: android.content.Context, url: String): java.io.File {
    val dir = java.io.File(ctx.cacheDir, "thumbs").apply { mkdirs() }
    val digest = java.security.MessageDigest.getInstance("SHA-256").digest(url.toByteArray(Charsets.UTF_8))
    return java.io.File(dir, digest.joinToString("") { "%02x".format(it) } + ".img")
}

private fun fetchThumbBytes(ctx: android.content.Context, url: String): ByteArray? {
    if (!Logic.isHttpResource(url, secureOnly = true)) return null
    val limit = 4 * 1024 * 1024
    val file = thumbFile(ctx, url)
    synchronized(artworkCacheLock) {
        if (file.exists() && file.length() in 1..limit.toLong()) {
            file.inputStream().use { NetLimits.bytes(it, limit) }?.let { return it }
        }
    }
    var c: HttpURLConnection? = null
    return try {
        c = openHttpsResponse(url, 6000, "SreebNews/1.26 (Android TV)") ?: return null
        c.inputStream.use { NetLimits.bytes(it, limit) }
    } finally {
        try { c?.disconnect() } catch (_: Exception) { }
    }
}

private fun cacheThumbIfValid(ctx: android.content.Context, url: String, bytes: ByteArray) {
    val file = thumbFile(ctx, url)
    synchronized(artworkCacheLock) {
        if (file.exists()) return
        try {
            val entries = file.parentFile?.listFiles { f -> f.name.endsWith(".img") }
                ?.sortedBy { it.lastModified() }.orEmpty()
            var total = entries.sumOf { it.length() }
            var count = entries.size
            for (entry in entries) {
                if (total + bytes.size <= 32L * 1024 * 1024 && count < 150) break
                val size = entry.length()
                if (entry.delete()) { total -= size; count-- }
            }
            if (total + bytes.size <= 32L * 1024 * 1024 && count < 150) file.writeBytes(bytes)
        } catch (_: Exception) { }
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
            artworkRequests.withPermit {
                try {
                    val bytes = fetchThumbBytes(ctx, url) ?: return@withPermit null
                    val decoded = decodeDownsampled(bytes)
                    if (decoded != null) cacheThumbIfValid(ctx, url, bytes)
                    decoded
                } catch (_: Exception) { null }
            }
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
