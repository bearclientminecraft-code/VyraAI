package com.vyra.eyetransfer.ui.transfer

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vyra.eyetransfer.R
import com.vyra.eyetransfer.core.geometry.Coordinates
import com.vyra.eyetransfer.domain.analysis.EyeSide
import com.vyra.eyetransfer.domain.analysis.HeadPose
import com.vyra.eyetransfer.domain.eyeanalysis.FaceEyeAnalysis
import com.vyra.eyetransfer.domain.eyeanalysis.FaceFrame
import com.vyra.eyetransfer.domain.transfer.EyeGeometryPx
import com.vyra.eyetransfer.domain.transfer.FaceGeometryPx
import com.vyra.eyetransfer.domain.transfer.Vec2
import com.vyra.eyetransfer.ui.asString
import com.vyra.eyetransfer.ui.components.AppHeader
import com.vyra.eyetransfer.ui.components.InfoRow
import com.vyra.eyetransfer.ui.components.MediaFrame
import com.vyra.eyetransfer.ui.components.Panel
import com.vyra.eyetransfer.ui.theme.VyraColors

private object AnalysisColors {
    val Lid = Color(0xFFFFFFFF)
    val Corner = Color(0xFFFFD54F)
    val Iris = Color(0xFF4DD0E1)
    val Tilt = Color(0xFFFF7043)
    val Axis = Color(0xFF81C784)
}

/**
 * Eye Analysis: measurements of the Reference, the Target and the final result, each with the
 * landmarks drawn over the photo (lid contours, corners, iris circle and centre, canthal-tilt line
 * and the face's horizontal axis). Every number comes from the detected landmarks.
 */
@Composable
fun EyeAnalysisScreen(scrollState: ScrollState) {
    val (reference, target, vm) = rememberTransferViewModels()
    val refState by reference.state.collectAsStateWithLifecycle()
    val tgtState by target.state.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(refState.image, tgtState.image) { vm.onInputsChanged(refState.image, tgtState.image) }

    Box(Modifier.fillMaxSize().background(VyraColors.Background).statusBarsPadding(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 640.dp).fillMaxWidth().verticalScroll(scrollState).padding(horizontal = 16.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            AppHeader(R.string.an_tagline)
            TiltComparison(state)
            PhotoSection(R.string.an_reference, refState.preview?.bitmap, state.reference, null)
            PhotoSection(R.string.an_target, tgtState.preview?.bitmap, state.target, null)
            FinalSection(state)
            Text(stringResource(R.string.an_method_note), color = VyraColors.TextMuted, fontSize = 11.sp)
        }
    }
}

