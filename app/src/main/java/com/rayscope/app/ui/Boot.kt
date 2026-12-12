package com.rayscope.app.ui

import android.graphics.Paint
import android.graphics.Path
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Start-up film. The R arrives as six solid blocks: they fly in tumbling and clack onto each other along the
 * letter's own line, the letter turns to face the viewer, goes flat and becomes the mark with the name under it.
 * Then the film lifts off the app, which has been composing underneath all along. A tap lets go of it at once.
 *
 * [play] is decided once by the caller: a plain launch, the first in this process, with animations on.
 */
@Composable
fun BootHost(play: Boolean, content: @Composable () -> Unit) {
    // the blocks are built here, not while drawing: if their numbers ever fail to parse, there is simply no film
    val solid = remember { if (play) runCatching { BootSolid() }.getOrNull() else null }
    var live by remember { mutableStateOf(solid != null) }
    val time = remember { mutableFloatStateOf(0f) }
    val out = remember { mutableFloatStateOf(0f) }
    Box(Modifier.fillMaxSize()) {
        Box(
            if (!live) Modifier.fillMaxSize() else Modifier.fillMaxSize().graphicsLayer {
                // the app comes up from slightly behind as the film leaves
                val s = 0.96f + 0.04f * LinearOutSlowInEasing.transform(out.floatValue)
                scaleX = s
                scaleY = s
            }
        ) { content() }
        if (live && solid != null) {
            var tapped by remember { mutableStateOf(false) }
            val broken = remember { booleanArrayOf(false) }
            LaunchedEffect(Unit) {
                val start = withFrameNanos { it }
                var skip = -1f
                var o = 0f
                while (o < 1f && !broken[0]) {
                    val now = (withFrameNanos { it } - start) / 1_000_000f
                    val t = min(now, BootSolid.END)
                    // a tap lets go of whatever is on screen: it keeps moving and fades out
                    if (tapped && skip < 0f && t < BootSolid.OUT) skip = now
                    o = BootSolid.win(t, BootSolid.OUT, BootSolid.END)
                    if (skip >= 0f) o = max(o, (now - skip) / (BootSolid.END - BootSolid.OUT))
                    o = min(o, 1f)
                    time.floatValue = t
                    out.floatValue = o
                }
                live = false
            }
            BootScreen(solid, time, out, broken) { tapped = true }
        }
    }
}

/** The film itself, over everything: background, the solid, the name. [time] is in ms, [out] runs 0..1 as it leaves. */
@Composable
private fun BootScreen(solid: BootSolid, time: FloatState, out: FloatState, broken: BooleanArray, onTap: () -> Unit) {
    val c = ray
    val tones = remember(c.text, c.bg, c.dark) { BootSolid.tones(c.text, c.bg, c.dark) }
    BoxWithConstraints(
        Modifier.fillMaxSize()
            .graphicsLayer { alpha = 1f - FastOutSlowInEasing.transform(out.floatValue) }
            .background(c.bg)
            .pointerInput(Unit) { detectTapGestures { onTap() } }
    ) {
        // laid out for a 412 x 892 dp screen and scaled as a whole on smaller and larger ones
        val k = min(maxWidth / 412.dp, maxHeight / 892.dp).coerceIn(0.7f, 1.4f)
        val d = LocalDensity.current
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                // the mark and the name lift off first, a little toward the viewer
                val off = FastOutSlowInEasing.transform(min(out.floatValue * 2f, 1f))
                alpha = 1f - off
                scaleX = 1f + 0.07f * off
                scaleY = 1f + 0.07f * off
                if (size.height > 0f) transformOrigin = TransformOrigin(0.5f, 0.5f - 46.dp.toPx() * k / size.height)
            }
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val t = time.floatValue
                drawIntoCanvas {
                    try {
                        solid.draw(it.nativeCanvas, size.width, size.height, t, tones, k * density)
                    } catch (e: RuntimeException) {
                        // a start-up film must never take the app down: stop it and show the app
                        broken[0] = true
                    }
                }
            }
            // sized in dp like the mark above it, so the two keep their proportions at any text size
            Text(
                "RayScope", color = c.text, fontWeight = FontWeight.SemiBold, maxLines = 1,
                fontSize = with(d) { (24f * k).dp.toSp() },
                lineHeight = with(d) { (30f * k).dp.toSp() },
                letterSpacing = with(d) { (-0.3f * k).dp.toSp() },
                modifier = Modifier.align(Alignment.Center).offset(y = 27.dp * k).graphicsLayer {
                    val w = LinearOutSlowInEasing.transform(BootSolid.win(time.floatValue, BootSolid.WORD0, BootSolid.WORD1))
                    alpha = w
                    translationY = (1f - w) * 10.dp.toPx() * k
                }
            )
        }
    }
}

