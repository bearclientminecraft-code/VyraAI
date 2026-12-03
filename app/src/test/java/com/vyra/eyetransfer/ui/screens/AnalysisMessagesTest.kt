package com.vyra.eyetransfer.ui.screens

import com.vyra.eyetransfer.R
import com.vyra.eyetransfer.domain.analysis.AnalysisFailure
import com.vyra.eyetransfer.domain.analysis.AnalysisWarning
import org.junit.Assert.assertEquals
import org.junit.Test

class AnalysisMessagesTest {
    @Test fun everyFailureHasAMessageAndNoFaceIsSpecific() {
        val ids = AnalysisFailure.values().map { AnalysisMessages.forFailure(it).id }
        assertEquals(AnalysisFailure.values().size - 0, ids.size)
        assertEquals(R.string.err_analysis_no_face, AnalysisMessages.forFailure(AnalysisFailure.NO_FACE).id)
        assertEquals(R.string.err_analysis_eyes_out, AnalysisMessages.forFailure(AnalysisFailure.EYES_OUT_OF_FRAME).id)
    }

    @Test fun multipleFacesWarningCarriesTheCount() {
        assertEquals(listOf(3), AnalysisMessages.forWarning(AnalysisWarning.MULTIPLE_FACES, 3).args)
    }
}
