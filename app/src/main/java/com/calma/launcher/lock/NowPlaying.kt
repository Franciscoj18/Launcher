package com.calma.launcher.lock

import android.app.PendingIntent
import android.graphics.Bitmap
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.palette.graphics.Palette
import com.calma.launcher.data.Dates
import com.calma.launcher.data.Prefs
import com.calma.launcher.ui.Poppins
import com.calma.launcher.ui.rememberIconBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** Colores y fondo de una canción: se calculan UNA vez por carátula, fuera del hilo principal. */
private class SongLook(val background: ImageBitmap, val overlay: Float, val glow: Color)

private fun computeLook(art: Bitmap): SongLook {
    // Fondo: la carátula reducida a 32×32 y suavizada (muy barato); al estirarla se ve difuminada
    val small = Bitmap.createScaledBitmap(art, 32, 32, true).copy(Bitmap.Config.ARGB_8888, true)
    val px = IntArray(32 * 32)
    small.getPixels(px, 0, 32, 0, 0, 32, 32)
    repeat(2) { boxBlur(px, 32, 32) }
    small.setPixels(px, 0, 32, 0, 0, 32, 32)

    // Brillo promedio → qué tan oscura va la capa negra (0.30 a 0.72)
    var lum = 0.0
    for (p in px) {
        val r = (p shr 16) and 0xFF
        val g = (p shr 8) and 0xFF
        val b = p and 0xFF
        lum += (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255.0
    }
    lum /= px.size
    val overlay = (0.30f + lum.toFloat() * 0.42f).coerceIn(0.30f, 0.72f)

    // Color "vibrante" para la sombra de la carátula
    val glow = try {
        val pal = Palette.from(art).maximumColorCount(16).generate()
        val sw = pal.vibrantSwatch ?: pal.lightVibrantSwatch ?: pal.dominantSwatch
        sw?.let { Color(it.rgb) } ?: Color.Black
    } catch (e: Exception) { Color.Black }

    return SongLook(small.asImageBitmap(), overlay, glow)
}

/** Desenfoque de caja de radio 1 sobre una imagen diminuta. */
private fun boxBlur(px: IntArray, w: Int, h: Int) {
    val out = IntArray(px.size)
    for (y in 0 until h) for (x in 0 until w) {
        var r = 0; var g = 0; var b = 0; var n = 0
        for (dy in -1..1) for (dx in -1..1) {
            val xx = (x + dx).coerceIn(0, w - 1)
            val yy = (y + dy).coerceIn(0, h - 1)
            val p = px[yy * w + xx]
            r += (p shr 16) and 0xFF; g += (p shr 8) and 0xFF; b += p and 0xFF; n++
        }
        out[y * w + x] = (0xFF shl 24) or ((r / n) shl 16) or ((g / n) shl 8) or (b / n)
    }
    System.arraycopy(out, 0, px, 0, px.size)
}

/**
 * Pantalla de bloqueo en modo "Reproduciendo", con diseño Liquid Glass.
 * [active] es false con la pantalla apagada: entonces no corre ninguna animación.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NowPlayingScreen(
    nowMs: Long,
    active: Boolean,
    onUnlock: () -> Unit,
    onOpen: (PendingIntent?, String, String?) -> Unit,
) {
    val d = remember(nowMs, Prefs.lang, Prefs.use24h) { Dates(nowMs, Prefs.lang, Prefs.use24h) }
    val es = Prefs.lang == "es"
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val pkg = Live.playerPackage()
    val playing = Live.playing

    // ----- Colores y fondo: una vez por carátula -----
    val art = Live.art
    var look by remember { mutableStateOf<SongLook?>(null) }
    LaunchedEffect(art) {
        look = if (art == null) null else withContext(Dispatchers.Default) {
            try { computeLook(art) } catch (e: Exception) { null }
        }
    }
    val artImage = remember(art) { art?.asImageBitmap() }

    // ----- Progreso: solo se actualiza mientras suena y la pantalla está encendida -----
    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(playing, active) {
        while (playing && active) {
            tick = SystemClock.elapsedRealtime()
            delay(250)
        }
    }
    val position = remember(tick, Live.positionMs, Live.positionTime, playing) { Live.currentPosition() }
    val duration = Live.durationMs

    // ----- Notificaciones (se despliegan como en el bloqueo normal) -----
    var notifOpen by remember { mutableStateOf(false) }
    val items = Live.items
    val showNotifs = notifOpen && items.isNotEmpty()
    BackHandler(enabled = showNotifs) { notifOpen = false }

    // ----- Deslizar hacia arriba para desbloquear -----
    val offsetY = remember { Animatable(0f) }
    val limit = with(density) { 160.dp.toPx() }
    val progress = (-offsetY.value / limit).coerceIn(0f, 1f)

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragEnd = {
                        scope.launch {
                            if (-offsetY.value > limit * 0.6f) onUnlock()
                            offsetY.animateTo(0f)
                        }
                    },
                    onDragCancel = { scope.launch { offsetY.animateTo(0f) } },
                    onVerticalDrag = { change, dy ->
                        change.consume()
                        scope.launch { offsetY.snapTo((offsetY.value + dy).coerceIn(-limit * 1.5f, 0f)) }
                    },
                )
            }
    ) {
        // Fondo difuminado con fundido de 700 ms entre canciones
        Crossfade(targetState = look, animationSpec = tween(700), label = "fondo") { l ->
            if (l != null) {
                Box(Modifier.fillMaxSize()) {
                    Image(
                        l.background,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        filterQuality = FilterQuality.Low,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { scaleX = 1.15f; scaleY = 1.15f },
                    )
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    0f to Color.Black.copy(alpha = l.overlay),
                                    1f to Color.Black.copy(alpha = (l.overlay + 0.15f).coerceAtMost(1f)),
                                )
                            )
                    )
                }
            } else {
                Box(Modifier.fillMaxSize().background(Color(0xFF111114)))
            }
        }

        Column(
            Modifier
                .fillMaxSize()
                .offset { IntOffset(0, (offsetY.value * 0.6f).roundToInt()) }
                .alpha(1f - progress * 0.8f)
                .padding(top = 44.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // 1. Hora y fecha corta en la misma línea
            Row(verticalAlignment = Alignment.Bottom) {
                Text(d.time, color = Color.White, fontFamily = Poppins, fontWeight = FontWeight.SemiBold, fontSize = 32.sp, maxLines = 1)
                Spacer(Modifier.width(12.dp))
                Text(
                    "${d.weekdayShort} ${d.monthShort} ${d.day}",
                    color = Color.White.copy(alpha = 0.75f),
                    fontFamily = Poppins,
                    fontWeight = FontWeight.Normal,
                    fontSize = 32.sp,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.height(22.dp))

            // 3. Carátula grande con sombra del color vibrante
            AnimatedVisibility(visible = !showNotifs) {
                BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    val side = min(maxWidth - 40.dp, 340.dp)
                    val shape = RoundedCornerShape(14.dp)
                    val glow = look?.glow ?: Color.Black
                    Box(
                        Modifier
                            .size(side)
                            .shadow(24.dp, shape, ambientColor = glow, spotColor = glow)
                            .clip(shape)
                            .background(Color.White.copy(alpha = 0.08f))
                            .clickable { onOpen(Live.playerIntent(), pkg, null) },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (artImage != null) {
                            Image(artImage, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        } else {
                            Icon(Icons.Filled.MusicNote, contentDescription = null, tint = Color.White.copy(alpha = 0.6f), modifier = Modifier.size(side / 3))
                        }
                    }
                }
            }
            Spacer(Modifier.height(20.dp))

            // 4. Tarjeta de vidrio
            GlassCard(
                position = position,
                duration = duration,
                playing = playing,
                marquee = playing && active,
                pkg = pkg,
                onOpenPlayer = { onOpen(Live.playerIntent(), pkg, null) },
                onOpenApp = { onOpen(null, pkg, null) },
            )

            // 5. Lo que Calma ya tiene en el bloqueo: notificaciones
            if (Prefs.lockNotifs && items.isNotEmpty()) {
                Spacer(Modifier.height(14.dp))
                if (!showNotifs) {
                    Box(Modifier.clip(RoundedCornerShape(50)).clickable { notifOpen = true }) {
                        NotifIcons(Live.notifs, items.size)
                    }
                } else {
                    NotifList(
                        items = items,
                        es = es,
                        onOpen = { n -> onOpen(n.intent, n.pkg, if (n.autoCancel) n.key else null) },
                        onDismiss = { n -> Live.dismiss(n.key) },
                        onCollapse = { notifOpen = false },
                    )
                }
            }
        }

        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 36.dp)
                .alpha(1f - progress),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(Icons.Filled.KeyboardArrowUp, contentDescription = null, tint = Color.White.copy(alpha = 0.7f))
            Text(
                if (es) "Desliza hacia arriba" else "Swipe up to unlock",
                color = Color.White.copy(alpha = 0.65f),
                fontFamily = Poppins,
                fontSize = 11.sp,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GlassCard(
    position: Long,
    duration: Long,
    playing: Boolean,
    marquee: Boolean,
    pkg: String,
    onOpenPlayer: () -> Unit,
    onOpenApp: () -> Unit,
) {
    val shape = RoundedCornerShape(28.dp)
    var dragFraction by remember { mutableStateOf<Float?>(null) }
    val shownPos = dragFraction?.let { (it * duration).toLong() } ?: position

    Column(
        Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(Color.White.copy(alpha = 0.12f))
            .background(
                Brush.verticalGradient(
                    0f to Color.White.copy(alpha = 0.14f),
                    0.5f to Color.Transparent,
                    1f to Color.Transparent,
                )
            )
            .border(0.8.dp, Color.White.copy(alpha = 0.20f), shape)
            .padding(start = 22.dp, end = 22.dp, top = 18.dp, bottom = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Título (se desplaza si es largo) y artista
        Box(
            Modifier
                .fillMaxWidth()
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onOpenPlayer() },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                Live.title,
                color = Color.White,
                fontFamily = Poppins,
                fontWeight = FontWeight.SemiBold,
                fontSize = 19.sp,
                maxLines = 1,
                softWrap = false,
                textAlign = TextAlign.Center,
                overflow = if (marquee) TextOverflow.Clip else TextOverflow.Ellipsis,
                modifier = if (marquee) Modifier.basicMarquee(iterations = Int.MAX_VALUE) else Modifier,
            )
        }
        Text(
            Live.artist,
            color = Color.White.copy(alpha = 0.60f),
            fontFamily = Poppins,
            fontSize = 17.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )

        // Progreso
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                mmss(shownPos),
                color = Color.White.copy(alpha = 0.55f),
                fontFamily = Poppins,
                fontSize = 12.sp,
                style = TextStyle(fontFeatureSettings = "tnum"),
                modifier = Modifier.width(42.dp),
            )
            SeekBar(
                fraction = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f,
                enabled = duration > 0,
                onDrag = { dragFraction = it },
                onSeek = { f ->
                    dragFraction = null
                    if (duration > 0) Live.seekTo((f * duration).toLong())
                },
                modifier = Modifier.weight(1f),
            )
            Text(
                if (duration > 0) "−" + mmss((duration - shownPos).coerceAtLeast(0)) else "",
                color = Color.White.copy(alpha = 0.55f),
                fontFamily = Poppins,
                fontSize = 12.sp,
                style = TextStyle(fontFeatureSettings = "tnum"),
                textAlign = TextAlign.End,
                modifier = Modifier.width(46.dp),
            )
        }

        // Controles
        Spacer(Modifier.height(14.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Ícono de la app que está sonando
            val appIcon = rememberIconBitmap(null, tint = false, size = 78, fallbackPkg = pkg)
            PressButton(26.dp, onClick = onOpenApp) {
                if (appIcon != null) {
                    Image(appIcon, contentDescription = null, modifier = Modifier.size(26.dp).clip(RoundedCornerShape(7.dp)))
                } else {
                    Icon(Icons.Filled.MusicNote, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
                }
            }
            PressButton(34.dp, onClick = { Live.previous() }) { Glyph(GlyphKind.PREV, 34.dp) }
            PressButton(44.dp, onClick = { Live.playPause() }) {
                Glyph(if (playing) GlyphKind.PAUSE else GlyphKind.PLAY, 44.dp)
            }
            PressButton(34.dp, onClick = { Live.next() }) { Glyph(GlyphKind.NEXT, 34.dp) }
            OutputIndicator()
        }
    }
}

/** Barra de 6dp sin bolita; al arrastrar se ensancha a 10dp y deja adelantar. */
@Composable
private fun SeekBar(
    fraction: Float,
    enabled: Boolean,
    onDrag: (Float?) -> Unit,
    onSeek: (Float) -> Unit,
    modifier: Modifier,
) {
    var dragging by remember { mutableStateOf(false) }
    var dragF by remember { mutableFloatStateOf(0f) }
    val height by animateDpAsState(if (dragging) 10.dp else 6.dp, tween(140), label = "barra")
    val shown = if (dragging) dragF else fraction
    Box(
        modifier
            .padding(horizontal = 6.dp)
            .height(26.dp)
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectHorizontalDragGestures(
                    onDragStart = { o ->
                        dragging = true
                        dragF = (o.x / size.width).coerceIn(0f, 1f)
                        onDrag(dragF)
                    },
                    onDragEnd = { dragging = false; onSeek(dragF) },
                    onDragCancel = { dragging = false; onDrag(null) },
                    onHorizontalDrag = { c, _ ->
                        c.consume()
                        dragF = (c.position.x / size.width).coerceIn(0f, 1f)
                        onDrag(dragF)
                    },
                )
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures { o -> onSeek((o.x / size.width).coerceIn(0f, 1f)) }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Canvas(Modifier.fillMaxWidth().height(height)) {
            val r = size.height / 2f
            drawRoundRect(Color.White.copy(alpha = 0.20f), cornerRadius = CornerRadius(r, r))
            if (shown > 0f) {
                drawRoundRect(
                    Color.White.copy(alpha = 0.85f),
                    size = Size((size.width * shown).coerceAtLeast(size.height), size.height),
                    cornerRadius = CornerRadius(r, r),
                )
            }
        }
    }
}

/** Botón que se encoge a 0.8 al tocarlo y regresa con rebote, con vibración ligera. */
@Composable
private fun PressButton(size: Dp, onClick: () -> Unit, content: @Composable () -> Unit) {
    val view = LocalView.current
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (pressed) 0.8f else 1f,
        spring(dampingRatio = 0.42f, stiffness = 650f),
        label = "boton",
    )
    Box(
        Modifier
            .size(size + 14.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clickable(interactionSource = source, indication = null) {
                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) { content() }
}

private enum class GlyphKind { PREV, PLAY, PAUSE, NEXT }

/** Íconos propios: triángulos y barras rellenos con puntas redondeadas. */
@Composable
private fun Glyph(kind: GlyphKind, size: Dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = Stroke(width = w * 0.08f, join = StrokeJoin.Round, cap = StrokeCap.Round)
        val white = Color.White
        fun tri(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) {
            val p = Path().apply {
                moveTo(x1 * w, y1 * h); lineTo(x2 * w, y2 * h); lineTo(x3 * w, y3 * h); close()
            }
            drawPath(p, white)
            drawPath(p, white, style = stroke)
        }
        when (kind) {
            GlyphKind.PLAY -> tri(0.30f, 0.20f, 0.30f, 0.80f, 0.82f, 0.50f)
            GlyphKind.PAUSE -> {
                val r = CornerRadius(w * 0.05f, w * 0.05f)
                drawRoundRect(white, topLeft = Offset(w * 0.26f, h * 0.20f), size = Size(w * 0.16f, h * 0.60f), cornerRadius = r)
                drawRoundRect(white, topLeft = Offset(w * 0.58f, h * 0.20f), size = Size(w * 0.16f, h * 0.60f), cornerRadius = r)
            }
            GlyphKind.NEXT -> {
                tri(0.12f, 0.27f, 0.12f, 0.73f, 0.50f, 0.50f)
                tri(0.50f, 0.27f, 0.50f, 0.73f, 0.88f, 0.50f)
            }
            GlyphKind.PREV -> {
                tri(0.88f, 0.27f, 0.88f, 0.73f, 0.50f, 0.50f)
                tri(0.50f, 0.27f, 0.50f, 0.73f, 0.12f, 0.50f)
            }
        }
    }
}

private enum class Output { SPEAKER, HEADPHONES, BLUETOOTH }

/** Indica por dónde sale el sonido: bocina, audífonos o Bluetooth (solo indicador). */
@Composable
private fun OutputIndicator() {
    val ctx = LocalContext.current
    val am = remember { ctx.getSystemService(AudioManager::class.java) }
    fun current(): Output {
        val devices = try { am?.getDevices(AudioManager.GET_DEVICES_OUTPUTS) } catch (e: Exception) { null } ?: return Output.SPEAKER
        val bt = mutableSetOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        if (Build.VERSION.SDK_INT >= 31) { bt.add(AudioDeviceInfo.TYPE_BLE_HEADSET); bt.add(AudioDeviceInfo.TYPE_BLE_SPEAKER) }
        val wired = setOf(AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET)
        return when {
            devices.any { it.type in bt } -> Output.BLUETOOTH
            devices.any { it.type in wired } -> Output.HEADPHONES
            else -> Output.SPEAKER
        }
    }
    var out by remember { mutableStateOf(current()) }
    DisposableEffect(am) {
        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) { out = current() }
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) { out = current() }
        }
        try { am?.registerAudioDeviceCallback(cb, Handler(Looper.getMainLooper())) } catch (_: Exception) {}
        onDispose { try { am?.unregisterAudioDeviceCallback(cb) } catch (_: Exception) {} }
    }
    Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
        Icon(
            when (out) {
                Output.BLUETOOTH -> Icons.Filled.Bluetooth
                Output.HEADPHONES -> Icons.Filled.Headphones
                Output.SPEAKER -> Icons.Filled.Speaker
            },
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.60f),
            modifier = Modifier.size(26.dp),
        )
    }
}

private fun mmss(ms: Long): String {
    val t = (ms / 1000L).coerceAtLeast(0)
    return "%d:%02d".format(t / 60, t % 60)
}