/** One block of the letter, around the centre of the mark. The numbers come from BootShape. */
private class BootPiece(val index: Int, outline: String, cuts: IntArray, meets: IntArray, pivotX: Float, pivotY: Float) {
    /** number of outline points */
    val n: Int
    val x: FloatArray
    val y: FloatArray

    /** where each point moves when the edge is rounded */
    val ix: FloatArray
    val iy: FloatArray

    /** outward normal of the edge that starts at each point */
    val ex: FloatArray
    val ey: FloatArray

    /** 0, or 1 + the block that the edge starting at this point is cut against */
    val joint: IntArray

    /** the point the block turns round */
    val cx = pivotX - 50f
    val cy = pivotY - 50f

    init {
        val v = outline.split(',')
        n = v.size / 4
        x = FloatArray(n) { v[4 * it].toFloat() - 50f }
        y = FloatArray(n) { v[4 * it + 1].toFloat() - 50f }
        ix = FloatArray(n) { v[4 * it + 2].toFloat() }
        iy = FloatArray(n) { v[4 * it + 3].toFloat() }
        ex = FloatArray(n)
        ey = FloatArray(n)
        for (i in 0 until n) {
            // the way out of the block is to the right of each edge as the outline runs
            val i1 = if (i + 1 == n) 0 else i + 1
            val dx = x[i1] - x[i]
            val dy = y[i1] - y[i]
            val l = hypot(dx, dy)
            ex[i] = -dy / l
            ey[i] = dx / l
        }
        joint = IntArray(n)
        for (j in cuts.indices) joint[cuts[j]] = meets[j] + 1
    }
}

/**
 * The letter as six extruded blocks with rounded edges, drawn by hand: every point goes through a small
 * perspective camera, the faces of a block are painted far to near, each in a tone by how it is turned to the
 * light. No allocations per frame.
 */