@Composable
private fun TiltComparison(state: TransferUiState) {
    val r = state.reference?.analysis
    val t = state.target?.analysis
    val f = state.result?.let { it.measuredAnalysis ?: it.plannedAnalysis }
    Panel(stringResource(R.string.an_card_tilt)) {
        if (r == null || t == null) {
            Text(stringResource(R.string.tilt_waiting), color = VyraColors.TextMuted, fontSize = 12.sp)
            return@Panel
        }
        val dash = "—"
        fun row(sel: (FaceEyeAnalysis) -> Double) = listOf(Fmt.deg(sel(r)), Fmt.deg(sel(t)), f?.let { Fmt.deg(sel(it)) } ?: dash, f?.let { Fmt.deg(sel(it) - sel(t)) } ?: dash)
        InfoRow(stringResource(R.string.an_tilt_columns), stringResource(R.string.an_tilt_columns_value))
        InfoRow(stringResource(R.string.an_right), row { it.right.canthalTiltDeg }.joinToString("  ·  "))
        InfoRow(stringResource(R.string.an_left), row { it.left.canthalTiltDeg }.joinToString("  ·  "))
        InfoRow(stringResource(R.string.an_overall), row { it.canthalTiltDeg }.joinToString("  ·  "))
        Text(stringResource(R.string.an_tilt_definition), color = VyraColors.TextMuted, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun PhotoSection(title: Int, image: ImageBitmap?, a: PhotoAnalysisUi?, note: Int?) {
    Panel(stringResource(title)) {
        val features = a?.features
        val geom = features?.let { FaceGeometryPx.from(it, it.imageWidth, it.imageHeight) }
        AnnotatedPhoto(image, geom, features?.headPose)
        Spacer(Modifier.height(8.dp))
        when {
            a == null -> Text(stringResource(R.string.an_not_loaded), color = VyraColors.TextMuted, fontSize = 12.sp)
            a.isLoading -> Text(stringResource(R.string.an_analyzing), color = VyraColors.TextMuted, fontSize = 12.sp)
            a.error != null -> Text(a.error.asString(), color = VyraColors.ErrorText, fontSize = 13.sp)
            a.analysis != null -> MetricsTable(a.analysis)
        }
        note?.let { Text(stringResource(it), color = VyraColors.TextMuted, fontSize = 11.sp) }
    }
}

@Composable
private fun FinalSection(state: TransferUiState) {
    val result = state.result
    Panel(stringResource(R.string.an_final)) {
        if (result == null) {
            Text(stringResource(R.string.an_final_empty), color = VyraColors.TextMuted, fontSize = 12.sp)
            return@Panel
        }
        val measured = result.measuredFeatures
        val geom = measured?.let { FaceGeometryPx.from(it, it.imageWidth, it.imageHeight) } ?: result.finalGeometry
        AnnotatedPhoto(result.after, geom, measured?.headPose)
        Spacer(Modifier.height(8.dp))
        val analysis = result.measuredAnalysis ?: result.plannedAnalysis
        Text(
            stringResource(if (result.measuredAnalysis != null) R.string.an_final_measured else R.string.an_final_planned),
            color = VyraColors.TextMuted, fontSize = 11.sp, modifier = Modifier.padding(bottom = 4.dp)
        )
        if (analysis != null) MetricsTable(analysis)
    }
}

@Composable
private fun MetricsTable(a: FaceEyeAnalysis) {
    val r = a.right; val l = a.left
    InfoRow(stringResource(R.string.m_canthal_tilt), "R ${Fmt.deg(r.canthalTiltDeg)} · L ${Fmt.deg(l.canthalTiltDeg)} · ${Fmt.deg(a.canthalTiltDeg)}")
    InfoRow(stringResource(R.string.m_eye_axis), "R ${Fmt.deg(r.eyeAxisInPhotoDeg)} · L ${Fmt.deg(l.eyeAxisInPhotoDeg)}")
    InfoRow(stringResource(R.string.m_width), "R ${Fmt.px(r.widthPx)} (${Fmt.mm(r.widthMm)}) · L ${Fmt.px(l.widthPx)} (${Fmt.mm(l.widthMm)})")
    InfoRow(stringResource(R.string.m_height), "R ${Fmt.px(r.heightPx)} (${Fmt.mm(r.heightMm)}) · L ${Fmt.px(l.heightPx)} (${Fmt.mm(l.heightMm)})")
    InfoRow(stringResource(R.string.m_aspect), "R ${Fmt.num(r.aspectRatio)} · L ${Fmt.num(l.aspectRatio)}")
    InfoRow(stringResource(R.string.m_iod), "${Fmt.px(a.interocularPx)} (${Fmt.mm(a.interocularMm)})")
    InfoRow(stringResource(R.string.m_icd), Fmt.px(a.intercanthalPx))
    InfoRow(stringResource(R.string.m_iris_pos), "R (${Fmt.num(r.irisPosition.x)}, ${Fmt.num(r.irisPosition.y)}) · L (${Fmt.num(l.irisPosition.x)}, ${Fmt.num(l.irisPosition.y)})")
    InfoRow(stringResource(R.string.m_gaze), "${gazeText(a.gazeLabel)} (${Fmt.deg(a.gazeDeg.x)} / ${Fmt.deg(a.gazeDeg.y)})")
    InfoRow(stringResource(R.string.m_brow), "R ${if (r.browGap.isNaN()) "—" else Fmt.num(r.browGap)} · L ${if (l.browGap.isNaN()) "—" else Fmt.num(l.browGap)}")
    InfoRow(stringResource(R.string.m_symmetry), Fmt.pct(a.symmetryPercent))
    InfoRow(
        stringResource(R.string.m_head),
        a.headPose?.let { stringResource(R.string.m_head_value, Fmt.deg(it.yawDeg), Fmt.deg(it.pitchDeg), Fmt.deg(it.rollDeg)) }
            ?: stringResource(R.string.m_head_roll_only, Fmt.deg(a.faceRollDeg))
    )
    InfoRow(stringResource(R.string.m_confidence), Fmt.pct(a.confidencePercent))
}

/** Photo with the landmarks used for the measurements drawn on top (static, fitted like the image). */
@Composable
private fun AnnotatedPhoto(image: ImageBitmap?, geom: FaceGeometryPx?, pose: HeadPose?) {
    MediaFrame(loadingMessage = null, dimWhenLoading = false) {
        if (image == null) {
            Text(stringResource(R.string.an_no_photo), color = VyraColors.TextMuted, modifier = Modifier.padding(16.dp))
            return@MediaFrame
        }
        Image(image, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        if (geom != null) {
            val frame = FaceFrame.of(geom, pose)
            Canvas(Modifier.fillMaxSize()) {
                val fit = Coordinates.fit(size.width, size.height, image.width, image.height)
                val s = (fit.width / geom.width).toDouble()
                fun o(p: Vec2) = Offset((fit.left + p.x * s).toFloat(), (fit.top + p.y * s).toFloat())
                val line = 1.5.dp.toPx()
                if (frame != null) {
                    val half = geom.leftEye.irisCenter.distanceTo(geom.rightEye.irisCenter) * 1.1
                    drawLine(
                        AnalysisColors.Axis, o(frame.origin - frame.xAxis * half), o(frame.origin + frame.xAxis * half),
                        strokeWidth = line, pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))
                    )
                }
                for (eye in listOf(geom.leftEye, geom.rightEye)) drawEye(eye, ::o, line, s)
            }
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawEye(eye: EyeGeometryPx, o: (Vec2) -> Offset, line: Float, s: Double) {
    for (lid in listOf(eye.upperLid, eye.lowerLid)) {
        val path = Path()
        lid.forEachIndexed { i, p -> val q = o(p); if (i == 0) path.moveTo(q.x, q.y) else path.lineTo(q.x, q.y) }
        drawPath(path, AnalysisColors.Lid, style = Stroke(width = line))
    }
    // Canthal-tilt line, extended a little beyond both corners.
    val d = eye.outerCorner - eye.innerCorner
    drawLine(AnalysisColors.Tilt, o(eye.innerCorner - d * 0.15), o(eye.outerCorner + d * 0.15), strokeWidth = line)
    drawCircle(AnalysisColors.Corner, 3.dp.toPx(), o(eye.outerCorner))
    drawCircle(AnalysisColors.Corner, 3.dp.toPx(), o(eye.innerCorner))
    drawCircle(AnalysisColors.Iris, (eye.irisRadius * s).toFloat(), o(eye.irisCenter), style = Stroke(width = line))
    drawCircle(AnalysisColors.Iris, 2.5.dp.toPx(), o(eye.irisCenter))
}

@Suppress("unused")
private fun sideLabel(side: EyeSide) = if (side == EyeSide.LEFT) "L" else "R"
