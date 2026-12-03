package com.vyra.eyetransfer

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import com.vyra.eyetransfer.ui.screens.SourceViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.UUID

class SourceViewModelTest {
    private lateinit var vm: SourceViewModel
    private val created = mutableListOf<File>()

    @Before fun setUp() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        vm = SourceViewModel(app)
        settle()
        vm.removeImage()
        settle()
    }

    @After fun tearDown() {
        vm.removeImage()
        settle()
        created.forEach { it.delete() }
    }

    private fun settle() = runBlocking {
        withTimeout(20_000) { vm.state.first { !it.isLoading } }
        Unit
    }

    private fun jpegUri(): Uri {
        val f = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "${UUID.randomUUID()}.jpg")
        val bmp = Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888)
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        created += f
        return Uri.fromFile(f)
    }

    @Test fun cancelledPickerDoesNothing() {
        val before = vm.state.value
        vm.onImagePicked(null)
        assertEquals(before, vm.state.value)
    }

    @Test fun pickingAnImageShowsItAndRemovingClearsIt() {
        vm.onImagePicked(jpegUri())
        settle()
        assertNotNull(vm.state.value.image)
        assertNotNull(vm.state.value.preview)
        assertNull(vm.state.value.error)
        vm.removeImage()
        settle()
        assertNull(vm.state.value.image)
        assertNull(vm.state.value.preview)
    }

    @Test fun invalidFileShowsErrorAndKeepsPreviousImage() {
        vm.onImagePicked(jpegUri())
        settle()
        val bad = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "${UUID.randomUUID()}.txt")
        bad.writeText("not an image"); created += bad
        vm.onImagePicked(Uri.fromFile(bad))
        settle()
        assertNotNull(vm.state.value.error)
        assertNotNull(vm.state.value.image)
        assertNotNull(vm.state.value.preview)
    }

    @Test fun secondPickWhileBusyIsRejectedWithoutCrashing() {
        val a = jpegUri()
        val b = jpegUri()
        vm.onImagePicked(a)
        vm.onImagePicked(b) // arrives while the first import is still running
        settle()
        assertNotNull(vm.state.value.image)
    }
}