private class BootSolid {
    companion object {
        // ---- the film, ms

        /** When each block sets off; it snaps into place FLIGHT later. The letter is built along its own line, foot first. */
        val START = floatArrayOf(80f, 215f, 335f, 440f, 535f, 620f)
        const val FLIGHT = 500f

        /** The last block is in. */
        const val LAND = 1120f

        /** The letter turns to face the viewer and goes flat. */
        const val TURN0 = 1230f
        const val TURN1 = 1670f

        /** The name comes up under the mark. */
        const val WORD0 = 1470f
        const val WORD1 = 1740f

        /** The film lets go of the screen. */
        const val OUT = 1900f
        const val END = 2240f

        // ---- the solid, in logo units: the mark is a 100-unit box, the letter's line is 14 wide

        /** distance from the eye to the letter's plane */
        const val CAM = 460f

        /** thickness of a block and the radius of its rounded edges */
        const val DEPTH = 15f
        const val EDGE = 1.9f

        /** dp per unit while the letter is built, and as the flat mark (72 units of letter in 104 dp) */
        const val K3 = 2.5f
        const val K2 = 104f / 72f

        /** Key light from the front left. */
        const val LX = -0.55f
        const val LY = -0.2f
        const val LZ = 0.81f
        val LL = sqrt(LX * LX + LY * LY + LZ * LZ)

        /** Normals across a rounded edge, the wall and the rounded back edge: how far they point out of the outline, and forward. */
        val PROF_OUT = floatArrayOf(0.3827f, 0.9239f, 1f, 0.9239f, 0.3827f)
        val PROF_FWD = floatArrayOf(0.9239f, 0.3827f, 0f, -0.3827f, -0.9239f)

        /** What a block does to the letter when it snaps in: shoves it (units) and makes it lean (degrees), for about RING ms. */
        const val KICK = 2.6f
        const val LEAN = 2.2f
        const val RING = 45f

        /** Each block stops just off its place, on the line of the letter, and then takes the last step: that offset, x and y. */
        val OFF_X = floatArrayOf(-3f, 3f, 3f, 18f, -5f, 8f)
        val OFF_Y = floatArrayOf(17f, -17f, -17f, 0f, 14f, 16f)

        /** Where each block flies in from, added to that point: x, y, z triples. */
        val FROM = floatArrayOf(-100f, 170f, 120f, -170f, -20f, 150f, -80f, -190f, 130f, 180f, -50f, 160f, 110f, -180f, 120f, 140f, 170f, 140f)

        /** The axis each block tumbles round on the way (x, y, z triples) and how far it turns, degrees. */
        val AXIS = floatArrayOf(0.3f, 1f, 0.2f, 1f, 0.2f, -0.3f, 0.2f, -0.4f, 1f, 0.1f, 1f, 0.3f, 1f, 0.5f, 0.2f, -0.4f, 0.2f, 1f)
        val TURN = floatArrayOf(250f, -300f, 220f, -260f, 280f, -240f)

        const val RAD = 0.017453292f

        /** Where x is between a and b, 0..1. */
        fun win(x: Float, a: Float, b: Float): Float = ((x - a) / (b - a)).coerceIn(0f, 1f)

        fun outCubic(x: Float): Float {
            val y = 1f - x
            return 1f - y * y * y
        }

        fun inOut(x: Float): Float {
            if (x < 0.5f) return 4f * x * x * x
            val y = 2f - 2f * x
            return 1f - y * y * y / 2f
        }

        /**
         * 256 tones by how much a face is turned to the light. A face turned straight at the viewer is the ink
         * itself; faces turned away fall toward the background, faces turned into the light lift a little.
         */
        fun tones(ink: Color, bg: Color, dark: Boolean): IntArray {
            val lo = lerp(ink, bg, 0.62f)
            val hi = if (dark) Color.White else Color.Black
            val f = LZ / LL
            return IntArray(256) { i ->
                val d = i / 127.5f - 1f
                val col = if (d >= f) lerp(ink, hi, 0.8f * (d - f) / (1f - f)) else lerp(ink, lo, (1f - max(0f, d) / f).pow(0.85f))
                col.toArgb()
            }
        }

        /** Index of the tone for a face with this unit normal. */
        fun toneOf(nx: Float, ny: Float, nz: Float): Int =
            (((nx * LX + ny * LY + nz * LZ) / LL + 1f) * 127.5f + 0.5f).toInt().coerceIn(0, 255)

        /** Sort key of a face: depth first, far to near, then what is needed to draw it: tone, the point its edge starts at, its ring (5 = a cut). */
        fun key(z: Float, tone: Int, i: Int, ring: Int): Long =
            ((z + 4096f) * 1024f).toLong() * 16777216L + ((tone shl 16) or (i shl 4) or ring)

        // 3 x 3 rotations, row by row

        fun rotX(deg: Float, o: FloatArray) {
            val c = cos(deg * RAD)
            val s = sin(deg * RAD)
            o[0] = 1f; o[1] = 0f; o[2] = 0f
            o[3] = 0f; o[4] = c; o[5] = -s
            o[6] = 0f; o[7] = s; o[8] = c
        }

        fun rotY(deg: Float, o: FloatArray) {
            val c = cos(deg * RAD)
            val s = sin(deg * RAD)
            o[0] = c; o[1] = 0f; o[2] = s
            o[3] = 0f; o[4] = 1f; o[5] = 0f
            o[6] = -s; o[7] = 0f; o[8] = c
        }

        fun rotAxis(ax: Float, ay: Float, az: Float, deg: Float, o: FloatArray) {
            val l = sqrt(ax * ax + ay * ay + az * az)
            val x = ax / l
            val y = ay / l
            val z = az / l
            val c = cos(deg * RAD)
            val s = sin(deg * RAD)
            val t = 1f - c
            o[0] = t * x * x + c; o[1] = t * x * y - s * z; o[2] = t * x * z + s * y
            o[3] = t * x * y + s * z; o[4] = t * y * y + c; o[5] = t * y * z - s * x
            o[6] = t * x * z - s * y; o[7] = t * y * z + s * x; o[8] = t * z * z + c
        }

        /** o = a x b. o must be neither a nor b. */
        fun mul(a: FloatArray, b: FloatArray, o: FloatArray) {
            for (r in 0 until 3) {
                for (c in 0 until 3) o[r * 3 + c] = a[r * 3] * b[c] + a[r * 3 + 1] * b[3 + c] + a[r * 3 + 2] * b[6 + c]
            }
        }
    }

    private val pieces = Array(6) { i ->
        BootPiece(i, BootShape.OUTLINE[i], BootShape.CUTS[i], BootShape.MEETS[i], BootShape.PIVOT[2 * i], BootShape.PIVOT[2 * i + 1])
    }
    private val most = pieces.maxOf { it.n }

    // every point of a block six times over, as rings from its front face to its back one: in space and on the screen
    private val wx = FloatArray(most * 6)
    private val wy = FloatArray(most * 6)
    private val wz = FloatArray(most * 6)
    private val sx = FloatArray(most * 6)
    private val sy = FloatArray(most * 6)
    private val keys = LongArray(most * 5)
    private val ins = FloatArray(6)
    private val zs = FloatArray(6)

    // the letter's turn, two scratch matrices, then each block's own turn and place
    private val g = FloatArray(9)
    private val ta = FloatArray(9)
    private val tb = FloatArray(9)
    private val mats = Array(6) { FloatArray(9) }
    private val tx = FloatArray(6)
    private val ty = FloatArray(6)
    private val tz = FloatArray(6)
    private val order = IntArray(6)
    private val set = BooleanArray(6)

    private val path = Path()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    // a hairline round every face closes the seams that anti-aliasing leaves between neighbours
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0f
    }

    /** One frame at [t] ms on a canvas of [width] x [height] px. [u] = px in one dp of the film. */
    fun draw(canvas: android.graphics.Canvas, width: Float, height: Float, t: Float, tones: IntArray, u: Float) {
        val built = outCubic(win(t, START[0], LAND))
        val tr = win(t, TURN0, TURN1)
        val turn = inOut(tr)
        val flat = inOut(win(tr, 0.2f, 1f))
        val depth = DEPTH * (1f - flat)
        val k = (K3 + (K2 - K3) * turn) * u
        val cx = width / 2f
        // built a little above the middle of the screen; as a flat mark it sits higher, with the name under it
        val cy = height / 2f - (26f + 32f * turn) * u
        // every snap shoves the letter the way the block was going and makes it lean away from the hit;
        // it comes back without swinging
        var shx = 0f
        var shy = 0f
        var leanY = 0f
        var leanP = 0f
        for (i in 0 until 6) {
            val x = (t - START[i] - FLIGHT) / RING
            if (x <= 0f) continue
            val hit = x * exp(1f - x)
            val l = hypot(OFF_X[i], OFF_Y[i])
            shx -= KICK * hit * OFF_X[i] / l
            shy -= KICK * hit * OFF_Y[i] / l
            leanY += LEAN * hit * pieces[i].cx / 30f
            leanP -= LEAN * hit * pieces[i].cy / 30f
        }
        // the letter is seen from the side and from above while it is built, then turns to face the viewer
        rotX((-22f + 6f * built) * (1f - turn) + leanP, ta)
        rotY((-46f + 14f * built) * (1f - turn) + leanY, tb)
        mul(ta, tb, g)
        var live = 0
        for (i in 0 until 6) {
            val f = win(t, START[i], START[i] + FLIGHT)
            if (f <= 0f) continue
            val p = pieces[i]
            val m = mats[i]
            // how far the block still is from the point where it stops, and how much of its tumble is left
            val way = 1f - outCubic(win(f, 0f, 0.72f))
            val spin = 1f - outCubic(win(f, 0f, 0.62f))
            // the last step from that point onto its place: slow at first, then a snap
            val w3 = win(f, 0.6f, 1f)
            val step = 1f - w3 * w3 * w3
            val gx = p.cx + OFF_X[i] * step + shx
            val gy = p.cy + OFF_Y[i] * step + shy
            if (spin > 0f) {
                rotAxis(AXIS[i * 3], AXIS[i * 3 + 1], AXIS[i * 3 + 2], TURN[i] * spin, ta)
                mul(g, ta, m)
            } else {
                g.copyInto(m)
            }
            tx[i] = g[0] * gx + g[1] * gy + FROM[i * 3] * way
            ty[i] = g[3] * gx + g[4] * gy + FROM[i * 3 + 1] * way
            tz[i] = g[6] * gx + g[7] * gy + FROM[i * 3 + 2] * way
            // far blocks first
            var j = live++
            while (j > 0 && tz[order[j - 1]] > tz[i]) {
                order[j] = order[j - 1]
                j--
            }
            order[j] = i
        }
        for (i in 0 until 6) set[i] = t >= START[i] + FLIGHT
        for (j in 0 until live) {
            val i = order[j]
            block(canvas, pieces[i], mats[i], tx[i], ty[i], tz[i], depth, k, cx, cy, tones)
        }
    }

    /** One block: its points through the camera, then the faces of its sides far to near, then the face that looks at the viewer. */
    private fun block(
        canvas: android.graphics.Canvas, p: BootPiece, m: FloatArray, tx: Float, ty: Float, tz: Float,
        depth: Float, k: Float, cx: Float, cy: Float, tones: IntArray,
    ) {
        val n = p.n
        val h = depth / 2f
        val b = min(EDGE, h * 0.96f)
        val q = 0.2929f * b
        // six rings: the rim of the front face, the middle of the rounded edge, the two ends of the wall, and the same at the back
        ins[0] = b; ins[1] = q; ins[2] = 0f; ins[3] = 0f; ins[4] = q; ins[5] = b
        zs[0] = h; zs[1] = h - q; zs[2] = h - b; zs[3] = b - h; zs[4] = q - h; zs[5] = -h
        for (r in 0 until 6) {
            val inset = ins[r]
            val oz = zs[r]
            for (i in 0 until n) {
                val ox = p.x[i] + p.ix[i] * inset - p.cx
                val oy = p.y[i] + p.iy[i] * inset - p.cy
                val vx = m[0] * ox + m[1] * oy + m[2] * oz + tx
                val vy = m[3] * ox + m[4] * oy + m[5] * oz + ty
                val vz = m[6] * ox + m[7] * oy + m[8] * oz + tz
                val s = CAM / (CAM - vz) * k
                val j = r * n + i
                wx[j] = vx
                wy[j] = vy
                wz[j] = vz
                sx[j] = cx + vx * s
                sy[j] = cy + vy * s
            }
        }
        var count = 0
        if (depth > 0.04f) {
            for (i in 0 until n) {
                val i1 = if (i + 1 == n) 0 else i + 1
                val ex = p.ex[i]
                val ey = p.ey[i]
                val joint = p.joint[i]
                if (joint != 0) {
                    // a cut: one flat face across the whole thickness, gone once the joint has closed
                    if (set[p.index] && set[joint - 1]) continue
                    val nx = m[0] * ex + m[1] * ey
                    val ny = m[3] * ex + m[4] * ey
                    val nz = m[6] * ex + m[7] * ey
                    val c = 5 * n + i1
                    val mx = (wx[i] + wx[c]) / 2f
                    val my = (wy[i] + wy[c]) / 2f
                    val mz = (wz[i] + wz[c]) / 2f
                    if (nz * (CAM - mz) - nx * mx - ny * my > 0f) keys[count++] = key(mz, toneOf(nx, ny, nz), i, 5)
                } else {
                    for (r in 0 until 5) {
                        val lx = ex * PROF_OUT[r]
                        val ly = ey * PROF_OUT[r]
                        val lz = PROF_FWD[r]
                        val nx = m[0] * lx + m[1] * ly + m[2] * lz
                        val ny = m[3] * lx + m[4] * ly + m[5] * lz
                        val nz = m[6] * lx + m[7] * ly + m[8] * lz
                        val a = r * n + i
                        val c = (r + 1) * n + i1
                        val mx = (wx[a] + wx[c]) / 2f
                        val my = (wy[a] + wy[c]) / 2f
                        val mz = (wz[a] + wz[c]) / 2f
                        // only the faces turned to the eye
                        if (nz * (CAM - mz) - nx * mx - ny * my > 0f) keys[count++] = key(mz, toneOf(nx, ny, nz), i, r)
                    }
                }
            }
            java.util.Arrays.sort(keys, 0, count)
        }
        for (f in 0 until count) {
            val low = (keys[f] % 16777216L).toInt()
            val r = low and 15
            val i = (low shr 4) and 0xFFF
            val i1 = if (i + 1 == n) 0 else i + 1
            path.rewind()
            if (r == 5) {
                path.moveTo(sx[i], sy[i])
                for (j in 1 until 6) path.lineTo(sx[j * n + i], sy[j * n + i])
                for (j in 5 downTo 0) path.lineTo(sx[j * n + i1], sy[j * n + i1])
            } else {
                val a = r * n
                val c = a + n
                path.moveTo(sx[a + i], sy[a + i])
                path.lineTo(sx[a + i1], sy[a + i1])
                path.lineTo(sx[c + i1], sy[c + i1])
                path.lineTo(sx[c + i], sy[c + i])
            }
            path.close()
            paint(canvas, tones[(low shr 16) and 0xFF])
        }
        // the face that looks at the viewer: the front one, or the back one while the block is turned away
        val fx = m[2]
        val fy = m[5]
        val fz = m[8]
        val front = fz * (CAM - tz - fz * h) - fx * (tx + fx * h) - fy * (ty + fy * h) > 0f
        val o = if (front) 0 else 5 * n
        val sg = if (front) 1f else -1f
        path.rewind()
        path.moveTo(sx[o], sy[o])
        for (i in 1 until n) path.lineTo(sx[o + i], sy[o + i])
        path.close()
        paint(canvas, tones[toneOf(fx * sg, fy * sg, fz * sg)])
    }

    private fun paint(canvas: android.graphics.Canvas, color: Int) {
        fill.color = color
        line.color = color
        canvas.drawPath(path, fill)
        canvas.drawPath(path, line)
    }
}
